/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.attributes.broker.pip;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker.BrokerAttributeDependenciesSubscription;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Active invocation fed by a PIP. Compatible consumers can share one instance.
 * A fresh request creates another instance at attachment time. A later non-fresh
 * request may reuse it, so freshness is not an exclusive lifetime lease.
 * <p>
 * What it owns: a single-slot mailbox (the latest value), a pump on a virtual
 * thread that reads the PIP's stream and
 * pushes each value into the slot, the subscriber index for dispatch, and the
 * refcount for lifecycle.
 * <p>
 * A replacing PIP retains the previous observation at cutover. The broker
 * serializes value admission with capture and source replacement. The mailbox monitor
 * protects the stream identity and lifecycle. Value admission takes the routing lock
 * before the mailbox monitor. Timestamp sampling, user callbacks and physical disconnect
 * happen outside both. A retiring pump verifies its stream when committing a value.
 * Subscriber counts and inverse routes are owned by the routing lock.
 * <p>
 * Accepted publications allocate distinct observation instances, including
 * repeated values under an unchanged clock. Mailbox reads retain that instance.
 * This lets each consumer recognize updates independently while first values
 * of its newly requested keys are still being collected.
 */
@Slf4j
final class PolicyInformationPointAttributeSubscription implements AttributeSubscription {

    private static final String DEBUG_CLOSED             = "Active PIP invocation {} closed";
    private static final String DEBUG_OPENED             = "Active PIP invocation {} opened for '{}'";
    private static final String DEBUG_PUMP_THREW         = "Active PIP invocation {} pump threw: {}";
    private static final String DEBUG_STREAM_CLOSE_THREW = "Stream close threw: {}";
    static final String         ERROR_CLOCK_FAILED       = "Active PIP invocation {} could not timestamp a value (engine invariant: reading the time must never throw). The value is observed at the epoch: {}";
    static final String         ERROR_ONVALUE_THREW      = "Active PIP invocation {} onValue handler threw (engine invariant: it must never throw): {}";

    private static final AtomicLong NEXT_ID = new AtomicLong(Long.MIN_VALUE);

    private final long                      id = NEXT_ID.getAndIncrement();
    private final AttributeFinderInvocation invocation;
    private final InstantSource             timestampSource;
    private final Consumer<Value>           onValue;

    private final ReentrantLock admission;

    // Subscriber index + refcount are guarded by the BROKER lock, not by this
    // class's internal lock. Walking only `subscriberRefs` keeps dispatch
    // O(consumers-of-this-active-invocation), not O(all-broker-consumers). The
    // map is a multiset (count per consumer) so a consumer routing several
    // keys to this same attribute subscription is counted once for dispatch but
    // balanced correctly against refcount. The AtomicInteger is for static
    // analysis: the broker lock already serializes access, so atomic ops are
    // strictly redundant, but writing `refcount++` on a plain int trips
    // SonarQube's atomicity check.
    private final Map<BrokerAttributeDependenciesSubscription, Integer> subscriberRefs = new HashMap<>();
    private final AtomicInteger                                         refcount       = new AtomicInteger();

    private final Object                                 lock           = new Object();
    private Stream<Value>                                sourceStream;
    private boolean                                      pumpStarted    = false;
    private Optional<AttributeBinding>                   latestSnapshot = Optional.empty();
    private @Nullable StreamAttributeFinderSpecification sourceSpec;
    private boolean                                      closed         = false;
    private boolean                                      terminal       = false;

    private final LogThrottle clockFailureLog   = new LogThrottle();
    private final LogThrottle handlerFailureLog = new LogThrottle();

    /**
     * @param invocation
     * the invocation this attribute subscription serves
     * @param sourceStream
     * the initial source stream. It may be {@code null} for terminal active
     * invocations (no matching PIP).
     * @param sourceSpec
     * the catalog spec that produced {@code sourceStream}, or {@code null} for
     * terminal attribute subscriptions. It is
     * used by the broker on hot-swap to identify which attribute subscriptions serve
     * which specs.
     * @param timestampSource
     * source for value-arrival timestamps
     * @param onValue
     * callback invoked on each new value emitted by the source stream. The broker
     * wires this to its dispatch
     * path
     */
    PolicyInformationPointAttributeSubscription(AttributeFinderInvocation invocation,
            @Nullable Stream<Value> sourceStream,
            @Nullable StreamAttributeFinderSpecification sourceSpec,
            InstantSource timestampSource,
            Consumer<Value> onValue) {
        this(invocation, sourceStream, sourceSpec, timestampSource, onValue, new ReentrantLock());
    }

