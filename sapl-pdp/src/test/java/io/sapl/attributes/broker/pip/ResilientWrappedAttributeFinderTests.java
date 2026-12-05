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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import lombok.val;
import org.awaitility.Awaitility;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests {@link ResilientWrappedAttributeFinder}'s perpetual-poll loop, retry burst,
 * timeout watchdog, abandonment fallback, and close behaviour, all
 * driven against a {@link ControlledSource} test double instead of a
 * real PIP.
 */
@DisplayName("ResilientWrappedAttributeFinder")
class ResilientWrappedAttributeFinderTests {

    private static final Duration POLL_INTERVAL   = Duration.ofMillis(20);
    private static final Duration BACKOFF         = Duration.ofMillis(10);
    private static final Duration INITIAL_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration AWAIT_BUDGET    = Duration.ofSeconds(2);

    private static final AttributeAccessContext EMPTY_CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private static AttributeFinderInvocation invocation(String name) {
        return invocation(name, INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 0L);
    }

    private static AttributeFinderInvocation invocation(String name, Duration initialTimeOut, Duration pollInterval,
            Duration backoff, long retries) {
        return new AttributeFinderInvocation("test-pdp", "test." + name, List.of(),
                new AttributeOptions(initialTimeOut, pollInterval, backoff, Duration.ZERO, retries, false),
                EMPTY_CONTEXT);
    }

    /** The next value that is no error. The errors of failed attempts before it are legal and skipped. */
    private static Value firstValueAfterErrors(Stream<Value> stream) throws InterruptedException {
        var next = stream.awaitNext();
        while (next instanceof ErrorValue) {
            next = stream.awaitNext();
        }
        return next;
    }

    private static Value valueOrNull(Poll<Value> poll) {
        return poll instanceof Poll.Value(Value v) ? v : null;
    }

    @Test
    @DisplayName("backoff stays non-negative and within one hour, jitter included, across all retry indices")
    void whenRetryIndexGrowsThenBackoffNeverOverflows() {
        val base     = Duration.ofMillis(1000);
        val maxDelay = Duration.ofHours(1);
        for (int retryIndex = 0; retryIndex <= 64; retryIndex++) {
            val delay = ResilientWrappedAttributeFinder.jitteredBackoff(base, retryIndex);
            assertThat(delay).as("retryIndex %d", retryIndex).isGreaterThanOrEqualTo(Duration.ZERO)
                    .isLessThanOrEqualTo(maxDelay);
        }
    }

    @ParameterizedTest(name = "a base of {0}")
    @MethodSource
    @DisplayName("a positive base too short or too long to count in milliseconds gives a delay that is positive and within one hour")
    void whenTheBaseIsNotCountableInMillisecondsThenTheDelayIsPositiveAndWithinOneHour(Duration base) {
        assertThat(ResilientWrappedAttributeFinder.jitteredBackoff(base, 10)).isPositive()
                .isLessThanOrEqualTo(Duration.ofHours(1));
    }

    static List<Duration> whenTheBaseIsNotCountableInMillisecondsThenTheDelayIsPositiveAndWithinOneHour() {
        return List.of(Duration.ofNanos(500_000), Duration.ofSeconds(Long.MAX_VALUE));
    }

    @Nested
    @DisplayName("happy path")
    class HappyPath {

        @Test
        @DisplayName("source emits one value then completes; reader thread waits pollInterval and re-invokes the supplier")
        void whenAPollEndsCleanlyThenPollIntervalThenNextPoll() throws Exception {
            val v1Seen = new CountDownLatch(1);
            val v2Seen = new CountDownLatch(1);
            // Every next poll waits until the value of the previous one is seen, so none overwrites it unseen.
            val source = new ControlledSource(() -> oneShot(Value.of("v1")),
                    gated(v1Seen, () -> oneShot(Value.of("v2"))), gated(v2Seen, ScriptedStream::new));
            try (val stream = new ResilientWrappedAttributeFinder(invocation("a"), source)) {
                assertThat(stream.awaitNext()).isEqualTo(Value.of("v1"));
                v1Seen.countDown();
                assertThat(stream.awaitNext()).isEqualTo(Value.of("v2"));
            } finally {
                v1Seen.countDown();
                v2Seen.countDown();
            }
        }

