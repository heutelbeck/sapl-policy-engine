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
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker.Subscriber;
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
 * The broker's attribute subscription for one invocation key. It holds the
 * subscribers, the reference count and the latest attribute binding, and it is
 * fed by one source at a time. Compatible subscribers share one instance. A fresh
 * request creates another instance at attachment time. A later non-fresh request
 * may reuse it, so freshness is not an exclusive lifetime lease.
 * <p>
 * The {@link Source} is a PIP, the attribute repository, or nothing. The broker changes the source in place when PIPs
 * are
 * loaded, swapped or unloaded. The attribute subscription, its subscribers and its
 * attribute binding stay. A change to a PIP keeps the attribute binding until the
 * new PIP delivers a value.
 * <p>
 * The broker serializes the acceptance of a value with capture and with a change of
 * the source. The monitor of this object protects the identity of the source and
 * the lifecycle. Accepting a value takes the broker lock before the monitor.
 * Reading the clock, the value handler and closing a source happen outside both.
 * A value is accepted only from the current source, so a source that was replaced
 * cannot overwrite the attribute binding. Subscriber counts are owned by the
 * broker lock.
 * <p>
 * Accepted values allocate distinct attribute binding instances, including
 * repeated values under an unchanged clock. Reading keeps that instance. This lets
 * each subscriber recognize updates independently while first values of its newly
 * requested invocations are still being collected.
 */
@Slf4j
final class AttributeSubscription {

    private static final String DEBUG_CLOSED        = "Attribute subscription {} closed";
    private static final String DEBUG_OPENED        = "Attribute subscription {} opened for '{}'";
    static final String         ERROR_CLOCK_FAILED  = "Attribute subscription {} could not timestamp a value (engine invariant: reading the time must never throw). The value is observed at the epoch: {}";
    static final String         ERROR_ONVALUE_THREW = "The value handler of attribute subscription {} threw (engine invariant: it must never throw): {}";

    private static final AtomicLong NEXT_ID = new AtomicLong(Long.MIN_VALUE);

    private final long                      id = NEXT_ID.getAndIncrement();
    private final AttributeFinderInvocation invocation;
    private final InstantSource             timestampSource;
    private final Consumer<Value>           onValue;

    private final ReentrantLock acceptLock;

    // The subscribers and the reference count are guarded by the broker lock, not by
    // the monitor of this object. A subscriber can have several attribute
    // dependencies on this attribute subscription. It is counted once per attribute
    // dependency and listed once as a subscriber. The broker lock already serializes
    // access to the count. It is atomic only because a plain increment reads as a
    // race to static analysis.
    private final Map<Subscriber, Integer> subscriberRefs = new HashMap<>();
    private final AtomicInteger            refcount       = new AtomicInteger();

    private final Object               lock             = new Object();
    private Source                     source;
    private Optional<AttributeBinding> attributeBinding = Optional.empty();
    private boolean                    closed           = false;

    private final LogThrottle clockFailureLog   = new LogThrottle();
    private final LogThrottle handlerFailureLog = new LogThrottle();

    /**
     * @param invocation the invocation key this attribute subscription serves
     * @param sourceStream the stream of the PIP, or {@code null} while no PIP is
     * connected
     * @param sourceSpec the specification of the attribute finder that is the
     * source, or {@code null} when the source is not a PIP. The broker uses it to
     * tell which attribute subscriptions a change of the catalog affects.
     * @param timestampSource clock for the timestamps of attribute bindings
     * @param onValue called for each value accepted from a PIP. The broker requests
     * the notifications of the subscribers here.
     */
    AttributeSubscription(AttributeFinderInvocation invocation,
            @Nullable Stream<Value> sourceStream,
            @Nullable AttributeFinderSpecification sourceSpec,
            InstantSource timestampSource,
            Consumer<Value> onValue) {
        this(invocation, sourceStream, sourceSpec, timestampSource, onValue, new ReentrantLock());
    }

    AttributeSubscription(AttributeFinderInvocation invocation,
            @Nullable Stream<Value> sourceStream,
            @Nullable AttributeFinderSpecification sourceSpec,
            InstantSource timestampSource,
            Consumer<Value> onValue,
            ReentrantLock acceptLock) {
        this.acceptLock      = acceptLock;
        this.invocation      = invocation;
        this.timestampSource = timestampSource;
        this.onValue         = onValue;
        if (sourceStream == null && sourceSpec == null) {
            this.source = NoSource.INSTANCE;
        } else {
            this.source = new PipSource(this, sourceSpec, sourceStream);
        }
        log.debug(DEBUG_OPENED, id, invocation.attributeName().full());
    }