    PolicyInformationPointAttributeSubscription(AttributeFinderInvocation invocation,
            @Nullable Stream<Value> sourceStream,
            @Nullable StreamAttributeFinderSpecification sourceSpec,
            InstantSource timestampSource,
            Consumer<Value> onValue,
            ReentrantLock admission) {
        this.admission       = admission;
        this.invocation      = invocation;
        this.sourceStream    = sourceStream;
        this.sourceSpec      = sourceSpec;
        this.timestampSource = timestampSource;
        this.onValue         = onValue;
        log.debug(DEBUG_OPENED, id, invocation.attributeName().full());
    }

    @Override
    public long id() {
        return id;
    }

    @Override
    public AttributeFinderInvocation invocation() {
        return invocation;
    }

    @Override
    @Nullable
    public StreamAttributeFinderSpecification sourceSpec() {
        return sourceSpec;
    }

    /**
     * Returns the latest published value paired with the instant it was published
     * into the mailbox, or
     * {@link Optional#empty()} if no value has been published yet.
     */
    @Override
    public Optional<AttributeBinding> snapshot() {
        synchronized (lock) {
            return latestSnapshot;
        }
    }

    void installPrepared(Stream<Value> prepared) {
        synchronized (lock) {
            sourceStream = prepared;
        }
    }

    void retainObservation(Optional<AttributeBinding> prior) {
        synchronized (lock) {
            latestSnapshot = prior;
        }
    }

    /**
     * Takes the place of another source before the pump is started. An
     * observation of that source stays until this source delivers a value. If
     * there is none to keep, this source reports the absence of a first value
     * like a source that replaces nothing.
     */
    void takeOver(Optional<AttributeBinding> prior) {
        Stream<Value> source;
        synchronized (lock) {
            latestSnapshot = prior;
            source         = sourceStream;
        }
        if (prior.isEmpty() && source instanceof AttributeStream stream) {
            stream.stopAwaitingReplacementValue();
        }
    }

    /**
     * Registers a consumer-side attach. Returns the new total refcount. Caller must
     * hold the broker lock.
     */
    @Override
    public int attach(BrokerAttributeDependenciesSubscription subscriber) {
        subscriberRefs.merge(subscriber, 1, Integer::sum);
        return refcount.incrementAndGet();
    }

    /**
     * Registers a consumer-side detach. Returns the new total refcount. If the
     * consumer's count for this active
     * invocation drops to zero, the consumer is removed from the subscriber index
     * (no longer eligible for dispatch).
     * Caller must hold the broker lock.
     */
    @Override
    public int detach(BrokerAttributeDependenciesSubscription subscriber) {
        val current = subscriberRefs.get(subscriber);
        if (current == null) {
            return refcount.get();
        }
        if (current == 1) {
            subscriberRefs.remove(subscriber);
        } else {
            subscriberRefs.put(subscriber, current - 1);
        }
        return refcount.decrementAndGet();
    }

    /**
     * Returns the current consumer set for dispatch. Caller must hold the broker
     * lock. The returned view aliases the
     * underlying map's keySet and is invalidated by concurrent attach/detach.
     */
    @Override
    public Set<BrokerAttributeDependenciesSubscription> subscribers() {
        return subscriberRefs.keySet();
    }

    @Override
    public int refcount() {
        return refcount.get();
    }

    /**
     * Starts the pump on the current source stream. No-op if there is no source
     * stream (terminal attribute subscription), if
     * a pump is already running, or if this attribute subscription is closed.
     */
    @Override
    public void start() {
        synchronized (lock) {
            if (closed || sourceStream == null || pumpStarted) {
                return;
            }
            pumpStarted = true;
            val boundStream = sourceStream;
            Thread.startVirtualThread(() -> pumpLoop(boundStream));
        }
    }

