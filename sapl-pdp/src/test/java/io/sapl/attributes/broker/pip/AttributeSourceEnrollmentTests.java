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

import static io.sapl.api.test.pdp.PdpTestHelper.configuration;
import static io.sapl.api.test.pdp.PdpTestHelper.subscription;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.LIMIT;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.Palette;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.compiler.expressions.AttributeCompiler;
import lombok.val;

@Timeout(20)
@DisplayName("Attribute enrollment, source ownership and observations that cannot be timestamped")
class AttributeSourceEnrollmentTests {

    @Test
    @DisplayName("while observations cannot be timestamped, single, grouped and one-shot decisions go on with the values")
    void whenTheClockStopsThenEveryDecisionOwnerGoesOnWithTheValues() throws Exception {
        val           clockFailed = new AtomicBoolean();
        InstantSource clock       = () -> {
                                      if (clockFailed.get()) {
                                          throw new DateTimeException("No observation time available.");
                                      }
                                      return Instant.EPOCH;
                                  };
        val           streams     = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock);
                val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker).build()) {
            broker.load(new Palette(() -> {
                val source = new LatestSlotStream<Value>();
                source.put(Value.TRUE);
                streams.add(source);
                return source;
            }));
            components.pdpVoterSource().loadConfiguration(configuration("""
                    policy "Read the current color" permit <palette.color[{"gracePeriodMs": 0}]> == true;
                    """));
            val subject = subscription("reader", "read", "color");
            val group   = new MultiAuthorizationSubscription().addSubscription("left", subject).addSubscription("right",
                    subject);
            try (val single = components.pdp().decide(subject); val grouped = components.pdp().decideAll(group)) {
                assertThat(single.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                val first = grouped.awaitNext(LIMIT);
                assertThat(List.of(first.getDecision("left").decision(), first.getDecision("right").decision()))
                        .containsExactly(Decision.PERMIT, Decision.PERMIT);
                clockFailed.set(true);
                streams.forEach(source -> source.put(Value.FALSE));
                assertThat(single.awaitNext(LIMIT).decision()).isEqualTo(Decision.DENY);
                val refused = grouped.awaitNext(LIMIT);
                assertThat(List.of(refused.getDecision("left").decision(), refused.getDecision("right").decision()))
                        .containsExactly(Decision.DENY, Decision.DENY);
                streams.forEach(source -> source.put(Value.TRUE));
                assertThat(single.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                val granted = grouped.awaitNext(LIMIT);
                assertThat(List.of(granted.getDecision("left").decision(), granted.getDecision("right").decision()))
                        .containsExactly(Decision.PERMIT, Decision.PERMIT);
            }
            val prior = streams.size();
            val once  = CompletableFuture.supplyAsync(() -> components.pdp().decideOnce(subject),
                    Thread::startVirtualThread);
            await().atMost(LIMIT).until(() -> streams.size() > prior);
            streams.getLast().put(Value.TRUE);
            assertThat(once.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS).decision()).isEqualTo(Decision.PERMIT);
        }
    }

    @CsvSource({ "2000, 1", "0, 2" })
    @ParameterizedTest(name = "with a grace period of {0} ms the attribute finder is connected {1} time(s) across a change of the PDP configuration")
    void whenThePdpConfigurationChangesThenAnAttributeSubscriptionOutlivesItWithinItsGracePeriod(long gracePeriodMs,
            int expectedConnections) throws Exception {
        val streams = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        try (val broker = new PolicyInformationPointAttributeBroker();
                val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker).build()) {
            broker.load(new Palette(() -> {
                val source = new LatestSlotStream<Value>();
                source.put(Value.TRUE);
                streams.add(source);
                return source;
            }));
            val color = "<palette.color[{\"%s\": %d}]>".formatted(AttributeCompiler.OPTION_GRACE_PERIOD, gracePeriodMs);
            components.pdpVoterSource()
                    .loadConfiguration(configuration("policy \"first\" permit %s == true;".formatted(color)));
            try (val decisions = components.pdp().decide(subscription("reader", "read", "color"))) {
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                components.pdpVoterSource()
                        .loadConfiguration(configuration("policy \"second\" deny %s == true;".formatted(color)));
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.DENY);
                assertThat(streams).hasSize(expectedConnections);
            }
        }
    }

    @Test
    @DisplayName("a later catalog replacement wins when an earlier replacement is still opening")
    void whenASecondSwapOvertakesTheFirstThenSubscribersShareOnlyTheLastSource() throws Exception {
        val invocation = invocation();
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val obsolete   = new LatestSlotStream<Value>();
        val latest     = new LatestSlotStream<Value>();
        val values     = new CopyOnWriteArrayList<Value>();
        val closes     = new AtomicInteger();
        obsolete.onClose(closes::incrementAndGet);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val handle = broker.load(new Palette(LatestSlotStream::new));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                val earlier = CompletableFuture.runAsync(() -> broker.swap(handle, new Palette(() -> {
                    entered.complete(null);
                    release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                    return obsolete;
                })), Thread::startVirtualThread);
                try {
                    entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    broker.swap(broker.catalog().iterator().next(), new Palette(() -> latest));
                    obsolete.put(Value.FALSE);
                    latest.put(Value.TRUE);
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.TRUE));
                } finally {
                    release.complete(null);
                }
                earlier.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                val late = new CopyOnWriteArrayList<Value>();
                try (val joiner = broker.open("late", Set.of(invocation), inputs -> {
                    late.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
                    assertThat(late).containsExactly(Value.TRUE);
                    assertThat(closes).hasValue(1);
                    assertThat(values).containsExactly(Value.TRUE);
                }
            }
        }
    }

    @Test
    @DisplayName("unload without an attribute repository preserves interest for a subsequent matching PIP")
    void whenThePipIsReloadedThenTheExistingSubscriberReceivesItsNewAttributeBinding() {
        val invocation = invocation();
        val source     = new LatestSlotStream<Value>();
        val values     = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val original = broker.load(new Palette(() -> source));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                source.put(Value.TRUE);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.TRUE));
                original.unload();
                val successor = new LatestSlotStream<Value>();
                broker.load(new Palette(() -> successor));
                successor.put(Value.FALSE);
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(values).containsExactly(Value.TRUE, Value.UNDEFINED, Value.FALSE));
            }
        }
    }

    @Test
    @DisplayName("closing the broker disconnects peer subscribers from a shared attribute subscription")
    void whenTheBrokerClosesThenAHeldSubscriptionReleasesItsRoutesAndPeerReferences() {
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val held = (PolicyInformationPointAttributeBroker.Subscriber) broker.open("one", Set.of(invocation),
                    inputs -> Set.of(invocation));
            broker.open("two", Set.of(invocation), inputs -> Set.of(invocation));
            val attributeSubscription = held.attributeSubscriptions.get(invocation);
            assertThat(attributeSubscription.refcount()).isEqualTo(2);
            broker.close();
            assertThat(held.attributeSubscriptions).isEmpty();
            assertThat(attributeSubscription.subscribers()).isEmpty();
            assertThat(attributeSubscription.refcount()).isZero();
        }
    }

    @Test
    @DisplayName("a grace period that already elapses cannot consume the renewed one")
    void whenASubscriberRenewsTheGracePeriodThenAnOlderElapsingOneLeavesItsAttributeSubscriptionOpen()
            throws Exception {
        val invocation = invocation("palette.color", Duration.ofMillis(750));
        val opens      = new AtomicInteger();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                opens.incrementAndGet();
                return new LatestSlotStream<>();
            }));
            val type      = PolicyInformationPointAttributeBroker.class;
            val lookup    = privateLookupIn(type, lookup());
            val lock      = (ReentrantLock) lookup.findVarHandle(type, "lock", ReentrantLock.class).get(broker);
            val scheduler = (ScheduledExecutorService) lookup
                    .findVarHandle(type, "gracePeriodScheduler", ScheduledExecutorService.class).get(broker);
            val first     = broker.open("first", Set.of(invocation), ignored -> Set.of(invocation));
            first.close();
            lock.lock();
            try {
                // The timer is running and waiting to enter. Reuse and release the same source while it is queued.
                await().atMost(LIMIT).until(lock::hasQueuedThreads);
                broker.open("second", Set.of(invocation), ignored -> Set.of(invocation)).close();
            } finally {
                lock.unlock();
            }
            // The single scheduler runs this immediate task after the old expiry and ahead of the renewed grace period.
            scheduler.submit(() -> {}).get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            try (val third = broker.open("third", Set.of(invocation), ignored -> Set.of(invocation))) {
                assertThat(opens).hasValue(1);
            }
        }
    }

    @Test
    @DisplayName("overlapping replacement can serve a subscriber while the previous finder is still opening")
    void whenTheCatalogOvertakesAnInitialEnrollmentThenOnlyTheCurrentFinderServesTheSubscriber() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val invocation = invocation();
        val retired    = new LatestSlotStream<Value>();
        val successor  = new LatestSlotStream<Value>();
        val released   = new AtomicInteger();
        val seen       = new CopyOnWriteArrayList<Value>();
        retired.onClose(released::incrementAndGet);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val old     = broker.load(new Palette(() -> {
                            entered.complete(null);
                            release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                            return retired;
                        }));
            val opening = CompletableFuture.supplyAsync(() -> broker.open("subscriber", Set.of(invocation), inputs -> {
                            seen.add(inputs.get(invocation).value());
                            return Set.of(invocation);
                        }), Thread::startVirtualThread);
            try {
                entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                broker.swap(old, new Palette(() -> successor));
                successor.put(Value.TRUE);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(seen).containsExactly(Value.TRUE));
                assertThat(opening.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isNotNull();
                retired.put(Value.FALSE);
            } finally {
                release.complete(null);
            }
            try (val subscriber = opening.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(released).hasValue(1));
                assertThat(seen).containsExactly(Value.TRUE);
            }
        }
    }

    @Test
    @DisplayName("known repository input can withdraw a dependency while its finder is still opening")
    void whenTheEnabledFlagChangesThenASubscriberCanDropAnUnfinishedRegistration() throws Exception {
        val enabled   = invocation("ward.enabled");
        val remote    = invocation();
        val entered   = new CompletableFuture<Void>();
        val release   = new CompletableFuture<Void>();
        val withdrawn = new CompletableFuture<Void>();
        val closed    = new CompletableFuture<Void>();
        val values    = new CopyOnWriteArrayList<Value>();
        val physical  = new LatestSlotStream<Value>();
        physical.onClose(() -> closed.complete(null));
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository)) {
            broker.load(new Palette(() -> {
                entered.complete(null);
                release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                return physical;
            }));
            val flag = RepositoryKey.fromInvocation(enabled);
            repository.publish(flag, Value.TRUE);
            try (val subscriber = broker.open("access", Set.of(enabled), inputs -> {
                val current = inputs.get(enabled).value();
                values.add(current);
                if (Value.FALSE.equals(current)) {
                    withdrawn.complete(null);
                    return Set.of(enabled);
                }
                return Set.of(enabled, remote);
            })) {
                try {
                    entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    repository.publish(flag, Value.FALSE);
                    withdrawn.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                } finally {
                    release.complete(null);
                }
                closed.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                assertThat(values).containsExactly(Value.TRUE, Value.FALSE);
            }
        }
    }

    @Test
    @DisplayName("a value of a live PIP that cannot be timestamped is observed at the epoch")
    void whenAnObservationCannotBeTimestampedThenItsValueIsObservedAtTheEpoch() throws Exception {
        val           observedAt  = Instant.EPOCH.plusSeconds(60);
        val           clockFailed = new AtomicBoolean();
        InstantSource clock       = () -> {
                                      if (clockFailed.get()) {
                                          throw new DateTimeException("No observation time available.");
                                      }
                                      return observedAt;
                                  };
        val           source      = new LatestSlotStream<Value>();
        val           bindings    = new LinkedBlockingQueue<AttributeBinding>();
        val           invocation  = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock)) {
            broker.load(new Palette(() -> source));
            try (val subscriber = broker.open("observer", Set.of(invocation), inputs -> {
                bindings.add(inputs.get(invocation));
                return Set.of(invocation);
            })) {
                source.put(Value.TRUE);
                assertThat(bindings.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(new AttributeBinding(Value.TRUE, observedAt));
                clockFailed.set(true);
                source.put(Value.FALSE);
                assertThat(bindings.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(new AttributeBinding(Value.FALSE, Instant.EPOCH));
                clockFailed.set(false);
                source.put(Value.TRUE);
                assertThat(bindings.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(new AttributeBinding(Value.TRUE, observedAt));
            }
        }
    }

    private enum Activation {
        OPEN,
        DISCOVERY,
        PROMOTION
    }

    @EnumSource(Activation.class)
    @ParameterizedTest(name = "registration through {0}")
    @DisplayName("two brokers can enroll independently while their finders publish repository status")
    void whenTwoFindersReportAvailabilityDuringEnrollmentThenBothBrokersCanReceiveIt(Activation activation)
            throws Exception {
        val status      = invocation("ward.available");
        val physical    = invocation();
        val bothEntered = new CountDownLatch(2);
        val tasks       = new ArrayList<CompletableFuture<?>>();
        try (val repository = new InMemoryAttributeRepository();
                val left = new PolicyInformationPointAttributeBroker(repository);
                val right = new PolicyInformationPointAttributeBroker(repository)) {
            for (val broker : List.of(left, right)) {
                val flag      = invocation(broker == left ? "ward.left" : "ward.right");
                val observed  = new CompletableFuture<Void>();
                val delivered = new CompletableFuture<Void>();
                broker.open("availability", Set.of(status), inputs -> {
                    if (Value.TRUE.equals(inputs.get(status).value())) {
                        observed.complete(null);
                    }
                    return Set.of(status);
                });
                val      pip  = new Palette(() -> {
                                  bothEntered.countDown();
                                  try {
                                      if (!bothEntered.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                                          throw new IllegalStateException("The second finder did not enter.");
                                      }
                                  } catch (InterruptedException interrupted) {
                                      Thread.currentThread().interrupt();
                                      throw new IllegalStateException(interrupted);
                                  }
                                  repository.publish(RepositoryKey.fromInvocation(status), Value.TRUE);
                                  val stream = new LatestSlotStream<Value>();
                                  stream.put(Value.TRUE);
                                  return stream;
                              });
                Runnable open = () -> broker.open("color", Set.of(physical), inputs -> {
                                  if (Value.TRUE.equals(inputs.get(physical).value())) {
                                      delivered.complete(null);
                                  }
                                  return Set.of(physical);
                              });
                Runnable activate;
                switch (activation) {
                case OPEN      -> {
                    broker.load(pip);
                    activate = open;
                }
                case PROMOTION -> {
                    open.run();
                    activate = () -> broker.load(pip);
                }
                case DISCOVERY -> {
                    broker.load(pip);
                    broker.open("discover", Set.of(flag), inputs -> {
                        val observedPhysical = inputs.get(physical);
                        if (observedPhysical != null && Value.TRUE.equals(observedPhysical.value())) {
                            delivered.complete(null);
                        }
                        if (Value.TRUE.equals(inputs.get(flag).value())) {
                            return Set.of(flag, physical);
                        }
                        return Set.of(flag);
                    });
                    activate = () -> repository.publish(RepositoryKey.fromInvocation(flag), Value.TRUE);
                }
                default        -> throw new AssertionError(activation);
                }
                tasks.add(observed);
                tasks.add(delivered);
                tasks.add(CompletableFuture.runAsync(activate, Thread::startVirtualThread));
            }
            CompletableFuture.allOf(tasks.toArray(CompletableFuture<?>[]::new)).get(LIMIT.toMillis(),
                    TimeUnit.MILLISECONDS);
            assertThat(bothEntered.getCount()).isZero();
        }
    }

    @Test
    @DisplayName("a nested synchronous enrollment can use independent invocations and rejects waiting for itself")
    void whenAFinderOpensAnotherObservationThenOnlyAWaitOnTheUnfinishedSourceIsRejected() throws Exception {
        val remote      = invocation();
        val independent = invocation("ward.available");
        val nested      = new CompletableFuture<Value>();
        val circular    = new CompletableFuture<Void>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                broker.open("independent", Set.of(independent), inputs -> {
                    nested.complete(inputs.get(independent).value());
                    return Set.of(independent);
                });
                val circularDependencies = Set.of(remote);
                assertThatThrownBy(() -> broker.open("circular", circularDependencies, inputs -> circularDependencies))
                        .isInstanceOf(IllegalStateException.class);
                circular.complete(null);
                return new LatestSlotStream<>();
            }));
            try (val subscriber = broker.open("outer", Set.of(remote), inputs -> Set.of(remote))) {
                circular.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                assertThat(nested.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.UNDEFINED);
            }
        }
    }

    @Test
    @DisplayName("a PIP that throws an Error, such as a missing class, is an error value for the subscriber instead of an open that never returns")
    void whenAPipThrowsAnErrorThenTheSubscriberOpensWithAnErrorValue() throws Exception {
        val invocation = invocation();
        val values     = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                throw new NoClassDefFoundError("io/example/MissingClient");
            }));
            val opened = CompletableFuture.supplyAsync(() -> broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            }), Thread::startVirtualThread);
            try (val subscriber = opened.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(values).isNotEmpty()
                        .allSatisfy(value -> assertThat(value).isInstanceOf(ErrorValue.class)));
            }
        }
    }
}
