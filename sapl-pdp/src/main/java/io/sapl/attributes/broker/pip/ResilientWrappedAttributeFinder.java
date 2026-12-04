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
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Wraps the attribute finder of a PIP for one invocation and applies the
 * options of the invocation to it. The raw attribute finder may deliver one
 * value, many values, nothing, or fail. The wrapper turns that into a {@link
 * Stream}{@code <Value>} that never ends until {@link #close()} is called.
 * <p>
 * A reader thread runs the polling loop. One poll calls the raw attribute
 * finder, reads the stream it returns and writes every value to the output
 * buffer, which holds only the latest value. When the stream ends, the loop
 * sleeps for {@code pollInterval} and polls again.
 * <p>
 * One poll consists of one or more attempts. An attempt fails when the raw
 * attribute finder throws, when its stream fails, or when no first value
 * arrives within {@code initialTimeOut}. A failed attempt is retried up to
 * {@code retries} times. The pauses between attempts grow exponentially from
 * {@code backoff} and carry 50% jitter. Every failed attempt writes an error
 * value at once, so that the attribute does not wait for the retries without
 * a value. When the retries are used up, the wrapper writes an error value and
 * the polling loop goes on. So there is no
 * final error. The value of the next successful poll replaces the error value.
 * <p>
 * The {@code initialTimeOut} of an attempt starts before the raw attribute
 * finder is called, so the time the call takes counts against it. When it runs
 * out, the wrapper writes an error value: whether the attribute has a value is
 * not known. When the stream ends without a value, the wrapper writes {@link
 * Value#UNDEFINED}: the attribute finder told that there is none. This first
 * value placeholder is made by the wrapper, not delivered by the PIP. A wrapper
 * that takes the place of another source withholds it and the error of a
 * failed attempt as long as the attribute subscription may still hold a value
 * of the previous source, until its retries are used up. An
 * UNDEFINED or an error that the PIP itself delivers is a real value and is
 * never withheld.
 * <p>
 * The raw attribute finder is called on a thread of its own. A call that is
 * still running when {@code initialTimeOut} runs out is a time out like any
 * other and is not waited for. A stream it returns later is closed at once.
 * <p>
 * Cancellation is best-effort. {@link Stream#awaitNext(Duration)} uses a
 * cooperative interrupt to enforce {@code initialTimeOut}, and the wrapper
 * closes the raw stream at the end of an attempt. A raw stream that ignores
 * both the interrupt and {@code close} blocks the reader thread indefinitely.
 * Closing this wrapper and opening a new one releases whoever reads it, whether
 * or not the blocked reader thread ever returns.
 */
@Slf4j
final class ResilientWrappedAttributeFinder implements Stream<Value> {

    private static final String DEBUG_ATTEMPT_FAILED         = "Attribute '{}' attempt failed: {}";
    private static final String DEBUG_RAW_STREAM_CLOSE_THREW = "Closing the stream of the attribute finder threw: {}";
    static final String         ERROR_ATTEMPT_FAILED         = "Attribute '%s' failed: %s";
    static final String         ERROR_READER_FAILURE         = "The reader of attribute '%s' encountered an unexpected failure: %s.";
    static final String         ERROR_READER_FAILURE_LOG     = "The reader of attribute '{}' caught an unexpected failure. An error is surfaced and the attribute is retried after backoff.";
    static final String         ERROR_RETRIES_EXHAUSTED      = "Attribute '%s' transient failure: retries exhausted, last cause: %s";
    static final String         ERROR_TIME_OUT               = "No first value within %d ms.";

    private static final Duration READER_FAILURE_BACKOFF      = Duration.ofSeconds(1);
    private static final long     READER_FAILURE_LOG_INTERVAL = Duration.ofMinutes(1).toNanos();

    private final AttributeFinderInvocation      invocation;
    private final Supplier<Stream<Value>>        rawAttributeFinder;
    private final AtomicReference<Stream<Value>> rawStream = new AtomicReference<>();

    private final LatestSlotStream<Value> outputBuffer = new LatestSlotStream<>();
    private volatile boolean              closed       = false;

    // Whether the first value placeholder and the error of a time out are withheld, because the attribute
    // subscription may still hold a value of the previous source. Guarded by this.
    private boolean awaitingFirstValue;

    // Interrupted on close(), so that a reader thread parked in a sleep exits promptly.
    final Thread readerThread;

    // Rate-limits the unexpected-failure log.
    private long    lastFailureLogNanos;
    private boolean failureLogged;

    ResilientWrappedAttributeFinder(@NonNull AttributeFinderInvocation invocation,
            @NonNull Supplier<Stream<Value>> rawAttributeFinder) {
        this(invocation, rawAttributeFinder, false);
    }

    ResilientWrappedAttributeFinder(@NonNull AttributeFinderInvocation invocation,
            @NonNull Supplier<Stream<Value>> rawAttributeFinder,
            boolean awaitingFirstValue) {
        this.invocation         = invocation;
        this.rawAttributeFinder = rawAttributeFinder;
        this.awaitingFirstValue = awaitingFirstValue;
        this.readerThread       = Thread.ofVirtual()
                .name("ResilientWrappedAttributeFinder-reader-" + invocation.attributeName().full())
                .start(this::pollingLoop);
    }

    @Override
    public Value awaitNext() throws InterruptedException {
        if (closed) {
            return null;
        }
        val next = outputBuffer.awaitNext();
        if (closed) {
            return null;
        }
        return next;
    }

    @Override
    public Poll<Value> tryNext() {
        if (closed) {
            return Poll.done();
        }
        return outputBuffer.tryNext();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        // Interrupt so a thread parked in a sleep notices the close immediately.
        readerThread.interrupt();
        outputBuffer.close();
        val openRawStream = rawStream.getAndSet(null);
        if (openRawStream != null) {
            // The stream of the PIP is closed on a thread of its own: a close that
            // blocks holds up only its own attribute, never whoever releases it.
            Thread.startVirtualThread(() -> safeClose(openRawStream));
        }
    }

    private void pollingLoop() {
        while (!closed) {
            try {
                pollWithRetries();
                sleepIfNotClosed(invocation.options().pollInterval());
            } catch (Throwable t) {
                // The reader thread must never die. pollWithRetries already handles transient
                // failures of a PIP, so reaching here is an unexpected fault. It is surfaced as
                // an error value and logged at a limited rate, and the loop backs off, so that
                // a fault that repeats degrades to a slow heartbeat.
                recoverFromReaderFailure(t);
            }
        }
    }

    private void recoverFromReaderFailure(Throwable failure) {
        logReaderFailure(failure);
        try {
            publish(Value.error(ERROR_READER_FAILURE.formatted(invocation.attributeName().full(), failure.toString())));
        } catch (Throwable ignored) {
            // Recovery must never throw out of the loop. The failure is dropped and the reader thread lives on.
        }
        sleepIfNotClosed(READER_FAILURE_BACKOFF);
    }

    private void logReaderFailure(Throwable failure) {
        val now = System.nanoTime();
        if (!failureLogged || now - lastFailureLogNanos >= READER_FAILURE_LOG_INTERVAL) {
            log.error(ERROR_READER_FAILURE_LOG, invocation.attributeName().full(), failure);
            lastFailureLogNanos = now;
            failureLogged       = true;
        }
    }

    private void pollWithRetries() {
        long             retriesLeft = invocation.options().retries();
        int              retryIndex  = 0;
        RuntimeException lastCause;
        while (!closed) {
            try {
                attempt();
                return;
            } catch (TimeoutException e) {
                val timeOut = ERROR_TIME_OUT.formatted(invocation.options().initialTimeOut().toMillis());
                publishUnlessAwaitingFirstValue(Value.error(timeOut));
                lastCause = new RuntimeException(timeOut);
            } catch (RuntimeException e) {
                log.debug(DEBUG_ATTEMPT_FAILED, invocation.attributeName().full(), e.getMessage());
                publishUnlessAwaitingFirstValue(
                        Value.error(ERROR_ATTEMPT_FAILED.formatted(invocation.attributeName().full(), e.getMessage())));
                lastCause = e;
            } catch (InterruptedException e) {
                if (closed) {
                    // close() requested the interrupt: honour it and exit promptly.
                    Thread.currentThread().interrupt();
                    return;
                }
                // An untrusted raw stream interrupted us without a close request.
                // Clear the flag and treat it as an ordinary transient failure so the
                // retry path backs off instead of busy-spinning sleeplessly.
                Thread.interrupted();
                lastCause = new RuntimeException(e);
            }
            if (retriesLeft <= 0) {
                publish(Value.error(
                        ERROR_RETRIES_EXHAUSTED.formatted(invocation.attributeName().full(), lastCause.getMessage())));
                return;
            }
            retriesLeft--;
            if (!sleepIfNotClosed(jitteredBackoff(invocation.options().backoff(), retryIndex))) {
                return;
            }
            retryIndex++;
        }
    }

    /**
     * Exponential backoff with 50% jitter. Delay for retry index
     * {@code n} is {@code base * 2^n}, then offset by a uniform
     * random in {@code [-50%, +50%]}. The delay, jitter included, is capped
     * at one hour. A positive base shorter than a millisecond counts as one
     * millisecond. Total by contract: it returns a non-negative
     * {@link Duration} for every {@code retryIndex >= 0} and never throws, so
     * the retries of the reader thread cannot fail here.
     */
    static Duration jitteredBackoff(Duration base, int retryIndex) {
        if (!base.isPositive()) {
            return Duration.ZERO;
        }
        long capMillis  = Duration.ofHours(1).toMillis();
        long baseMillis = base.compareTo(Duration.ofHours(1)) >= 0 ? capMillis : Math.max(1, base.toMillis());
        long shifted;
        if (retryIndex >= 62 || baseMillis > (capMillis >> retryIndex)) {
            // Shift would overflow or exceed the cap. Clamp to the cap.
            shifted = capMillis;
        } else {
            shifted = baseMillis << retryIndex;
        }
        long jitterRange = shifted / 2;
        if (jitterRange == 0) {
            return Duration.ofMillis(shifted);
        }
        long jittered = shifted + ThreadLocalRandom.current().nextLong(-jitterRange, jitterRange + 1);
        return Duration.ofMillis(Math.clamp(jittered, 1, capMillis));
    }

    /**
     * Calls the raw attribute finder once and reads its stream to the end. Throws
     * on any failure, so that the caller decides about a retry. The time the call
     * takes counts against {@code initialTimeOut}. A time out too long to count
     * in nanoseconds waits for the longest time that can be counted.
     */
    private void attempt() throws InterruptedException, TimeoutException {
        val deadline = System.nanoTime() + TimeUnit.NANOSECONDS.convert(invocation.options().initialTimeOut());
        val opened   = open(deadline);
        rawStream.set(opened);
        try {
            // close() may have run before rawStream.set(opened) and
            // therefore missed closing this stream. Re-check now that
            // rawStream is published so the finally block can close
            // it without waiting out initialTimeOut on awaitNext.
            if (closed) {
                return;
            }
            val first = firstValue(opened, deadline);
            if (first == null) {
                publishUnlessAwaitingFirstValue(Value.UNDEFINED);
                return;
            }
            publish(first);
            drain(opened);
        } finally {
            if (rawStream.compareAndSet(opened, null)) {
                safeClose(opened);
            }
            // If compareAndSet failed, close() already took ownership of the
            // stream and closed it. Do not close it twice.
        }
    }

    /**
     * Calls the raw attribute finder on a thread of its own and waits for its
     * stream until the deadline. A call still running at the deadline is a time
     * out, and a stream it returns later is closed when it arrives.
     */
    private Stream<Value> open(long deadline) throws InterruptedException, TimeoutException {
        val call = CompletableFuture.supplyAsync(rawAttributeFinder, Thread::startVirtualThread);
        try {
            return call.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            if (e.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(e.getCause());
        } catch (TimeoutException | InterruptedException e) {
            call.thenAccept(ResilientWrappedAttributeFinder::safeClose);
            throw e;
        }
    }

    /**
     * The first value of a stream within the deadline. A deadline that has passed
     * when the raw attribute finder returned, or when the first value or the end
     * of the stream is read, is a time out, also when the stream has a value or
     * its end ready.
     */
    private static Value firstValue(Stream<Value> raw, long deadline) throws InterruptedException, TimeoutException {
        val remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new TimeoutException();
        }
        val first = raw.awaitNext(Duration.ofNanos(remaining));
        if (deadline - System.nanoTime() <= 0) {
            throw new TimeoutException();
        }
        return first;
    }

    private void drain(Stream<Value> raw) throws InterruptedException {
        while (!closed) {
            val next = raw.awaitNext();
            if (next == null) {
                return;
            }
            publish(next);
        }
    }

    /**
     * Writes what the wrapper itself makes of an attempt without a first value,
     * unless the attribute subscription may still hold a value of the previous
     * source.
     */
    private synchronized void publishUnlessAwaitingFirstValue(Value value) {
        if (!awaitingFirstValue) {
            publish(value);
        }
    }

    private synchronized void publish(Value value) {
        if (!closed) {
            awaitingFirstValue = false;
            outputBuffer.put(value);
        }
    }

    private boolean sleepIfNotClosed(Duration duration) {
        if (closed) {
            return false;
        }
        // Thread.sleep rejects a negative duration. Clamp a misconfigured negative to
        // zero.
        val sleep = duration.isNegative() ? Duration.ZERO : duration;
        try {
            Thread.sleep(sleep);
            return !closed;
        } catch (InterruptedException e) {
            if (closed) {
                Thread.currentThread().interrupt();
                return false;
            }
            // An interrupt without a close ends only this sleep. Throwing has cleared it,
            // so that it does not cut short every later sleep.
            return true;
        }
    }

    private static void safeClose(Stream<Value> stream) {
        try {
            AttributeSourceCall.close(stream);
        } catch (RuntimeException | Error e) {
            log.debug(DEBUG_RAW_STREAM_CLOSE_THREW, e.getMessage());
        }
    }
}
