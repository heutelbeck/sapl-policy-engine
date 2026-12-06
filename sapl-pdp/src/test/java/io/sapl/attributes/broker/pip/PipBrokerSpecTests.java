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
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.attributes.broker.AttributeBindingsListener;
import lombok.val;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Validates the {@code PolicyInformationPointAttributeBroker} on:
 *
 * <ul>
 * <li>coalescing of notifications on a slow subscriber,</li>
 * <li>the first value placeholder versus an error at the broker boundary,</li>
 * <li>list-of-candidates freshness across {@code fresh=true} and
 * {@code fresh=false} subscribers,</li>
 * <li>grace period and the skip-when-alternatives optimization,</li>
 * <li>no transient UNDEFINED at a swap.</li>
 * </ul>
 *
 * The pre-existing
 * {@link PolicyInformationPointAttributeBrokerTests} still covers
 * catalog management, the gate, refcount lifecycle, and that a swap
 * keeps the attribute binding. This class extends those with domain-driven
 * scenarios for the new semantics.
 */
@DisplayName("PolicyInformationPointAttributeBroker spec coverage")
class PipBrokerSpecTests {

    private static final Duration AWAIT      = Duration.ofSeconds(2);
    private static final Duration HOLD_LIMIT = Duration.ofSeconds(30);

    private static final AttributeAccessContext EMPTY_CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    @BeforeEach
    void resetFixtures() {
        InstrumentedPip.reset();
        SlowFirstEmitPip.reset();
    }

    private static AttributeFinderInvocation invocation(String fqn, boolean fresh) {
        return invocation(fqn, fresh, Duration.ZERO);
    }

    private static AttributeFinderInvocation invocation(String fqn, boolean fresh, Duration gracePeriod) {
        return new AttributeFinderInvocation("test-pdp", fqn, List.of(), new AttributeOptions(Duration.ofSeconds(1),
                Duration.ofMillis(100), Duration.ofMillis(100), gracePeriod, 0L, fresh), EMPTY_CONTEXT);
    }

    private static AttributeFinderInvocation invocation(String fqn, boolean fresh, Duration initialTimeOut,
            long retries) {
        return new AttributeFinderInvocation("test-pdp", fqn, List.of(), new AttributeOptions(initialTimeOut,
                Duration.ofMillis(50), Duration.ofMillis(30), Duration.ZERO, retries, fresh), EMPTY_CONTEXT);
    }

    private static AttributeFinderInvocation invocation(String fqn) {
        return invocation(fqn, false);
    }

    private static final class Recorder {
        final List<Map<AttributeFinderInvocation, AttributeBinding>> notifications = new CopyOnWriteArrayList<>();
        private final Set<AttributeFinderInvocation>                 attributeDependencies;

        Recorder(Set<AttributeFinderInvocation> attributeDependencies) {
            this.attributeDependencies = attributeDependencies;
        }

        AttributeBindingsListener asListener() {
            return bindings -> {
                notifications.add(bindings);
                return attributeDependencies;
            };
        }
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            // No condition to await: coalescing and checks that nothing arrives during a window only hold
            // if real time elapses.
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Value lastValue(Recorder r, AttributeFinderInvocation k) {
        return r.notifications.get(r.notifications.size() - 1).get(k).value();
    }

    @Nested
    @DisplayName("coalescing of notifications")
    class NotificationCoalescing {