    public long id() {
        return id;
    }

    public AttributeFinderInvocation invocation() {
        return invocation;
    }

    Source source() {
        synchronized (lock) {
            return source;
        }
    }

    /**
     * Returns the specification of the attribute finder that is the source, or
     * {@code null} when the source is not a PIP.
     */
    @Nullable
    public AttributeFinderSpecification sourceSpec() {
        return source().specification();
    }

    /**
     * Returns the latest value with the time it was accepted, or
     * {@link Optional#empty()} if there is none yet. The same instance is returned
     * until another value is accepted.
     */
    public Optional<AttributeBinding> attributeBinding() {
        synchronized (lock) {
            return attributeBinding;
        }
    }

    /**
     * Makes {@code next} the source and {@code binding} the attribute binding. A
     * PIP that takes the place of another source keeps the attribute binding of
     * that source until it delivers a value. The attribute repository brings what
     * it holds. Without a source the attribute subscription holds a fixed value.
     * The caller holds the broker lock, closes the returned source outside of it
     * and starts the new one.
     *
     * @return the previous source. If this attribute subscription is closed, the
     * change is refused and {@code next} is returned instead, so that the caller
     * closes it.
     */
    Source changeSource(Source next, Optional<AttributeBinding> binding) {
        synchronized (lock) {
            if (closed) {
                return next;
            }
            val previous = source;
            source           = next;
            attributeBinding = binding;
            return previous;
        }
    }

    /**
     * Counts one more attribute dependency of {@code subscriber} on this attribute
     * subscription. The caller holds the broker lock.
     *
     * @return the new reference count
     */
    public int attach(Subscriber subscriber) {
        subscriberRefs.merge(subscriber, 1, Integer::sum);
        return refcount.incrementAndGet();
    }

    /**
     * Counts one attribute dependency of {@code subscriber} less. A subscriber
     * without any left is no subscriber of this attribute subscription any more.
     * The caller holds the broker lock.
     *
     * @return the new reference count
     */
    public int detach(Subscriber subscriber) {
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
     * Returns the current subscribers. The caller holds the broker lock. The
     * returned view changes with attach and detach.
     */
    public Set<Subscriber> subscribers() {
        return subscriberRefs.keySet();
    }

    public int refcount() {
        return refcount.get();
    }

    /** Starts the current source. Starting a source that is already started does nothing. */
    public void start() {
        source().start();
    }

    /**
     * Whether {@code candidate} is the source of this attribute subscription and
     * the attribute subscription is open.
     */
    boolean isSource(Source candidate) {
        synchronized (lock) {
            return !closed && source == candidate;
        }
    }

    /**
     * Accepts a value of a PIP, if {@code from} is the current source. The time of
     * an attribute binding serves the audit of a decision only. A value that
     * cannot be timestamped is accepted all the same, at the epoch, which marks its
     * time as unknown.
     */
    void accept(Source from, Value value) {
        Instant observedAt;
        try {
            observedAt = timestampSource.instant();
        } catch (RuntimeException failure) {
            if (clockFailureLog.isDue()) {
                log.error(ERROR_CLOCK_FAILED, id, failure.getMessage(), failure);
            }
            observedAt = Instant.EPOCH;
        }
        acceptLock.lock();
        try {
            if (!accept(from, Optional.of(new AttributeBinding(value, observedAt)))) {
                return;
            }
        } finally {
            acceptLock.unlock();
        }
        try {
            onValue.accept(value);
        } catch (RuntimeException e) {
            if (handlerFailureLog.isDue()) {
                log.error(ERROR_ONVALUE_THREW, id, e.getMessage(), e);
            }
        }
    }

    /**
     * Accepts an attribute binding, if {@code from} is the current source. The
     * caller holds the broker lock.
     *
     * @return whether the attribute binding was accepted
     */
    boolean accept(Source from, Optional<AttributeBinding> binding) {
        synchronized (lock) {
            if (closed || source != from) {
                return false;
            }
            attributeBinding = binding;
            return true;
        }
    }

    /**
     * Idempotent. Closes the source. The attribute binding stays readable. The
     * broker removes the attribute subscription before it closes it.
     */
    public void close() {
        Source toClose;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed  = true;
            toClose = source;
            source  = NoSource.INSTANCE;
        }
        toClose.close();
        log.debug(DEBUG_CLOSED, id);
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }
}