    /**
     * Publishes a value directly into the mailbox without involving a source
     * stream. Used for terminal-state active
     * invocations. An invocation with no matching PIP publishes
     * {@link Value#UNDEFINED} at creation time, and the
     * broker publishes a terminal value ({@link Value#UNDEFINED} on unload or
     * swap-eviction, an ErrorValue on rebind
     * failure) before discarding the attribute subscription.
     * <p>
     * Marks the attribute subscription as terminal so a still-running pump cannot
     * overwrite this terminal value with a stale
     * source value after the PIP was unloaded or evicted: subsequent pump-path
     * publishes are suppressed.
     */
    void publishImmediate(Value value) {
        publishInternal(value, null);
    }

    /**
     * Atomic source rebind for hot-swap. Replaces the current source stream with a
     * fresh one without clearing the
     * mailbox: consumers keep observing the prior value until the new stream emits
     * its first value. Closes the old
     * stream so its pump exits naturally.
     * <p>
     * A previous pump can already hold a value when the rebind commits. The
     * mailbox verifies which stream supplied a value when accepting it, so a
     * delayed old pump cannot overwrite the replacement's observation.
     *
     * @param newSourceStream
     * the freshly opened replacement stream
     * @param newSourceSpec
     * the catalog spec that produced the replacement stream
     */
    void rebind(Stream<Value> newSourceStream, StreamAttributeFinderSpecification newSourceSpec) {
        Stream<Value> oldStream;
        synchronized (lock) {
            if (closed) {
                oldStream = newSourceStream;
            } else {
                oldStream    = sourceStream;
                sourceStream = newSourceStream;
                sourceSpec   = newSourceSpec;
                pumpStarted  = false;
            }
        }
        if (oldStream != null) {
            safeClose(oldStream);
        }
        start();
    }

    /**
     * Idempotent. Releases the source stream and signals the pump thread to exit.
     * Mailbox state is retained for any
     * consumer still inspecting the snapshot, but the attribute subscription should be
     * discarded by the broker after this
     * call.
     */
    @Override
    public void close() {
        Stream<Value> toClose;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed       = true;
            toClose      = sourceStream;
            sourceStream = null;
        }
        if (toClose != null) {
            safeClose(toClose);
        }
        log.debug(DEBUG_CLOSED, id);
    }

    @Override
    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    private void pumpLoop(Stream<Value> boundStream) {
        while (true) {
            synchronized (lock) {
                // Exit when this pump is no longer the active one: a rebind has
                // swapped in a different source, or the invocation is closed. The
                // pump awaits its own bound stream, never the mutable field, so a
                // superseded pump cannot migrate onto the replacement stream.
                if (closed || sourceStream != boundStream) {
                    return;
                }
            }
            Value next;
            try {
                next = boundStream.awaitNext();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.debug(DEBUG_PUMP_THREW, id, e.getMessage());
                return;
            }
            if (next == null) {
                return;
            }
            publishInternal(next, boundStream);
        }
    }

    /**
     * The time of an observation serves the audit of a decision only. A value
     * that cannot be timestamped is published all the same, at the epoch, which
     * marks its time as unknown.
     */
    private void publishInternal(Value value, @Nullable Stream<Value> publisher) {
        Instant observedAt;
        try {
            observedAt = timestampSource.instant();
        } catch (RuntimeException failure) {
            if (clockFailureLog.isDue()) {
                log.error(ERROR_CLOCK_FAILED, id, failure.getMessage(), failure);
            }
            observedAt = Instant.EPOCH;
        }
        admission.lock();
        try {
            synchronized (lock) {
                if (closed || publisher != null && (terminal || publisher != sourceStream)) {
                    return;
                }
                if (publisher == null) {
                    terminal = true;
                }
                latestSnapshot = Optional.of(new AttributeBinding(value, observedAt));
            }
        } finally {
            admission.unlock();
        }
        try {
            onValue.accept(value);
        } catch (RuntimeException e) {
            if (handlerFailureLog.isDue()) {
                log.error(ERROR_ONVALUE_THREW, id, e.getMessage(), e);
            }
        }
    }

    private static void safeClose(Stream<Value> stream) {
        try {
            stream.close();
        } catch (RuntimeException e) {
            log.debug(DEBUG_STREAM_CLOSE_THREW, e.getMessage());
        }
    }
}