        @Test
        @DisplayName("values that reach the broker while the listener runs lead to one notification afterwards, with the last value")
        void whenValuesReachTheBrokerWhileTheListenerRunsThenTheyCoalesceIntoOneNotification() throws Exception {
            val clock  = new DeliveredValueClock();
            val broker = new PolicyInformationPointAttributeBroker(null, clock);
            val held   = invocation("instrumented.tracked");
            // Other options make another key, so an attribute subscription with a source of its own.
            val delivering = invocation("instrumented.tracked", false, Duration.ofSeconds(1), 0L);
            val both       = Set.of(held, delivering);
            val calls      = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            val holding    = new CompletableFuture<Void>();
            val goOn       = new CompletableFuture<Void>();
            val emissions  = 50;
            try {
                broker.load(new InstrumentedPip());
                try (val ignored = broker.open("s1", both, bindings -> {
                    calls.add(bindings);
                    if (calls.size() == 2) {
                        holding.complete(null);
                        // The hold must outlast every value of the other source, or later values
                        // reach an unheld listener one by one.
                        goOn.orTimeout(HOLD_LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                    }
                    return both;
                })) {
                    InstrumentedPip.awaitOpened(2);
                    InstrumentedPip.emitToAll(Value.of(-1));
                    Awaitility.await().atMost(AWAIT).until(() -> calls.size() == 1);
                    // The source of the first stream runs the second notification and holds it.
                    InstrumentedPip.innerStreams.get(0).put(Value.of(-2));
                    holding.get(5, TimeUnit.SECONDS);
                    // Every value of the other source reaches the broker while the listener is held.
                    for (int i = 0; i < emissions; i++) {
                        val deliveredBefore = clock.delivered();
                        InstrumentedPip.innerStreams.get(1).put(Value.of(i));
                        Awaitility.await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1)).atMost(AWAIT)
                                .until(() -> clock.delivered() > deliveredBefore);
                    }
                    goOn.complete(null);
                    Awaitility.await().atMost(AWAIT).until(() -> calls.getLast().values().stream()
                            .anyMatch(binding -> binding.value().equals(Value.of(emissions - 1))));
                    val settled = calls.size();
                    Awaitility.await().during(Duration.ofMillis(200)).atMost(AWAIT)
                            .until(() -> calls.size() == settled);
                }
            } finally {
                goOn.complete(null);
                broker.close();
            }
            // The clock counts a value when the broker takes its timestamp, just before the broker
            // takes the value over. So the last value may still be on its way when the listener is
            // released, and then follows in a second notification. Without coalescing there would
            // be one notification for each of the values.
            assertThat(calls).hasSizeBetween(3, 4);
        }
    }

    @Nested
    @DisplayName("first value placeholder versus error at the broker boundary")
    class FirstValuePlaceholderVersusError {

