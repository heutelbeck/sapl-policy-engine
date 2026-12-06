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
package io.sapl.api.test.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.sapl.api.model.Value;
import io.sapl.api.stream.Streams;
import lombok.val;

@DisplayName("Streams (extended helpers)")
class StreamsExtendedTests {

    private static final Instant T0 = Instant.parse("2026-05-08T12:00:00Z");

    @Nested
    @DisplayName("repeat")
    class Repeat {

        @Test
        @DisplayName("re-creates the source after each completion until closed")
        void whenSourceCompletesThenRepeatRecreates() {
            val factoryCalls = new AtomicInteger();
            val stream       = Streams.repeat(() -> {
                                 factoryCalls.incrementAndGet();
                                 return Streams.just(Value.of("v" + factoryCalls.get()));
                             });

            try (stream) {
                stream.tryNext(); // repeat is lazy. The first read starts the loop.
                await().atMost(Duration.ofSeconds(1)).until(() -> factoryCalls.get() >= 3);
            }

            assertThat(factoryCalls.get()).isGreaterThanOrEqualTo(3);
        }

        @Test
        @DisplayName("close stops the loop and the factory is no longer called")
        void whenCloseThenFactoryStopsBeingCalled() {
            val factoryCalls = new AtomicInteger();
            val stream       = Streams.repeat(() -> {
                                 factoryCalls.incrementAndGet();
                                 return Streams.just(Value.of("v"));
                             });

            stream.tryNext(); // repeat is lazy. The first read starts the loop.
            await().atMost(Duration.ofSeconds(1)).until(() -> factoryCalls.get() >= 2);
            stream.close();
            val countAtClose = factoryCalls.get();

            // close() settles within one in-flight call. Poll for quiescence (two equal
            // reads) rather than racing a fixed wall-clock window.
            val lastObserved = new AtomicInteger(-1);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(20)).until(() -> {
                val current = factoryCalls.get();
                return current == lastObserved.getAndSet(current);
            });
            assertThat(factoryCalls.get()).isLessThanOrEqualTo(countAtClose + 1);
        }
    }

    @Nested
    @DisplayName("distinctUntilChanged")
    class DistinctUntilChanged {

        @Test
        @DisplayName("first value is always emitted")
        void whenFirstValueThenEmitted() {
            val source = Streams.just(Value.of("first"));

            val stream = Streams.distinctUntilChanged(source);

            StreamAssertions.assertThat(stream).awaitsNext(Value.of("first")).awaitsCompletion();
        }

        @Test
        @DisplayName("re-emitted distinct value passes through after a duplicate is suppressed")
        void whenSequenceAThenAThenBThenOnlyAandBAreObserved() {
            val scheduler = new TestTimeScheduler(T0);
            val a1        = Streams.just(Value.of("A"));
            val a2        = Streams.scheduledAt(Value.of("A"), T0.plusMillis(50), scheduler);
            val b         = Streams.scheduledAt(Value.of("B"), T0.plusMillis(100), scheduler);
            val source    = Streams.concat(a1, a2, b);

            val stream = Streams.distinctUntilChanged(source);

            StreamAssertions.assertThat(stream).awaitsNext(Value.of("A"));
            scheduler.advanceTo(T0.plusMillis(100));
            StreamAssertions.assertThat(stream).awaitsNext(Value.of("B")).awaitsCompletion();
        }
    }

    @Nested
    @DisplayName("scheduledPoll")
    class ScheduledPoll {

        @Test
        @DisplayName("emits source value immediately and then once per interval as scheduler advances")
        void whenSchedulerAdvancesThenEachIntervalEmits() {
            val scheduler = new TestTimeScheduler(T0);
            val clock     = new MutableClock(T0);
            val callCount = new AtomicInteger();
            val stream    = Streams.scheduledPoll(Duration.ofSeconds(5), () -> {
                              callCount.incrementAndGet();
                              return Value.of("tick" + callCount.get());
                          }, clock, scheduler);

            try (stream) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.of("tick1"));
                clock.setInstant(T0.plusSeconds(5));
                scheduler.advanceTo(T0.plusSeconds(5));
                StreamAssertions.assertThat(stream).awaitsNext(Value.of("tick2"));
                clock.setInstant(T0.plusSeconds(10));
                scheduler.advanceTo(T0.plusSeconds(10));
                StreamAssertions.assertThat(stream).awaitsNext(Value.of("tick3"));
            }
        }

        @Test
        @DisplayName("a tick that runs late does not push the later ticks back")
        void whenTickRunsLateThenNextTickKeepsTheGrid() {
            val scheduler = new TestTimeScheduler(T0);
            val clock     = new MutableClock(T0);
            val calledAt  = new ArrayList<Instant>();
            val stream    = Streams.scheduledPoll(Duration.ofSeconds(1), () -> {
                              calledAt.add(clock.instant());
                              return Value.of(calledAt.size());
                          }, clock, scheduler);

            try (stream) {
                clock.setInstant(T0.plusMillis(1300));
                scheduler.advanceTo(T0.plusMillis(1300));
                clock.setInstant(T0.plusMillis(1999));
                scheduler.advanceTo(T0.plusMillis(1999));
                clock.setInstant(T0.plusSeconds(2));
                scheduler.advanceTo(T0.plusSeconds(2));
                assertThat(calledAt).containsExactly(T0, T0.plusMillis(1300), T0.plusSeconds(2));
            }
        }

        @Test
        @DisplayName("ticks missed during a pause are skipped and the grid is kept")
        void whenSeveralIntervalsPassAtOnceThenOneTickRunsAndTheGridIsKept() {
            val scheduler = new TestTimeScheduler(T0);
            val clock     = new MutableClock(T0);
            val calledAt  = new ArrayList<Instant>();
            val stream    = Streams.scheduledPoll(Duration.ofSeconds(1), () -> {
                              calledAt.add(clock.instant());
                              return Value.of(calledAt.size());
                          }, clock, scheduler);

            try (stream) {
                clock.setInstant(T0.plusMillis(10_300));
                scheduler.advanceTo(T0.plusMillis(10_300));
                clock.setInstant(T0.plusSeconds(11));
                scheduler.advanceTo(T0.plusSeconds(11));
                assertThat(calledAt).containsExactly(T0, T0.plusMillis(10_300), T0.plusSeconds(11));
            }
        }

        @Test
        @DisplayName("close cancels the pending tick")
        void whenCloseThenPendingTickIsCancelled() {
            val scheduler = new TestTimeScheduler(T0);
            val clock     = new MutableClock(T0);
            val callCount = new AtomicInteger();
            val stream    = Streams.scheduledPoll(Duration.ofSeconds(5), () -> {
                              callCount.incrementAndGet();
                              return Value.of("tick");
                          }, clock, scheduler);

            stream.close();
            scheduler.advanceTo(T0.plusSeconds(5));

            assertThat(callCount).hasValue(1);
        }
    }
}
