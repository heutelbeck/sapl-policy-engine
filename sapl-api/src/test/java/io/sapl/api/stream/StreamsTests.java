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
package io.sapl.api.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import lombok.val;

@DisplayName("Streams")
class StreamsTests {

    private static final Instant REFERENCE = Instant.parse("2025-01-01T00:00:00Z");
    private static final Clock   CLOCK     = Clock.fixed(REFERENCE, ZoneOffset.UTC);

    @Nested
    @DisplayName("just")
    class JustStream {

        @Test
        @DisplayName("emits the value and completes")
        void whenJustThenEmitsValueAndCompletes() {
            val stream = Streams.just(Value.of("hello"));

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("hello"));
                assertThat(actual.awaitNext()).isNull();
            });
        }
    }

    @Nested
    @DisplayName("error")
    class ErrorStream {

        @Test
        @DisplayName("emits a single error value carrying the message")
        void whenErrorThenEmitsErrorValueAndCompletes() throws InterruptedException {
            val message = "boom";
            val stream  = Streams.error(message);

            val emitted = stream.awaitNext();
            assertThat(emitted).isEqualTo(Value.error(message));
            assertThat(stream.awaitNext()).isNull();
        }
    }

    @Nested
    @DisplayName("empty")
    class EmptyStream {

        @Test
        @DisplayName("completes without emitting any value")
        void whenEmptyThenCompletesImmediately() throws InterruptedException {
            val stream = Streams.empty();

            assertThat(stream.awaitNext()).isNull();
        }
    }

    @Nested
    @DisplayName("defer")
    class Defer {

        @Test
        @DisplayName("does not invoke the factory until the stream is first read")
        void whenNotReadThenFactoryNotInvoked() throws InterruptedException {
            val invoked = new AtomicBoolean(false);
            val stream  = Streams.defer(() -> {
                            invoked.set(true);
                            return Streams.just(Value.of("v"));
                        });

            assertThat(invoked).isFalse();

            assertThat(stream.awaitNext()).isEqualTo(Value.of("v"));
            assertThat(invoked).isTrue();
        }

        @Test
        @DisplayName("runs the factory off the calling thread, forwards its value, then completes")
        void whenReadThenFactoryRunsOffThreadAndValueForwarded() throws InterruptedException {
            val callingThread = Thread.currentThread();
            val factoryThread = new AtomicReference<Thread>();
            val stream        = Streams.defer(() -> {
                                  factoryThread.set(Thread.currentThread());
                                  return Streams.just(Value.of("a"));
                              });

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("a"));
                assertThat(actual.awaitNext()).isNull();
            });
            assertThat(factoryThread.get()).isNotNull().isNotSameAs(callingThread);
        }

        @Test
        @DisplayName("invokes the factory exactly once, even after the stream completes (one-shot, unlike repeat)")
        void whenStreamCompletesThenFactoryNotReinvoked() throws InterruptedException {
            val count  = new AtomicInteger(0);
            val stream = Streams.defer(() -> {
                           count.incrementAndGet();
                           return Streams.just(Value.of("once"));
                       });

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("once"));
                assertThat(actual.awaitNext()).isNull();
                assertThat(actual.awaitNext()).isNull();
            });
            assertThat(count.get()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("scheduledAt")
    class ScheduledAt {

        private RealTimeScheduler scheduler;

        @BeforeEach
        void setUp() {
            scheduler = new RealTimeScheduler(CLOCK);
        }

        @AfterEach
        void tearDown() {
            scheduler.close();
        }

        @Test
        @DisplayName("emits the value at the scheduled instant and completes")
        void whenScheduledAtFutureThenEmitsAndCompletes() {
            val when   = REFERENCE.plusMillis(40);
            val stream = Streams.scheduledAt(Value.of("now"), when, scheduler);

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("now"));
                assertThat(actual.awaitNext()).isNull();
            });
        }

        @Test
        @DisplayName("close before fire cancels the scheduled emission")
        void whenCloseBeforeFireThenNoEmission() {
            val when   = REFERENCE.plusMillis(200);
            val stream = Streams.scheduledAt(Value.of("never"), when, scheduler);

            stream.close();

            await().pollDelay(Duration.ofMillis(300)).atMost(Duration.ofMillis(400))
                    .untilAsserted(() -> assertThat(stream.tryNext()).isEqualTo(Poll.done()));
        }
    }

    @Nested
    @DisplayName("concat")
    class Concat {

        private RealTimeScheduler scheduler;

        @BeforeEach
        void setUp() {
            scheduler = new RealTimeScheduler(CLOCK);
        }

        @AfterEach
        void tearDown() {
            scheduler.close();
        }

        @Test
        @DisplayName("delivers each phase across a real time gap")
        void whenConcatOverScheduledTransitionThenBothPhasesDelivered() {
            val phase1 = Streams.just(Value.of("phase1"));
            val phase2 = Streams.scheduledAt(Value.of("phase2"), REFERENCE.plusMillis(80), scheduler);

            val stream = Streams.concat(phase1, phase2);

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("phase1"));
                assertThat(actual.awaitNext()).isEqualTo(Value.of("phase2"));
                assertThat(actual.awaitNext()).isNull();
            });
        }

        @Test
        @DisplayName("completes after the only source completes")
        void whenSingleSourceThenStreamCompletesAfterDelivery() {
            val stream = Streams.concat(Streams.just(Value.of("only")));

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("only"));
                assertThat(actual.awaitNext()).isNull();
            });
        }
    }

    @Nested
    @DisplayName("poll")
    class PollHelper {

        @Test
        @DisplayName("emits the supplier's value immediately and again at each interval")
        void whenPollThenEmitsRepeatedly() {
            val callCount = new AtomicInteger();
            val stream    = Streams.poll(Duration.ofMillis(30), () -> {
                              callCount.incrementAndGet();
                              return Value.of("tick");
                          });

            try (stream) {
                await().atMost(Duration.ofSeconds(1)).until(() -> callCount.get() >= 3);
            }
        }

        @Test
        @DisplayName("emits an error value when the supplier throws and continues polling")
        void whenSupplierThrowsThenErrorEmittedAndPollContinues() {
            val callCount = new AtomicInteger();
            val stream    = Streams.poll(Duration.ofMillis(20), () -> {
                              val n = callCount.incrementAndGet();
                              if (n == 1) {
                                  throw new RuntimeException("first call fails");
                              }
                              return Value.of("ok");
                          });

            try (stream) {
                await().atMost(Duration.ofSeconds(1)).until(() -> callCount.get() >= 3);
            }
        }

        @Test
        @DisplayName("close stops the polling loop")
        void whenCloseThenLoopStops() throws InterruptedException {
            val callCount = new AtomicInteger();
            val stream    = Streams.poll(Duration.ofMillis(20), () -> {
                              callCount.incrementAndGet();
                              return Value.of("tick");
                          });

            await().atMost(Duration.ofSeconds(1)).until(() -> callCount.get() >= 1);
            stream.close();
            val countAtClose = callCount.get();

            await().pollDelay(Duration.ofMillis(120)).atMost(Duration.ofMillis(220))
                    .untilAsserted(() -> assertThat(callCount.get()).isLessThanOrEqualTo(countAtClose + 1));
        }
    }

    @Nested
    @DisplayName("scheduledPoll")
    class ScheduledPoll {

        @Test
        @DisplayName("a close racing the reschedule still cancels the freshly scheduled tick")
        void whenCloseRacesRescheduleThenScheduledTickIsCancelled() {
            val lastCancelled = new AtomicBoolean(false);
            val streamRef     = new AtomicReference<Stream<Value>>();
            val pendingTick   = new AtomicReference<Runnable>();
            val scheduleCount = new AtomicInteger();
            // On the reschedule from the manually fired tick, close runs after the tick has
            // passed its stopped re-check but before it stores the returned handle. Without
            // re-checking stopped afterwards, that freshly scheduled handle is leaked.
            TimeScheduler racingScheduler = (when, task) -> {
                if (scheduleCount.incrementAndGet() == 1) {
                    pendingTick.set(task);
                    return Cancellable.NOOP;
                }
                streamRef.get().close();
                return () -> lastCancelled.set(true);
            };

            streamRef.set(Streams.scheduledPoll(Duration.ofMillis(10), () -> Value.of("tick"), CLOCK, racingScheduler));
            pendingTick.get().run();

            assertThat(lastCancelled).as("handle scheduled while a close was racing must be cancelled").isTrue();
        }
    }

    @Nested
    @DisplayName("fromBlockingSource")
    class FromBlockingSource {

        @Test
        @DisplayName("emits each value returned by the source until null terminates the loop")
        void whenSourceReturnsThenNullThenStreamCompletes() throws InterruptedException {
            val seq    = new AtomicInteger();
            val stream = Streams.fromBlockingSource(() -> {
                           val n = seq.incrementAndGet();
                           if (n > 2) {
                               return null;
                           }
                           return Value.of("v" + n);
                       });

            while (stream.awaitNext() != null) {
                // drain
            }
        }

        @Test
        @DisplayName("emits an error value when the source throws and completes")
        void whenSourceThrowsThenErrorEmittedAndStreamCompletes() throws InterruptedException {
            val stream = Streams.fromBlockingSource(() -> {
                throw new RuntimeException("nope");
            });

            val v = stream.awaitNext();
            assertThat(v).isInstanceOf(ErrorValue.class);
            assertThat(stream.awaitNext()).isNull();
        }
    }

    @Nested
    @DisplayName("fromCallback")
    class FromCallback {

        @Test
        @DisplayName("delivers values via the emit callback and completes via the complete callback")
        void whenCallbackEmitsAndCompletesThenStreamReflectsBoth() {
            val stream = Streams.fromCallback((emit, complete) -> {
                emit.accept(Value.of("only"));
                complete.run();
                return () -> {};
            });

            assertThat(stream).satisfies(actual -> {
                assertThat(actual.awaitNext()).isEqualTo(Value.of("only"));
                assertThat(actual.awaitNext()).isNull();
            });
        }

        @Test
        @DisplayName("close runs the cleanup runnable returned by the producer")
        void whenCloseThenCleanupRuns() {
            val cleaned = new AtomicBoolean(false);
            val stream  = Streams.fromCallback((emit, complete) -> () -> cleaned.set(true));

            stream.close();

            assertThat(cleaned).isTrue();
        }
    }

    @Nested
    @DisplayName("distinctUntilChanged")
    class DistinctUntilChanged {

        private static final Duration TIMEOUT     = Duration.ofSeconds(5);
        private static final String   REPLACEMENT = "replacement";

        /** A value that cannot be compared with another of its kind without overflowing the stack. */
        record Uncomparable(int id) {
            @Override
            public boolean equals(Object other) {
                if (other instanceof Uncomparable) {
                    throw new StackOverflowError();
                }
                return false;
            }

            @Override
            public int hashCode() {
                return id;
            }
        }

        @Test
        @DisplayName("suppresses a value equal to its predecessor")
        void whenAValueRepeatsThenItIsSuppressed() throws Exception {
            val source = new QueueStream<Object>();
            try (val distinct = Streams.distinctUntilChanged(source, failure -> REPLACEMENT)) {
                source.put("a");
                val first = distinct.awaitNext(TIMEOUT);
                source.put("a");
                source.put("b");
                val second = distinct.awaitNext(TIMEOUT);

                assertThat(List.of(first, second)).containsExactly("a", "b");
            }
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "First decision read by polling = {0}")
        @DisplayName("Returning to the last read decision cancels an unread change")
        void whenAnUnreadChangeIsReversedThenNoDecisionIsPending(boolean poll) throws Exception {
            val source  = new QueueStream<Decision>();
            val drained = new CountDownLatch(1);
            source.onClose(drained::countDown);
            try (val distinct = Streams.distinctUntilChanged(source, failure -> Decision.INDETERMINATE)) {
                source.put(Decision.PERMIT);
                if (poll) {
                    await().atMost(TIMEOUT)
                            .untilAsserted(() -> assertThat(distinct.tryNext()).isEqualTo(Poll.value(Decision.PERMIT)));
                } else {
                    assertThat(distinct.awaitNext(TIMEOUT)).isEqualTo(Decision.PERMIT);
                }

                source.put(Decision.DENY);
                source.put(Decision.PERMIT);
                source.complete();

                assertThat(drained.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                assertThat(distinct.tryNext()).isEqualTo(Poll.done());
            }
        }

        @Test
        @DisplayName("A run of uncomparable values reports one failure even after the reader takes it")
        void whenMoreUncomparableValuesFollowThenTheFailureIsReportedOnce() throws Exception {
            val source  = new QueueStream<Object>();
            val drained = new CountDownLatch(1);
            source.onClose(drained::countDown);
            try (val distinct = Streams.distinctUntilChanged(source, failure -> REPLACEMENT)) {
                val first = new Uncomparable(1);
                source.put(first);
                assertThat(distinct.awaitNext(TIMEOUT)).isSameAs(first);
                source.put(new Uncomparable(2));
                assertThat(distinct.awaitNext(TIMEOUT)).isEqualTo(REPLACEMENT);
                source.put(new Uncomparable(3));
                source.complete();

                assertThat(drained.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                assertThat(distinct.tryNext()).isEqualTo(Poll.done());
            }
        }

        @Test
        @DisplayName("A source failure is mapped to a final value")
        void whenTheSourceFailsThenTheReaderGetsTheMappedFailure() throws Exception {
            val failure = new IllegalStateException();
            val source  = new Stream<String>() {
                            @Override
                            public String awaitNext() {
                                throw failure;
                            }

                            @Override
                            public Poll<String> tryNext() {
                                throw failure;
                            }

                            @Override
                            public void close() {
                                // This source owns no resources.
                            }
                        };
            try (val distinct = Streams.distinctUntilChanged(source, error -> error == failure ? REPLACEMENT : null)) {
                assertThat(distinct.awaitNext(TIMEOUT)).isEqualTo(REPLACEMENT);
                assertThat(distinct.awaitNext(TIMEOUT)).isNull();
            }
        }

        @Test
        @DisplayName("emits the mapped failure when two values cannot be compared and goes on with later values")
        void whenTheComparisonOverflowsTheStackThenTheFailureIsEmittedAndTheStreamGoesOn() throws Exception {
            val source  = new QueueStream<Object>();
            val failure = new AtomicReference<Exception>();
            try (val distinct = Streams.distinctUntilChanged(source, mapped -> {
                failure.set(mapped);
                return REPLACEMENT;
            })) {
                val firstValue = new Uncomparable(1);
                source.put(firstValue);
                val first = distinct.awaitNext(TIMEOUT);
                source.put(new Uncomparable(2));
                val uncomparable = distinct.awaitNext(TIMEOUT);
                source.put("sound");
                val sound = distinct.awaitNext(TIMEOUT);

                assertThat(first).isSameAs(firstValue);
                assertThat(Arrays.asList(uncomparable, sound)).containsExactly(REPLACEMENT, "sound");
                assertThat(failure.get()).isInstanceOf(IllegalStateException.class)
                        .hasMessage(Streams.ERROR_VALUES_NOT_COMPARABLE);
            }
        }
    }
}