        @Test
        @DisplayName("a PIP slower than initialTimeOut with its first value binds the error value of the time out, "
                + "not UNDEFINED, because whether the attribute has a value is not known")
        void whenPipSlowerThanInitialTimeOutThenErrorValueOfTheTimeOut() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new SlowFirstEmitPip());
                // One retry separates the error value of the time out from the error value
                // of the used up retries by a backoff, so that the first attribute binding
                // is the one of the time out.
                val k        = invocation("slow.first", false, Duration.ofMillis(60), 1L);
                val recorder = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), recorder.asListener())) {
                    Awaitility.await().atMost(AWAIT)
                            .untilAsserted(() -> assertThat(recorder.notifications).isNotEmpty());
                    assertThat(recorder.notifications.get(0).get(k).value())
                            .isEqualTo(Value.error(ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(60L)));
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("PIP whose attribute method returns an empty-completion Stream publishes UNDEFINED "
                + "at the broker boundary (the placeholder, not an error)")
        void whenPipReturnsEmptyStreamThenUndefinedAtBrokerBoundary() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new EmptyCompletionPip());
                val k        = invocation("empty.never");
                val recorder = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), recorder.asListener())) {
                    Awaitility.await().atMost(AWAIT)
                            .untilAsserted(() -> assertThat(recorder.notifications).isNotEmpty());
                    val firstSeen = recorder.notifications.get(0).get(k).value();
                    assertThat(firstSeen).isEqualTo(Value.UNDEFINED);
                    assertThat(firstSeen).isNotInstanceOf(ErrorValue.class);
                }
            } finally {
                broker.close();
            }
        }
    }

    @Nested
    @DisplayName("open-time exceptions feed the retry burst")
    class OpenTimeExceptions {

        @Test
        @DisplayName("PIP whose attribute method throws on every invoke until the Nth attempt recovers "
                + "via the retry burst within backoff time, not pollInterval time")
        void whenPipInvokeThrowsThenRecoversThenSubscriberSeesRecoveredValue() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                ThrowingThenSucceedingPip.recoverOnInvocation = 3;
                broker.load(new ThrowingThenSucceedingPip());
                // Three attempts (initial + 2 retries) covers the prep + recovery
                // within one poll so the test does not depend on the polling
                // pollInterval kicking in.
                val k = invocation("throwing.tracked", false, Duration.ofSeconds(1), 5L);
                val r = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), r.asListener())) {
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> {
                        assertThat(r.notifications).isNotEmpty();
                        assertThat(lastValue(r, k)).isEqualTo(Value.of("recovered"));
                    });
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("swap to a PIP whose first call throws: the subscriber keeps observing the prior "
                + "value during the rebind-transition gate, no transient ErrorValue surfaces, "
                + "and a recovery emission lands eventually")
        void whenSwapToThrowingPipThenPriorValuePreservedAndRecoveryEventuallyLands() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                val v1Handle = broker.load(new InstrumentedPip());
                val k        = invocation("instrumented.tracked", false, Duration.ofSeconds(1), 5L);
                val r        = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), r.asListener())) {
                    InstrumentedPip.awaitOpened(1);
                    InstrumentedPip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r.notifications).isNotEmpty());
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(lastValue(r, k))
                            .as("baseline v1 must land before swap").isEqualTo(Value.of("v1")));

                    // Swap-to-throwing: the new PIP's first few invokes throw,
                    // then it recovers. The rebind-transition gate must mask the
                    // failure window from subscribers. The cumulative recovery
                    // must surface once a retry opens a working raw stream.
                    ThrowingThenSucceedingPipForRebind.recoverOnInvocation = 3;
                    broker.swap(v1Handle, new ThrowingThenSucceedingPipForRebind());

                    // Until the replacement delivers, the subscriber sees the prior value, neither an
                    // error nor UNDEFINED. Then it sees the recovered value.
                    Awaitility.await().atMost(AWAIT)
                            .untilAsserted(() -> assertThat(lastValue(r, k)).isEqualTo(Value.of("rebind-recovered")));
                    val seen = new ArrayList<Value>();
                    for (val snap : r.notifications) {
                        val v = snap.get(k).value();
                        if (seen.isEmpty() || !seen.getLast().equals(v)) {
                            seen.add(v);
                        }
                    }
                    assertThat(seen).containsExactly(Value.of("v1"), Value.of("rebind-recovered"));
                }
            } finally {
                ThrowingThenSucceedingPipForRebind.recoverOnInvocation = 0;
                broker.close();
            }
        }
    }

    @Nested
    @DisplayName("list-of-candidates freshness model")
    class ListOfCandidates {

        @Test
        @DisplayName("a fresh=true subscriber followed by a fresh=false subscriber for the same "
                + "invocation: the fresh=true stream is the head, the fresh=false attaches to it, and "
                + "only one attribute subscription exists")
        void whenFreshTrueThenFreshFalseShareTheFreshTrueAttributeSubscription() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val freshInvocation  = invocation("instrumented.tracked", true);
                val sharedInvocation = invocation("instrumented.tracked", false);

                val r1 = new Recorder(Set.of(freshInvocation));
                val r2 = new Recorder(Set.of(sharedInvocation));
                try (val ignored1 = broker.open("s1", Set.of(freshInvocation), r1.asListener());
                        val ignored2 = broker.open("s2", Set.of(sharedInvocation), r2.asListener())) {

                    InstrumentedPip.awaitOpened(1);
                    InstrumentedPip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> {
                        assertThat(r1.notifications).isNotEmpty();
                        assertThat(r2.notifications).isNotEmpty();
                    });

                    assertThat(InstrumentedPip.openCount.get()).isEqualTo(1);
                    assertThat(lastValue(r1, freshInvocation)).isEqualTo(Value.of("v1"));
                    assertThat(lastValue(r2, sharedInvocation)).isEqualTo(Value.of("v1"));
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("a fresh=true HARD requirement: every fresh=true subscriber gets its own attribute subscription "
                + "regardless of existing live streams for the same invocation")
        void whenMultipleFreshTrueThenEachGetsItsOwnAttributeSubscription() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val sharedInvocation = invocation("instrumented.tracked", false);
                val freshInvocation  = invocation("instrumented.tracked", true);

                val r1 = new Recorder(Set.of(sharedInvocation));
                val r2 = new Recorder(Set.of(freshInvocation));
                val r3 = new Recorder(Set.of(freshInvocation));
                try (val ignored1 = broker.open("s1", Set.of(sharedInvocation), r1.asListener());
                        val ignored2 = broker.open("s2", Set.of(freshInvocation), r2.asListener());
                        val ignored3 = broker.open("s3", Set.of(freshInvocation), r3.asListener())) {

                    InstrumentedPip.awaitOpened(3);
                    assertThat(InstrumentedPip.openCount.get()).isEqualTo(3);
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("when the head attribute subscription is closed, the next live one in the list becomes "
                + "the attachable head: a fresh=true-originated stream serves a later fresh=false subscriber")
        void whenHeadIsClosedThenSurvivingFreshTrueAttributeSubscriptionBecomesHead() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val sharedInvocation = invocation("instrumented.tracked", false);
                val freshInvocation  = invocation("instrumented.tracked", true);

                val r1   = new Recorder(Set.of(sharedInvocation));
                val r2   = new Recorder(Set.of(freshInvocation));
                val sub1 = broker.open("s1", Set.of(sharedInvocation), r1.asListener());
                val sub2 = broker.open("s2", Set.of(freshInvocation), r2.asListener());

                InstrumentedPip.awaitOpened(2);
                InstrumentedPip.emitToAll(Value.of("v1"));
                Awaitility.await().atMost(AWAIT).untilAsserted(() -> {
                    assertThat(r1.notifications).isNotEmpty();
                    assertThat(r2.notifications).isNotEmpty();
                });
                assertThat(InstrumentedPip.openCount.get()).isEqualTo(2);

                sub1.close();
                // After the head is closed, opening another fresh=false subscriber should attach
                // to the surviving fresh=true-created attribute subscription instead of opening a third.
                val r3 = new Recorder(Set.of(sharedInvocation));
                try (val sub3 = broker.open("s3", Set.of(sharedInvocation), r3.asListener())) {
                    // No new attribute subscription was opened.
                    assertThat(InstrumentedPip.openCount.get()).isEqualTo(2);
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r3.notifications).isNotEmpty());
                    assertThat(lastValue(r3, sharedInvocation)).isEqualTo(Value.of("v1"));
                }
                sub2.close();
            } finally {
                broker.close();
            }
        }
    }

    @Nested
    @DisplayName("grace period")
    class GracePeriod {

        @Test
        @DisplayName("zero grace period (default): refcount-zero closes the attribute subscription immediately")
        void whenZeroGracePeriodThenRefcountZeroClosesImmediately() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val k   = invocation("instrumented.tracked");
                val r   = new Recorder(Set.of(k));
                val sub = broker.open("s1", Set.of(k), r.asListener());
                InstrumentedPip.awaitOpened(1);
                InstrumentedPip.emitToAll(Value.of("v1"));
                Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r.notifications).isNotEmpty());
                assertThat(InstrumentedPip.openCount.get()).isEqualTo(1);

                sub.close();
                Awaitility.await().atMost(AWAIT)
                        .untilAsserted(() -> assertThat(InstrumentedPip.closeCount.get()).isEqualTo(1));
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("with a grace period, refcount-zero keeps the attribute subscription alive. A new fresh=false subscriber "
                + "within the grace period re-attaches without opening a new raw stream.")
        void whenReattachWithinGracePeriodThenAttributeSubscriptionReused() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val k    = invocation("instrumented.tracked", false, Duration.ofMillis(400));
                val r1   = new Recorder(Set.of(k));
                val sub1 = broker.open("s1", Set.of(k), r1.asListener());
                InstrumentedPip.awaitOpened(1);
                InstrumentedPip.emitToAll(Value.of("v1"));
                Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r1.notifications).isNotEmpty());
                assertThat(InstrumentedPip.openCount.get()).isEqualTo(1);

                sub1.close();
                // Re-attach within the grace period: same attribute subscription.
                val r2 = new Recorder(Set.of(k));
                try (val sub2 = broker.open("s2", Set.of(k), r2.asListener())) {
                    assertThat(InstrumentedPip.openCount.get()).isEqualTo(1);
                    assertThat(InstrumentedPip.closeCount.get()).isZero();
                    // The cached value is delivered to the re-attaching subscriber without a new value.
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r2.notifications).isNotEmpty());
                    assertThat(lastValue(r2, k)).isEqualTo(Value.of("v1"));
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("with a grace period and no re-attach within it: the attribute subscription is closed when the grace period elapses")
        void whenGracePeriodElapsesWithoutReattachThenAttributeSubscriptionIsClosed() {
            val gracePeriod = Duration.ofMillis(150);
            val broker      = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val k    = invocation("instrumented.tracked", false, gracePeriod);
                val r1   = new Recorder(Set.of(k));
                val sub1 = broker.open("s1", Set.of(k), r1.asListener());
                InstrumentedPip.awaitOpened(1);
                InstrumentedPip.emitToAll(Value.of("v1"));
                Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r1.notifications).isNotEmpty());

                sub1.close();
                // When the grace period elapses, the raw stream is closed.
                Awaitility.await().atMost(AWAIT)
                        .untilAsserted(() -> assertThat(InstrumentedPip.closeCount.get()).isEqualTo(1));
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("the grace period is skipped when the per-invocation list has another live attribute subscription: "
                + "the surplus stream is closed immediately on refcount-zero")
        void whenAlternativesExistThenGracePeriodSkipped() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                broker.load(new InstrumentedPip());
                val sharedInvocation = invocation("instrumented.tracked", false, Duration.ofSeconds(30));
                val freshInvocation  = invocation("instrumented.tracked", true, Duration.ofSeconds(30));

                val r1   = new Recorder(Set.of(sharedInvocation));
                val r2   = new Recorder(Set.of(freshInvocation));
                val sub1 = broker.open("s1", Set.of(sharedInvocation), r1.asListener());
                val sub2 = broker.open("s2", Set.of(freshInvocation), r2.asListener());
                InstrumentedPip.awaitOpened(2);
                assertThat(InstrumentedPip.openCount.get()).isEqualTo(2);

                sub1.close();
                // The list had size 2 at refcount-zero of the attribute subscription of sub1.
                // The grace period is skipped and it is closed immediately.
                Awaitility.await().atMost(AWAIT)
                        .untilAsserted(() -> assertThat(InstrumentedPip.closeCount.get()).isEqualTo(1));
                sub2.close();
            } finally {
                broker.close();
            }
        }
    }

    @Nested
    @DisplayName("swap stability")
    class HotSwapJitter {

        @Test
        @DisplayName("swap to a PIP whose first emission is slower than initialTimeOut: "
                + "the subscriber never observes the error of the time out. The prior real value persists "
                + "until the new stream emits a real value")
        void whenSwappingToSlowPipThenTheErrorOfTheTimeOutIsWithheld() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                val v1Handle = broker.load(new InstrumentedPip());
                // High retry count keeps the rebind-transition gate engaged
                // long enough for the test to deliver v2. With retries=0 a
                // retries-exhausted ErrorValue would propagate (real signal,
                // not jitter, but not the path under test here).
                val k = invocation("instrumented.tracked", false, Duration.ofMillis(60), 50L);
                val r = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), r.asListener())) {
                    InstrumentedPip.awaitOpened(1);
                    InstrumentedPip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(AWAIT).untilAsserted(() -> assertThat(r.notifications).isNotEmpty());

                    // Replace with a fresh InstrumentedPip instance. Its first
                    // raw stream will NOT emit before initialTimeOut. That
                    // forces the resilient wrapped attribute finder to publish the error of the time out, which the
                    // rebind-transition gate of the attribute subscription must suppress.
                    broker.swap(v1Handle, new InstrumentedPip());
                    InstrumentedPip.awaitOpened(2);

                    // Give the new resilient wrapped attribute finder time to run at least one
                    // attempt that times out (and have its error withheld).
                    sleepUninterruptibly(Duration.ofMillis(150));

                    // During this window the attribute binding must still be v1. The
                    // suppressed errors must not have surfaced.
                    for (val snap : r.notifications) {
                        assertThat(snap.get(k).value()).isEqualTo(Value.of("v1"));
                    }

                    // The retries keep opening new raw streams. Poll
                    // and re-emit until v2 lands in an open raw stream.
                    Awaitility.await().atMost(AWAIT).pollInterval(Duration.ofMillis(20)).untilAsserted(() -> {
                        InstrumentedPip.emitToAll(Value.of("v2"));
                        assertThat(lastValue(r, k)).isEqualTo(Value.of("v2"));
                    });

                    // Across the whole subscription the subscriber never observed the error of a
                    // time out: every attribute binding was either v1 or v2.
                    for (val snap : r.notifications) {
                        assertThat(snap.get(k).value()).isIn(Value.of("v1"), Value.of("v2"));
                    }
                }
            } finally {
                broker.close();
            }
        }

        @Test
        @DisplayName("swap to a PIP that stays silent until its retries are used up: the error of the used up retries replaces the prior value, so that a broken PIP is not hidden behind it")
        void whenSwappingToASilentPipWithoutRetriesThenTheErrorReplacesThePriorValue() {
            val broker = new PolicyInformationPointAttributeBroker();
            try {
                val v1Handle = broker.load(new InstrumentedPip());
                val k        = invocation("instrumented.tracked", false, Duration.ofMillis(60), 0L);
                val r        = new Recorder(Set.of(k));
                try (val ignored = broker.open("s1", Set.of(k), r.asListener())) {
                    InstrumentedPip.awaitOpened(1);
                    InstrumentedPip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(AWAIT)
                            .untilAsserted(() -> assertThat(lastValue(r, k)).isEqualTo(Value.of("v1")));

                    broker.swap(v1Handle, new InstrumentedPip());

                    val exhausted = Value.error(ResilientWrappedAttributeFinder.ERROR_RETRIES_EXHAUSTED.formatted(
                            "instrumented.tracked", ResilientWrappedAttributeFinder.ERROR_TIME_OUT.formatted(60L)));
                    Awaitility.await().atMost(AWAIT)
                            .untilAsserted(() -> assertThat(lastValue(r, k)).isEqualTo(exhausted));
                }
            } finally {
                broker.close();
            }
        }
    }

    /**
     * Test PIP that records every open and every close of a raw
     * stream. Each invocation returns a fresh tracked stream so the
     * open and close lifecycle of the raw stream of each attribute subscription is
     * directly observable.
     */
    @PolicyInformationPoint(name = "instrumented")
    static final class InstrumentedPip {

        static final AtomicInteger                 openCount    = new AtomicInteger();
        static final AtomicInteger                 closeCount   = new AtomicInteger();
        static final List<LatestSlotStream<Value>> innerStreams = new CopyOnWriteArrayList<>();
        /**
         * The test that runs. The broker closes raw streams on threads of their own, so the close
         * of a stream may come after its test has ended. Only closes of streams opened in the
         * running test are counted.
         */
        private static final AtomicInteger         epoch        = new AtomicInteger();

        static void reset() {
            for (val s : new ArrayList<>(innerStreams)) {
                try {
                    s.close();
                } catch (RuntimeException ignored) {
                    // best-effort cleanup
                }
            }
            epoch.incrementAndGet();
            openCount.set(0);
            closeCount.set(0);
            innerStreams.clear();
        }

        /** Waits until the wrappers have called the attribute finder at least {@code count} times. */
        static void awaitOpened(int count) {
            Awaitility.await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> innerStreams.size() >= count);
        }

        static void emitToAll(Value v) {
            for (val b : innerStreams) {
                b.put(v);
            }
        }

        @EnvironmentAttribute
        public Stream<Value> tracked() {
            openCount.incrementAndGet();
            val innerStream = new LatestSlotStream<Value>();
            innerStreams.add(innerStream);
            return new TrackedStream(innerStream);
        }

        static final class TrackedStream implements Stream<Value> {
            private final LatestSlotStream<Value> delegate;
            private final int                     openedIn = epoch.get();

            TrackedStream(LatestSlotStream<Value> delegate) {
                this.delegate = delegate;
            }

            @Override
            public Value awaitNext() throws InterruptedException {
                return delegate.awaitNext();
            }

            @Override
            public Poll<Value> tryNext() {
                return delegate.tryNext();
            }

            @Override
            public void close() {
                if (openedIn == epoch.get()) {
                    closeCount.incrementAndGet();
                }
                delegate.close();
            }
        }
    }

    /**
     * Test PIP whose first raw stream never emits, so every
     * subscription experiences an initial-timeout. Used to drive the
     * first value placeholder path without depending on real network or
     * clock primitives.
     */
    @PolicyInformationPoint(name = "slow")
    static final class SlowFirstEmitPip {

        static void reset() {
            // No shared state to reset. PIP is stateless.
        }

        @EnvironmentAttribute(name = "first")
        public Stream<Value> first() {
            // Never emits. The initialTimeOut watchdog of the resilient wrapped attribute finder ends the attempt.
            return new LatestSlotStream<>();
        }
    }

    /**
     * PIP whose attribute method returns a completed empty stream.
     * Drives the broker-level path of section 4.2: no value emitted, the attempt
     * ends cleanly, the attribute subscription binds UNDEFINED.
     */
    @PolicyInformationPoint(name = "empty")
    static final class EmptyCompletionPip {

        @EnvironmentAttribute(name = "never")
        public Stream<Value> never() {
            return Streams.empty();
        }
    }

    /**
     * PIP whose invoke throws on the first {@code recoverOnInvocation-1}
     * calls and returns a one-shot value stream on call number
     * {@code recoverOnInvocation}. Used to exercise the retry burst
     * recovering from transient open-time failures.
     */
    @PolicyInformationPoint(name = "throwing")
    static final class ThrowingThenSucceedingPip {

        static volatile int recoverOnInvocation = 0;

        private static final AtomicInteger callCount = new AtomicInteger();

        @EnvironmentAttribute
        public Stream<Value> tracked() {
            val n = callCount.incrementAndGet();
            if (n < recoverOnInvocation) {
                throw new RuntimeException("transient open-time failure #" + n);
            }
            callCount.set(0);
            val slot = new LatestSlotStream<Value>();
            slot.put(Value.of("recovered"));
            return slot;
        }
    }

    /**
     * Same as {@link ThrowingThenSucceedingPip} but with a distinct
     * namespace and recovered-value tag so a swap test can tell
     * the post-swap fleet apart from the pre-swap one. The swap path
     * requires the replacement PIP to expose an attribute method
     * with the same fully-qualified shape as the original. Named
     * "instrumented" / "tracked" to match the original InstrumentedPip.
     */
    @PolicyInformationPoint(name = "instrumented")
    static final class ThrowingThenSucceedingPipForRebind {

        static volatile int recoverOnInvocation = 0;

        private static final AtomicInteger callCount = new AtomicInteger();

        @EnvironmentAttribute
        public Stream<Value> tracked() {
            val n = callCount.incrementAndGet();
            if (n < recoverOnInvocation) {
                throw new RuntimeException("transient rebind open-time failure #" + n);
            }
            callCount.set(0);
            val slot = new LatestSlotStream<Value>();
            slot.put(Value.of("rebind-recovered"));
            return slot;
        }
    }

    @AfterEach
    void cleanup() {
        InstrumentedPip.reset();
    }
}
