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
import static io.sapl.attributes.broker.pip.BrokerStateTests.fresh;
import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.AbstractSet;
import java.util.Iterator;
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
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.Palette;
import io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.Ticker;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.compiler.expressions.AttributeCompiler;
import lombok.val;

@Timeout(20)
@DisplayName("Connecting a source, source ownership and values that cannot be timestamped")
class AttributeSourceConnectionTests {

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
                val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker)
                        .withNoRepositories().build()) {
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
            // A closed decision stream lets go of its attribute subscription after close returns.
            // Until then the one-shot decision would share it instead of connecting a source.
            await().atMost(LIMIT).until(() -> broker.attributeSubscriptionCount() == 0);
            val prior = streams.size();
            val once  = CompletableFuture.supplyAsync(() -> components.pdp().decideOnce(subject),
                    Thread::startVirtualThread);
            await().atMost(LIMIT).until(() -> streams.size() > prior);
            streams.getLast().put(Value.TRUE);
            assertThat(once.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS).decision()).isEqualTo(Decision.PERMIT);
        }
    }

    @CsvSource({ "2000, 1", "0, 2" })
    @DisplayName("when the pdp configuration changes then an attribute subscription outlives it within its grace period")
    @ParameterizedTest(name = "with a grace period of {0} ms the attribute finder is connected {1} time(s) across a change of the PDP configuration")
    void whenThePdpConfigurationChangesThenAnAttributeSubscriptionOutlivesItWithinItsGracePeriod(long gracePeriodMs,
            int expectedConnections) throws Exception {
        val streams = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        try (val broker = new PolicyInformationPointAttributeBroker();
                val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker)
                        .withNoRepositories().build()) {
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
                // Once the obsolete stream is closed, nothing it read can still reach a subscriber.
                await().atMost(LIMIT).until(() -> closes.get() == 1);
                val late = new CopyOnWriteArrayList<Value>();
                try (val joiner = broker.open("late", Set.of(invocation), inputs -> {
                    late.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(late).containsExactly(Value.TRUE));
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
    @DisplayName("closing the broker disconnects peer subscribers from a shared attribute subscription and closes its source")
    void whenTheBrokerClosesThenAHeldSubscriptionReleasesItsRoutesAndPeerReferences() {
        val invocation = invocation();
        val source     = new LatestSlotStream<Value>();
        val closed     = new CountDownLatch(1);
        source.onClose(closed::countDown);
        val received = new CopyOnWriteArrayList<String>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> source));
            broker.open("one", Set.of(invocation), inputs -> {
                received.add("one");
                return Set.of(invocation);
            });
            broker.open("two", Set.of(invocation), inputs -> {
                received.add("two");
                return Set.of(invocation);
            });
            source.put(Value.of("blue"));
            await().atMost(LIMIT).untilAsserted(() -> assertThat(received).containsExactlyInAnyOrder("one", "two"));
            assertThat(broker.attributeSubscriptionCount()).isEqualTo(1);
            broker.close();
            assertThat(broker.attributeSubscriptionCount()).isZero();
            await().atMost(LIMIT).until(() -> closed.getCount() == 0);
            assertThat(received).hasSize(2);
        }
    }

    @Test
    @DisplayName("a grace period that already elapses cannot consume the renewed one")
    void whenASubscriberRenewsTheGracePeriodThenAnOlderElapsingOneLeavesItsAttributeSubscriptionOpen()
            throws Exception {
        val invocation = invocation("palette.color", Duration.ofMillis(750));
        val streams    = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                val stream = new LatestSlotStream<Value>();
                streams.add(stream);
                return stream;
            }));
            val type      = PolicyInformationPointAttributeBroker.class;
            val lookup    = privateLookupIn(type, lookup());
            val lock      = (ReentrantLock) lookup.findVarHandle(type, "lock", ReentrantLock.class).get(broker);
            val scheduler = (ScheduledExecutorService) lookup
                    .findVarHandle(type, "gracePeriodScheduler", ScheduledExecutorService.class).get(broker);
            val first     = broker.open("first", Set.of(invocation), ignored -> Set.of(invocation));
            // Held from before the grace period starts, so its timer cannot end it before it is renewed.
            lock.lock();
            try {
                first.close();
                await().atMost(LIMIT).until(lock::hasQueuedThreads);
                // The timer waits to enter. Reuse and release the same source while it is queued.
                broker.open("second", Set.of(invocation), ignored -> Set.of(invocation)).close();
            } finally {
                lock.unlock();
            }
            // The single scheduler runs this immediate task after the old expiry and ahead of the renewed grace period.
            scheduler.submit(() -> {}).get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            val received = new CopyOnWriteArrayList<Value>();
            try (val third = broker.open("third", Set.of(invocation), inputs -> {
                received.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                streams.getFirst().put(Value.TRUE);
                await().atMost(LIMIT).until(() -> received.contains(Value.TRUE));
                assertThat(streams).hasSize(1);
            }
        }
    }

    @Test
    @DisplayName("overlapping replacement can serve a subscriber while the previous finder is still opening")
    void whenTheCatalogOvertakesAnInitialConnectionThenOnlyTheCurrentFinderServesTheSubscriber() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val invocation = invocation();
        val overtaken  = new LatestSlotStream<Value>();
        val successor  = new LatestSlotStream<Value>();
        val released   = new AtomicInteger();
        val seen       = new CopyOnWriteArrayList<Value>();
        overtaken.onClose(released::incrementAndGet);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val old     = broker.load(new Palette(() -> {
                            entered.complete(null);
                            release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                            return overtaken;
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
                overtaken.put(Value.FALSE);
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
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            broker.load(new Palette(() -> {
                entered.complete(null);
                release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                return physical;
            }));
            val flag = AttributeAddress.fromInvocation(enabled);
            repository.put(enabled.pdpId(), flag, Value.TRUE);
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
                    repository.put(enabled.pdpId(), flag, Value.FALSE);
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

    @Test
    @DisplayName("an attribute finder can open independent invocations, and one that needs its own attribute gets an error value")
    void whenAFinderOpensAnotherObservationThenOnlyItsOwnAttributeIsACycle() throws Exception {
        val remote      = invocation();
        val independent = invocation("ward.available");
        val nested      = new CompletableFuture<Value>();
        val circular    = new CompletableFuture<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                broker.open("independent", Set.of(independent), inputs -> {
                    nested.complete(inputs.get(independent).value());
                    return Set.of(independent);
                });
                val circularDependencies = Set.of(remote);
                broker.open("circular", circularDependencies, inputs -> {
                    circular.complete(inputs.get(remote).value());
                    return circularDependencies;
                });
                return new LatestSlotStream<>();
            }));
            try (val subscriber = broker.open("outer", Set.of(remote), inputs -> Set.of(remote))) {
                assertThat(circular.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE));
                assertThat(nested.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.UNDEFINED);
            }
        }
    }

    @Test
    @DisplayName("the listener of a subscriber that a source opened is code of that source: a fresh invocation of the attribute of the source that it opens is a dependency cycle")
    void whenTheListenerOfANestedSubscriberOpensTheAttributeOfItsSourceFreshThenThatIsADependencyCycle()
            throws Exception {
        val remote      = invocation();
        val independent = invocation("ward.available");
        val again       = fresh(remote);
        val calls       = new AtomicInteger();
        val circular    = new CompletableFuture<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                // Bounded, so that a chain of sources that a missed dependency cycle starts comes to an end.
                if (calls.incrementAndGet() <= 3) {
                    broker.open("nested", Set.of(independent), inputs -> {
                        broker.open("circular", Set.of(again), nestedInputs -> {
                            circular.complete(nestedInputs.get(again).value());
                            return Set.of(again);
                        });
                        return Set.of(independent);
                    });
                }
                return new LatestSlotStream<>();
            }));
            try (val subscriber = broker.open("outer", Set.of(remote), inputs -> Set.of(remote))) {
                assertThat(circular.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE));
                assertThat(calls).hasValue(1);
            }
        }
    }

    @Test
    @DisplayName("reading the attribute dependencies the listener of a subscriber that a source opened returns is code of that source: a fresh invocation of the attribute of the source opened then is a dependency cycle")
    void whenReadingWhatTheListenerOfANestedSubscriberReturnedOpensTheAttributeOfItsSourceThenThatIsADependencyCycle()
            throws Exception {
        val remote      = invocation();
        val independent = invocation("ward.available");
        val again       = fresh(remote);
        val calls       = new AtomicInteger();
        val circular    = new CompletableFuture<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> {
                // Bounded, so that a chain of sources that a missed dependency cycle starts comes to an end.
                if (calls.incrementAndGet() <= 3) {
                    broker.open("nested", Set.of(independent), inputs -> new AbstractSet<>() {
                        @Override
                        public Iterator<AttributeFinderInvocation> iterator() {
                            broker.open("circular", Set.of(again), nestedInputs -> {
                                circular.complete(nestedInputs.get(again).value());
                                return Set.of(again);
                            });
                            return Set.of(independent).iterator();
                        }

                        @Override
                        public int size() {
                            return 1;
                        }
                    });
                }
                return new LatestSlotStream<>();
            }));
            try (val subscriber = broker.open("outer", Set.of(remote), inputs -> Set.of(remote))) {
                assertThat(circular.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE));
                assertThat(calls).hasValue(1);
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

    @Test
    @DisplayName("the first value of a stream that has a timed read of its own is read with it, also when its untimed read ignores interrupts")
    void whenAStreamHasATimedReadOfItsOwnThenTheFirstValueIsReadWithIt() throws Exception {
        val first      = Value.of("read with a time out");
        val invocation = invocation();
        val values     = new LinkedBlockingQueue<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> new UninterruptibleStream(null, () -> {}) {
                @Override
                public Value awaitNext(Duration timeout) {
                    return first;
                }
            }));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(first);
            }
        }
    }

    @Test
    @DisplayName("a stream that throws an Error when a swap closes it does not keep the swap from starting the replacement")
    void whenTheReplacedStreamThrowsAnErrorOnCloseThenTheReplacementStarts() throws Exception {
        val invocation  = invocation();
        val values      = new LinkedBlockingQueue<Value>();
        val replacement = new LatestSlotStream<Value>();
        replacement.put(Value.of("new"));
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val handle = broker.load(new Palette(() -> new UninterruptibleStream(Value.of("old"), () -> {
                throw new AssertionError("The stream under test fails to close.");
            })));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("old"));
                broker.swap(handle, new Palette(() -> replacement));
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("new"));
            }
        }
    }

    @Test
    @DisplayName("a listener that leaves an interrupt on the thread that delivers the values of a source does not end that delivery")
    void whenAListenerLeavesAnInterruptThenTheSourceGoesOnDelivering() throws Exception {
        val source     = new LatestSlotStream<Value>();
        val values     = new LinkedBlockingQueue<Value>();
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> source));
            try (val subscriber = broker.open("interrupting", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                Thread.currentThread().interrupt();
                return Set.of(invocation);
            })) {
                source.put(Value.of("v1"));
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("v1"));
                // No state to await: the delivery has to wait for the next value before it gets one.
                Thread.sleep(Duration.ofMillis(100));
                source.put(Value.of("v2"));
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("v2"));
            }
        }
    }

    @Test
    @DisplayName("an interrupt that reaches the thread that delivers the values of a source while it waits does not end that delivery")
    void whenTheDeliveringThreadIsInterruptedWhileItWaitsThenTheSourceGoesOnDelivering() throws Exception {
        val source     = new LatestSlotStream<Value>();
        val values     = new LinkedBlockingQueue<Value>();
        val clock      = new DeliveredValueClock();
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock)) {
            broker.load(new Palette(() -> source));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                clock.arm();
                source.put(Value.of("v1"));
                clock.holding.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                val thread = clock.holder.get();
                clock.released.complete(null);
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("v1"));
                await().atMost(LIMIT).until(() -> thread.getState() == Thread.State.WAITING);
                thread.interrupt();
                source.put(Value.of("v2"));
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("v2"));
            }
        }
    }

    @Test
    @DisplayName("an interrupt a listener leaves does not reach the next notification of its subscriber")
    void whenAListenerLeavesAnInterruptThenItsNextNotificationDoesNotSeeIt() throws Exception {
        val source      = new LatestSlotStream<Value>();
        val clock       = new DeliveredValueClock();
        val secondValue = new CountDownLatch(1);
        val interrupted = new LinkedBlockingQueue<Boolean>();
        val invocation  = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock)) {
            broker.load(new Palette(() -> source));
            try (val subscriber = broker.open("interrupting", Set.of(invocation), inputs -> {
                if (inputs.get(invocation).value().equals(Value.of("v1"))) {
                    // Return only after v2 is bound, so that its notification runs on this thread.
                    UninterruptibleStream.awaitUninterruptibly(secondValue);
                    Thread.currentThread().interrupt();
                } else {
                    interrupted.add(Thread.currentThread().isInterrupted());
                }
                return Set.of(invocation);
            })) {
                source.put(Value.of("v1"));
                await().atMost(LIMIT).until(() -> clock.delivered() == 1);
                source.put(Value.of("v2"));
                await().atMost(LIMIT).until(() -> clock.delivered() == 2);
                secondValue.countDown();
                assertThat(interrupted.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isFalse();
            }
        }
    }

    @Test
    @DisplayName("an interrupt one listener leaves on the thread that delivers the values of a source does not reach the next listener")
    void whenAListenerLeavesAnInterruptThenTheNextListenerDoesNotSeeIt() throws Exception {
        val source      = new LatestSlotStream<Value>();
        val interrupted = new LinkedBlockingQueue<Boolean>();
        val invocation  = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> source));
            try (val interrupting = broker.open("interrupting", Set.of(invocation), inputs -> {
                Thread.currentThread().interrupt();
                return Set.of(invocation);
            }); val following = broker.open("following", Set.of(invocation), inputs -> {
                if (inputs.get(invocation).value().equals(Value.of("v1"))) {
                    interrupted.add(Thread.currentThread().isInterrupted());
                }
                return Set.of(invocation);
            })) {
                source.put(Value.of("v1"));
                assertThat(interrupted.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isFalse();
            }
        }
    }

    @Test
    @DisplayName("a source whose close blocks at the end of its grace period does not hold up the end of the grace period of another source")
    void whenTheCloseOfASourceBlocksThenTheGracePeriodOfAnotherSourceStillEnds() throws Exception {
        val released = new CountDownLatch(1);
        val color    = new LatestSlotStream<Value>();
        color.put(Value.of("red"));
        val tick  = invocation("clock.tick", Duration.ofMillis(50));
        val paint = invocation("palette.color", Duration.ofMillis(100));
        val bound = new CountDownLatch(1);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Ticker(() -> new UninterruptibleStream(Value.of("tick"),
                    () -> UninterruptibleStream.awaitUninterruptibly(released))));
            broker.load(new Palette(() -> color));
            try (val subscriber = broker.open("subscriber", Set.of(tick, paint), inputs -> {
                bound.countDown();
                return Set.of(tick, paint);
            })) {
                assertThat(bound.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            }
            await().atMost(LIMIT).until(() -> broker.attributeSubscriptionCount() == 0);
        } finally {
            released.countDown();
        }
    }

    @Test
    @DisplayName("a stream whose close blocks when a swap replaces it does not keep the replacement from delivering")
    void whenTheCloseOfTheReplacedStreamBlocksThenTheReplacementDelivers() throws Exception {
        val released    = new CountDownLatch(1);
        val invocation  = invocation();
        val values      = new LinkedBlockingQueue<Value>();
        val replacement = new LatestSlotStream<Value>();
        replacement.put(Value.of("new"));
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val handle = broker.load(new Palette(() -> new UninterruptibleStream(Value.of("old"),
                    () -> UninterruptibleStream.awaitUninterruptibly(released))));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("old"));
                val swapping = CompletableFuture.runAsync(() -> broker.swap(handle, new Palette(() -> replacement)),
                        Thread::startVirtualThread);
                assertThat(swapping).succeedsWithin(LIMIT);
                assertThat(values.poll(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.of("new"));
            }
        } finally {
            released.countDown();
        }
    }

    @Test
    @DisplayName("closing a subscription does not wait for a stream whose close blocks")
    void whenTheCloseOfAStreamBlocksThenClosingTheSubscriptionDoesNotWait() throws Exception {
        val released   = new CountDownLatch(1);
        val invocation = invocation();
        val bound      = new CountDownLatch(1);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(() -> new UninterruptibleStream(Value.of("value"),
                    () -> UninterruptibleStream.awaitUninterruptibly(released))));
            val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                bound.countDown();
                return Set.of(invocation);
            });
            assertThat(bound.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            assertThat(CompletableFuture.runAsync(subscriber::close, Thread::startVirtualThread)).succeedsWithin(LIMIT);
        } finally {
            released.countDown();
        }
    }

    @Test
    @DisplayName("a grace period too long to count in nanoseconds keeps the attribute subscription instead of failing the close of its subscriber")
    void whenTheGracePeriodIsTooLongToCountInNanosecondsThenTheAttributeSubscriptionIsKept() {
        val invocation = invocation("palette.color", Duration.ofSeconds(Long.MAX_VALUE));
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Palette(LatestSlotStream::new));
            val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> Set.of(invocation));
            assertThatCode(subscriber::close).doesNotThrowAnyException();
            assertThat(broker.attributeSubscriptionCount()).isEqualTo(1);
        }
    }

    /**
     * A stream whose read ignores interrupts: it delivers its first value, if it
     * has one, and then waits until it is closed. Closing it runs the given action
     * after the read has ended.
     */
    private static class UninterruptibleStream implements Stream<Value> {
        private final CountDownLatch         closed = new CountDownLatch(1);
        private final AtomicReference<Value> first;
        private final Runnable               onClose;

        UninterruptibleStream(@Nullable Value first, Runnable onClose) {
            this.first   = new AtomicReference<>(first);
            this.onClose = onClose;
        }

        static void awaitUninterruptibly(CountDownLatch latch) {
            while (true) {
                try {
                    latch.await();
                    return;
                } catch (InterruptedException ignored) {
                    // The stream under test ignores interrupts.
                }
            }
        }

        @Override
        public Value awaitNext() {
            val value = first.getAndSet(null);
            if (value != null) {
                return value;
            }
            awaitUninterruptibly(closed);
            return null;
        }

        @Override
        public Poll<Value> tryNext() {
            return Poll.empty();
        }

        @Override
        public void close() {
            closed.countDown();
            onClose.run();
        }
    }
}