        @Test
        @DisplayName("source emits multiple values within a poll and all reach the sink (latest-wins)")
        void whenMultipleEmissionsThenAllReachSink() throws Exception {
            // The stream stays open, so the poll does not end between the values.
            val raw    = new ScriptedStream();
            val source = new ControlledSource(() -> raw);
            try (val stream = new ResilientWrappedAttributeFinder(invocation("multi"), source)) {
                raw.emit(Value.of("a"));
                assertThat(stream.awaitNext()).isEqualTo(Value.of("a"));
                raw.emit(Value.of("b"));
                assertThat(stream.awaitNext()).isEqualTo(Value.of("b"));
            }
        }
    }

    @Nested
    @DisplayName("timeout")
    class Timeout {

        @Test
        @DisplayName("a first value slower than initialTimeOut publishes an error value and is retried")
        void whenFirstValueSlowerThanTimeOutThenErrorValueThenRetry() throws Exception {
            val firstInner  = new ScriptedStream();   // never emits, never completes
            val secondInner = new ScriptedStream();
            secondInner.emit(Value.of("recovered"));
            // Intentionally do not complete: keeps the poll open and isolates
            // this test from the empty-completion path.
            val errorSeen = new CountDownLatch(1);
            val source    = new ControlledSource(() -> firstInner, gated(errorSeen, () -> secondInner));

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("slow", Duration.ofMillis(50), POLL_INTERVAL, BACKOFF, 1L), source)) {
                assertThat(stream.awaitNext())
                        .isEqualTo(Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(50L)));
                errorSeen.countDown();
                assertThat(stream.awaitNext()).isEqualTo(Value.of("recovered"));
            } finally {
                errorSeen.countDown();
            }
        }

        @Test
        @DisplayName("the time the attribute finder takes to return its stream counts against initialTimeOut")
        void whenTheAttributeFinderIsSlowToReturnThenThatTimeCountsAgainstTheTimeOut() throws Exception {
            // The call takes 800 ms of the 1000 ms and the first value follows 400 ms later. Counted from
            // before the call that is late. Counted from after the call it would be in time.
            val source = new ControlledSource(() -> {
                LockSupport.parkNanos(Duration.ofMillis(800).toNanos());
                return readLate(Duration.ofMillis(400), Value.of("late"));
            });
            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("slowCall", Duration.ofMillis(1000), Duration.ofHours(1), Duration.ofHours(1), 1L),
                    source)) {
                assertThat(stream.awaitNext())
                        .isEqualTo(Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(1000L)));
            }
        }

        @Test
        @org.junit.jupiter.api.Timeout(10)
        @DisplayName("an attribute finder that is still running when initialTimeOut has passed is a time out that does not wait for it, and the stream it returns later is closed")
        void whenTheAttributeFinderIsStillRunningAtTheTimeOutThenTheTimeOutDoesNotWaitForIt() throws Exception {
            val release    = new CountDownLatch(1);
            val lateClosed = new CountDownLatch(1);
            val source     = new ControlledSource(() -> {
                               while (release.getCount() > 0) {
                                   LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
                               }
                               return new ScriptedStream() {
                                                  @Override
                                                  public void close() {
                                                      super.close();
                                                      lateClosed.countDown();
                                                  }
                                              };
                           });
            try (val wrapper = new ResilientWrappedAttributeFinder(
                    invocation("hangingCall", Duration.ofMillis(50), Duration.ofHours(1), Duration.ofHours(1), 1L),
                    source)) {
                val timedOut = wrapper.awaitNext();
                release.countDown();
                assertThat(List.of(timedOut, lateClosed.await(5, TimeUnit.SECONDS))).containsExactly(
                        Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(50L)), true);
            } finally {
                release.countDown();
            }
        }

        @ParameterizedTest(name = "its stream has {0} ready")
        @MethodSource
        @DisplayName("an attribute finder that returns after initialTimeOut has passed is a time out, also when its stream has a value or its end ready")
        void whenTheAttributeFinderReturnsAfterTheTimeOutThenTheAttemptIsATimeOut(String ready,
                Supplier<Stream<Value>> stream) throws Exception {
            val timeOut = Duration.ofMillis(50);
            val source  = new ControlledSource(() -> {
                            LockSupport.parkNanos(timeOut.multipliedBy(4).toNanos());
                            return stream.get();
                        });
            try (val wrapper = new ResilientWrappedAttributeFinder(
                    invocation("lateCall", timeOut, Duration.ofHours(1), Duration.ofHours(1), 1L), source)) {
                assertThat(wrapper.awaitNext())
                        .isEqualTo(Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(50L)));
            }
        }

        static List<Arguments> whenTheAttributeFinderReturnsAfterTheTimeOutThenTheAttemptIsATimeOut() {
            return List.of(arguments("a value", (Supplier<Stream<Value>>) () -> readyWith(Value.of("late"))),
                    arguments("its end", (Supplier<Stream<Value>>) () -> readyWith(null)));
        }

        @Test
        @DisplayName("a first value that is read only after initialTimeOut has passed is a time out, although the attribute finder returned in time")
        void whenTheFirstValueIsReadAfterTheTimeOutThenTheAttemptIsATimeOut() throws Exception {
            val timeOut = Duration.ofMillis(50);
            val source  = new ControlledSource(() -> readLate(timeOut.multipliedBy(4), Value.of("late")));
            try (val wrapper = new ResilientWrappedAttributeFinder(
                    invocation("lateRead", timeOut, Duration.ofHours(1), Duration.ofHours(1), 1L), source)) {
                assertThat(wrapper.awaitNext())
                        .isEqualTo(Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(50L)));
            }
        }

        @Test
        @DisplayName("an initialTimeOut too long to count in nanoseconds waits for the first value instead of failing every attempt")
        void whenTheTimeOutIsTooLongToCountInNanosecondsThenTheFirstValueIsDelivered() throws Exception {
            val source = new ControlledSource(() -> oneShot(Value.of("v1")));
            try (val wrapper = new ResilientWrappedAttributeFinder(
                    invocation("longWait", Duration.ofSeconds(Long.MAX_VALUE), Duration.ofHours(1), BACKOFF, 0L),
                    source)) {
                assertThat(wrapper.awaitNext()).isEqualTo(Value.of("v1"));
            }
        }

    }

    @Nested
    @DisplayName("retry burst")
    class RetryBurst {

        @Test
        @org.junit.jupiter.api.Timeout(10)
        @DisplayName("a failed attempt publishes its error at once, before the retries are used up")
        void whenAnAttemptFailsThenItsErrorIsPublishedAtOnce() throws Exception {
            val                     attempts   = new AtomicInteger();
            Supplier<Stream<Value>> source     = () -> {
                                                   attempts.incrementAndGet();
                                                   throw new IllegalStateException("boom");
                                               };
            val                     invocation = invocation("failsAtOnce", INITIAL_TIMEOUT, Duration.ofHours(1),
                    Duration.ofHours(1), 3L);
            try (val stream = new ResilientWrappedAttributeFinder(invocation, source)) {
                assertThat(List.of(stream.awaitNext(), attempts.get())).containsExactly(Value.error(
                        ResilientWrappedAttributeFinder.ERROR_ATTEMPT_FAILED.formatted("test.failsAtOnce", "boom")), 1);
            }
        }

        @Test
        @DisplayName("raw errors then succeeds: retry yields the new value")
        void whenInnerErrorsThenSucceedsThenRetryRecovers() throws Exception {
            val erroring = new ScriptedStream();
            erroring.error(new RuntimeException("boom"));
            val good = new ScriptedStream();
            good.emit(Value.of("ok"));
            good.complete();
            val source = new ControlledSource(() -> erroring, () -> good);

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("retryOk", INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 1L), source)) {

                assertThat(firstValueAfterErrors(stream)).isEqualTo(Value.of("ok"));
            }
        }

        @Test
        @DisplayName("retries exhausted publishes transient ErrorValue; outer poll loop continues")
        void whenRetriesExhaustedThenErrorValueThenNextPollRecovers() throws Exception {
            val first = new ScriptedStream();
            first.error(new RuntimeException("first-fail"));
            val second = new ScriptedStream();
            second.error(new RuntimeException("second-fail"));
            val third = new ScriptedStream();
            third.emit(Value.of("after-burst"));
            third.complete();
            val errorSeen = new CountDownLatch(1);
            val source    = new ControlledSource(() -> first, () -> second, gated(errorSeen, () -> third));

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("burst", INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 1L), source)) {

                val transientErr = stream.awaitNext();
                errorSeen.countDown();
                assertThat(transientErr).isInstanceOf(ErrorValue.class);

                assertThat(firstValueAfterErrors(stream)).isEqualTo(Value.of("after-burst"));
            }
        }

        @Test
        @DisplayName("supplier itself throws repeatedly: ErrorValue published, outer poll loop continues")
        void whenSupplierThrowsRepeatedlyThenErrorValueAndContinues() throws Exception {
            val                     attempts = new AtomicInteger();
            Supplier<Stream<Value>> source   = () -> {
                                                 val n = attempts.incrementAndGet();
                                                 if (n < 3) {
                                                     throw new RuntimeException("supplier-fail-" + n);
                                                 }
                                                 val good = new ScriptedStream();
                                                 good.emit(Value.of("supplier-ok"));
                                                 good.complete();
                                                 return good;
                                             };

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("supplierThrows", INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 1L), source)) {

                val transientErr = stream.awaitNext();
                assertThat(transientErr).isInstanceOf(ErrorValue.class);

                assertThat(firstValueAfterErrors(stream)).isEqualTo(Value.of("supplier-ok"));
            }
        }

        @Test
        @org.junit.jupiter.api.Timeout(10)
        @DisplayName("an Error that escapes the retry guard does not kill the reader thread: error value published, then recovery")
        void whenSupplierThrowsErrorThenReaderThreadSurvivesAndRecovers() throws Exception {
            val                     attempts = new AtomicInteger();
            Supplier<Stream<Value>> source   = () -> {
                                                 if (attempts.getAndIncrement() == 0) {
                                                     // pollWithRetries does not catch Error, so the immortal reader
                                                     // thread
                                                     // guard must contain it.
                                                     throw new AssertionError("reader-error");
                                                 }
                                                 val good = new ScriptedStream();
                                                 good.emit(Value.of("recovered"));
                                                 good.complete();
                                                 return good;
                                             };

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("readerError", INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 1L), source)) {

                assertThat(stream.awaitNext()).isInstanceOf(ErrorValue.class);
                assertThat(stream.awaitNext()).isEqualTo(Value.of("recovered"));
            }
        }
    }

    @Nested
    @DisplayName("raw stream interrupt")
    class InnerStreamInterrupt {

        @Test
        @org.junit.jupiter.api.Timeout(10)
        @DisplayName("an untrusted raw stream that throws InterruptedException while the resilient wrapped attribute finder is open is "
                + "treated as a transient failure: the reader thread recovers and delivers the value of the next poll")
        void whenInnerThrowsInterruptedWhileOpenThenReaderThreadRecoversAndDeliversNextValue() throws Exception {
            val interrupting = new InterruptingStream();
            val good         = new ScriptedStream();
            good.emit(Value.of("recovered"));
            good.complete();
            val source = new ControlledSource(() -> interrupting, () -> good);

            try (val stream = new ResilientWrappedAttributeFinder(
                    invocation("innerInterrupt", INITIAL_TIMEOUT, POLL_INTERVAL, BACKOFF, 1L), source)) {

                assertThat(stream.awaitNext()).isEqualTo(Value.of("recovered"));
            }
        }

        @Test
        @DisplayName("an interrupt without a close during the poll interval ends that one wait, and an attribute finder that keeps failing is not called without pause afterwards")
        void whenInterruptedWithoutCloseDuringThePollIntervalThenLaterWaitsStillPause() {
            val calls  = new AtomicInteger();
            val source = (Supplier<Stream<Value>>) () -> {
                           calls.incrementAndGet();
                           throw new IllegalStateException("The attribute finder under test fails.");
                       };
            try (val wrapper = new ResilientWrappedAttributeFinder(
                    invocation("interruptedWait", INITIAL_TIMEOUT, Duration.ofHours(1), Duration.ofHours(1), 0L),
                    source)) {
                Awaitility.await().atMost(AWAIT_BUDGET)
                        .until(() -> calls.get() == 1 && wrapper.readerThread.getState() == Thread.State.TIMED_WAITING);
                wrapper.readerThread.interrupt();
                Awaitility.await().atMost(AWAIT_BUDGET)
                        .until(() -> calls.get() >= 2 && wrapper.readerThread.getState() == Thread.State.TIMED_WAITING);
                Awaitility.await().during(Duration.ofMillis(200)).atMost(AWAIT_BUDGET).until(() -> calls.get() == 2);
            }
        }
    }

    @Nested
    @DisplayName("close")
    class Close {

        @Test
        @DisplayName("close in the middle of a poll terminates the reader thread and awaitNext of the sink returns null")
        void whenClosedInTheMiddleOfAPollThenAwaitNextReturnsNull() throws Exception {
            val raw    = new ScriptedStream();   // never emits
            val source = new ControlledSource(() -> raw);

            val stream = new ResilientWrappedAttributeFinder(invocation("closeMid"), source);

            Thread.startVirtualThread(() -> {
                try {
                    // No observable state to await: the sink parks in awaitNext, so wait a real
                    // interval to let it block first.
                    Thread.sleep(Duration.ofMillis(50));
                    stream.close();
                } catch (InterruptedException ignored) {
                    // Test cleanup helper: the close-after-delay closure is fire-and-forget. If
                    // interrupted we simply skip the close.
                }
            });

            assertThat(stream.awaitNext()).isNull();
            Awaitility.await().atMost(AWAIT_BUDGET).until(() -> !stream.readerThread.isAlive());
        }

        @Test
        @DisplayName("close is idempotent")
        void whenClosedTwiceThenNoError() throws Exception {
            val source = new ControlledSource(() -> {
                           val s = new ScriptedStream();
                           s.emit(Value.of("x"));
                           s.complete();
                           return s;
                       });
            val stream = new ResilientWrappedAttributeFinder(invocation("twice"), source);
            stream.close();
            stream.close();
        }

        @Test
        @DisplayName("after close, tryNext returns Done")
        void whenClosedThenTryNextDone() {
            val source = new ControlledSource();
            val stream = new ResilientWrappedAttributeFinder(invocation("done"), source);
            stream.close();

            assertThat(stream.tryNext()).isEqualTo(Poll.done());
        }

        @Test
        @DisplayName("close during backoff sleep between failed attempts: the reader thread exits cleanly without "
                + "waiting out the remaining backoff")
        void whenClosedDuringRetryBackoffSleepThenReaderThreadExitsCleanly() throws Exception {
            // Supplier always throws so the reader thread is forced into the retry-burst loop:
            // attempt fails, retry counter decrements, reader thread sleeps `backoff` jittered,
            // attempt fails again, ad infinitum. Close mid-sleep is the path under test.
            val supplierInvoked = new AtomicInteger();
            val supplier        = (Supplier<Stream<Value>>) () -> {
                                    supplierInvoked.incrementAndGet();
                                    throw new RuntimeException("boom");
                                };
            // Long enough that we close during a backoff sleep, not during an attempt.
            val backoff = Duration.ofSeconds(5);
            val stream  = new ResilientWrappedAttributeFinder(
                    invocation("backoffSleepClose", INITIAL_TIMEOUT, POLL_INTERVAL, backoff, 1L), supplier);

            // Wait until the first attempt has run and the reader thread has parked in the backoff
            // sleep.
            Awaitility.await().atMost(AWAIT_BUDGET).until(
                    () -> supplierInvoked.get() >= 1 && stream.readerThread.getState() == Thread.State.TIMED_WAITING);

            stream.close();
            assertThat(stream.awaitNext()).isNull();
            // The budget is well below the backoff, so the reader thread did not wait it out.
            Awaitility.await().atMost(AWAIT_BUDGET).until(() -> !stream.readerThread.isAlive());
        }

        @Test
        @DisplayName("close during the forwarding loop (reader thread awaiting the next emission inside drain): "
                + "the reader thread exits cleanly")
        void whenClosedDuringForwardingLoopThenReaderThreadExitsCleanly() throws Exception {
            val raw = new ScriptedStream();
            raw.emit(Value.of("v1"));
            // Intentionally not completed: reader thread publishes v1 then re-enters
            // drain's awaitNext, which is the path under test for close.
            val source = new ControlledSource(() -> raw);
            val stream = new ResilientWrappedAttributeFinder(invocation("drainClose"), source);

            // Wait until v1 has surfaced. At that point the reader thread is parked in drain.
            Awaitility.await().atMost(AWAIT_BUDGET).until(() -> Value.of("v1").equals(valueOrNull(stream.tryNext())));

            stream.close();
            assertThat(stream.awaitNext()).isNull();
            Awaitility.await().atMost(AWAIT_BUDGET).until(() -> !stream.readerThread.isAlive());
        }

        @Test
        @DisplayName("close interrupts a reader thread parked in the poll-interval sleep so its virtual thread terminates "
                + "promptly instead of lingering until the interval elapses")
        void whenClosedWhilePollSleepingThenReaderThreadThreadTerminates() throws Exception {
            val source   = new ControlledSource(() -> oneShot(Value.of("v1")));
            val longPoll = invocation("pollSleepClose", INITIAL_TIMEOUT, Duration.ofHours(1), BACKOFF, 0L);
            try (val stream = new ResilientWrappedAttributeFinder(longPoll, source)) {
                // Consume the value, then wait until the reader thread parks in the one-hour poll sleep.
                assertThat(stream.awaitNext()).isEqualTo(Value.of("v1"));
                Awaitility.await().atMost(AWAIT_BUDGET)
                        .until(() -> stream.readerThread.getState() == Thread.State.TIMED_WAITING);

                stream.close();

                Awaitility.await().atMost(AWAIT_BUDGET).until(() -> !stream.readerThread.isAlive());
                assertThat(stream.readerThread.isAlive()).isFalse();
            }
        }
    }

    private static Stream<Value> oneShot(Value v) {
        val s = new ScriptedStream();
        s.emit(v);
        s.complete();
        return s;
    }

    /**
     * Supplier whose successive calls return preconfigured streams.
     * Counts invocations for assertions.
     */
    private static final class ControlledSource implements Supplier<Stream<Value>> {

        private final List<Supplier<Stream<Value>>> scripts;
        private final AtomicInteger                 cursor      = new AtomicInteger();
        private final AtomicInteger                 invocations = new AtomicInteger();

        @SafeVarargs
        ControlledSource(Supplier<Stream<Value>>... scripts) {
            this.scripts = List.of(scripts);
        }

        @Override
        public Stream<Value> get() {
            invocations.incrementAndGet();
            val idx = cursor.getAndIncrement();
            if (idx >= scripts.size()) {
                // After scripted runs are exhausted, return an empty quickly-completing stream.
                val s = new ScriptedStream();
                s.complete();
                return s;
            }
            return scripts.get(idx).get();
        }

        int invocations() {
            return invocations.get();
        }
    }

    /**
     * Scriptable {@link Stream} test double backed by a
     * {@link LatestSlotStream}. Tests can drive emit/error/complete
     * from any thread.
     */
    private static class ScriptedStream implements Stream<Value> {

        protected final LatestSlotStream<Value> backing = new LatestSlotStream<>();

        void emit(Value v) {
            backing.put(v);
        }

        void error(RuntimeException e) {
            backing.put(Value.error(e.getMessage()));
            backing.close();
        }

        void complete() {
            backing.close();
        }

        @Override
        public Value awaitNext() throws InterruptedException {
            val next = backing.awaitNext();
            if (next instanceof ErrorValue) {
                throw new RuntimeException(((ErrorValue) next).message());
            }
            return next;
        }

        @Override
        public Poll<Value> tryNext() {
            return backing.tryNext();
        }

        @Override
        public void close() {
            backing.close();
        }
    }

    /** A stream with its end ready, after the value if one is given. Its timed read returns at once. */
    private static Stream<Value> readyWith(@Nullable Value value) {
        val ready = new ReadyStream();
        if (value != null) {
            ready.emit(value);
        }
        ready.complete();
        return ready;
    }

    /** A stream whose timed read returns its value only after the given delay, whatever time out it is given. */
    private static Stream<Value> readLate(Duration delay, Value value) {
        val late = new ScriptedStream() {
            @Override
            public Value awaitNext(Duration timeout) throws InterruptedException {
                LockSupport.parkNanos(delay.toNanos());
                return awaitNext();
            }
        };
        late.emit(value);
        late.complete();
        return late;
    }

    /** A call of the attribute finder that waits until the test has seen the value before. */
    private static Supplier<Stream<Value>> gated(CountDownLatch seen, Supplier<Stream<Value>> call) {
        return () -> {
            try {
                if (!seen.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The test did not see the value before in time.");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return call.get();
        };
    }

    private static final class ReadyStream extends ScriptedStream {

        @Override
        public Value awaitNext(Duration timeout) throws InterruptedException {
            return awaitNext();
        }
    }

    /**
     * Raw stream double modelling an untrusted PIP that throws
     * {@link InterruptedException} from {@code awaitNext} although the
     * resilient wrapped attribute finder did not request the interrupt. The first call
     * throws. Later calls would block, but the reader thread never reaches them
     * once it correctly treats the interrupt as a transient failure
     * and moves to the next poll.
     */
    private static final class InterruptingStream implements Stream<Value> {

        @Override
        public Value awaitNext() throws InterruptedException {
            throw new InterruptedException("untrusted raw interrupt");
        }

        @Override
        public Poll<Value> tryNext() {
            return Poll.empty();
        }

        @Override
        public void close() {
            // no resources to release
        }
    }

}
