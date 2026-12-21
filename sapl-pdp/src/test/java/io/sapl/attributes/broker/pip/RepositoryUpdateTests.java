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

import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.LIMIT;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocation;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocationOf;
import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

/**
 * How the broker follows the attribute repository: which addresses it
 * subscribes, which answers and changes it takes over, and with which time.
 */
@Timeout(20)
@DisplayName("Following the attribute repository")
class RepositoryUpdateTests {
    private static final String PDP_ID = invocation().pdpId();

    private static final Value FOUND  = Value.of("found by the PIP");
    private static final Value STORED = Value.of("stored in the repository");
    private static final Value NEWER  = Value.of("put by a later transaction");

    /** Deep enough that hashing an invocation overflows the stack of every thread of the broker. */
    private static final int TOO_DEEP_TO_HASH = 100_000;

    @Test
    @DisplayName("closing the broker takes back every address it subscribed, also one whose answer is still to come")
    void whenTheBrokerClosesWhileAnAnswerIsPendingThenEverySubscriptionIsTakenBack() throws Exception {
        val release    = new CountDownLatch(1);
        val repository = new CountingRepository(release);
        val invocation = invocation();
        try (repository) {
            try (val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
                broker.open("subscriber", Set.of(invocation), inputs -> Set.of(invocation));
                assertThat(repository.answering.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            assertThat(repository.subscribed).hasValue(1);
            assertThat(repository.unsubscribed).hasValue(1);
        }
    }

    @Test
    @DisplayName("invocations that differ only in their options share one address, subscribed once and taken back once")
    void whenInvocationsDifferOnlyInOptionsThenTheirAddressIsSubscribedOnce() {
        val repository = new CountingRepository(new CountDownLatch(0));
        val plain      = invocation();
        val polled     = withPollInterval(plain, Duration.ofMinutes(5));
        try (repository; val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            val first  = broker.open("first", Set.of(plain), inputs -> Set.of(plain));
            val second = broker.open("second", Set.of(polled), inputs -> Set.of(polled));
            assertThat(repository.subscribed).hasValue(1);
            first.close();
            assertThat(repository.unsubscribed).hasValue(0);
            second.close();
            assertThat(repository.unsubscribed).hasValue(1);
        }
    }

    @Test
    @DisplayName("a repository that was closed before the broker registered makes an attribute an error value")
    void whenTheRepositoryWasClosedBeforeTheBrokerRegisteredThenTheAttributeIsAnErrorValue() {
        val repository = new InMemoryAttributeRepository();
        repository.close();
        val values     = new CopyOnWriteArrayList<Value>();
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(values).singleElement().isInstanceOf(ErrorValue.class));
        }
    }

    @Test
    @DisplayName("a listener that does not return holds up only its own subscriber, not another one of the same value")
    void whenAListenerDoesNotReturnThenAnotherSubscriberOfTheSameValueStillGetsIt() throws Exception {
        val invocation = invocation();
        val holding    = new CountDownLatch(1);
        val release    = new CountDownLatch(1);
        val seen       = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val holder = broker.open("holder", Set.of(invocation), inputs -> {
                    if (STORED.equals(inputs.get(invocation).value())) {
                        holding.countDown();
                        awaitQuietly(release);
                    }
                    return Set.of(invocation);
                });
                val other = broker.open("other", Set.of(invocation), inputs -> {
                    seen.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            try {
                repository.put(PDP_ID, AttributeAddress.fromInvocation(invocation), STORED);

                assertThat(holding.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                await().atMost(LIMIT).untilAsserted(() -> assertThat(seen).contains(STORED));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    @DisplayName("a change that follows an answer given on the subscribing thread is not lost, so the subscriber ends with the newest value")
    void whenAChangeFollowsAnAnswerGivenOnTheSubscribingThreadThenTheSubscriberEndsWithTheNewestValue() {
        val invocation = invocation();
        val address    = AttributeAddress.fromInvocation(invocation);
        val values     = new CopyOnWriteArrayList<Value>();
        val repository = new AnsweringOnTheCallerRepository();
        repository.put(PDP_ID, address, STORED);
        try (val carriers = new BusyCarriers();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            // The repository answered on this thread, inside the state transition that subscribed.
            // The broker takes such an answer over on a virtual thread, which cannot run while
            // every carrier is busy. So the change of the next transaction reaches the broker first.
            repository.put(PDP_ID, address, NEWER);
            carriers.release();

            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).last().isEqualTo(NEWER));
        }
    }

    /** Invocations whose address the repository refuses. */
    static List<Arguments> invocationsWithoutAnAddress() {
        val holdsAnError = Value.ofArray(Value.error("An error injected by the test."));
        val nestedBeyond = nested(ValueJsonMarshaller.MAX_DEPTH + 1);
        return List.of(arguments("an entity that holds an error", withEntityAndArguments(holdsAnError, List.of())),
                arguments("an argument that holds an error", withEntityAndArguments(null, List.of(holdsAnError))),
                arguments("an entity nested one level beyond the limit",
                        withEntityAndArguments(nestedBeyond, List.of())),
                arguments("an argument nested one level beyond the limit",
                        withEntityAndArguments(null, List.of(nestedBeyond))),
                arguments("a PDP id that holds a space", invocationOf("no valid id")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invocationsWithoutAnAddress")
    @DisplayName("an attribute the repository has no address for is an error value to its subscriber")
    void whenTheRepositoryHasNoAddressForAnInvocationThenItsSubscriberSeesAnErrorValue(String refusal,
            AttributeFinderInvocation refused) {
        val values = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            assertThatCode(() -> broker.open("subscriber", Set.of(refused), inputs -> {
                values.add(inputs.get(refused).value());
                return Set.of(refused);
            })).doesNotThrowAnyException();

            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(values).singleElement().isInstanceOf(ErrorValue.class));
        }
    }

    @MethodSource("invocationsWithoutAnAddress")
    @ParameterizedTest(name = "opened together with {0}")
    @DisplayName("an attribute opened together with one the repository has no address for is still served to the next subscriber")
    void whenAnAttributeWasOpenedTogetherWithOneWithoutAnAddressThenTheNextSubscriberStillGetsItsValue(String refusal,
            AttributeFinderInvocation refused) {
        val served = invocation();
        // In this order, so that the broker takes up the served invocation first.
        val together = new LinkedHashSet<>(List.of(served, refused));
        val values   = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            repository.put(PDP_ID, AttributeAddress.fromInvocation(served), STORED);
            // Whatever the broker makes of the first subscriber, it serves the next one.
            catchThrowable(() -> broker.open("first", together, inputs -> together));

            try (val next = broker.open("next", Set.of(served), inputs -> {
                values.add(inputs.get(served).value());
                return Set.of(served);
            })) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(STORED));
            }
        }
    }

    @Test
    @DisplayName("an attribute dependency too deep to be hashed is refused at opening, and the broker serves the next subscriber")
    void whenAnAttributeDependencyIsTooDeepToBeHashedThenOpeningIsRefusedAndTheNextSubscriberIsServed() {
        val tooDeep = onALargeStack(() -> withEntityAndArguments(nested(TOO_DEEP_TO_HASH), List.of()));
        // A set of one element that does not hash it.
        val initial = Collections.singleton(tooDeep);
        val served  = invocation();
        val values  = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            repository.put(PDP_ID, AttributeAddress.fromInvocation(served), STORED);

            assertThatThrownBy(() -> broker.open("deep", initial, inputs -> initial))
                    .isInstanceOf(IllegalArgumentException.class);
            try (val next = broker.open("next", Set.of(served), inputs -> {
                values.add(inputs.get(served).value());
                return Set.of(served);
            })) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(STORED));
            }
        }
    }

    private static Value nested(int levels) {
        Value value = Value.of(1);
        for (var level = 0; level < levels; level++) {
            value = Value.ofArray(value);
        }
        return value;
    }

    /** Builds what walks a deep value on a thread with a stack large enough for it. */
    private static <T> T onALargeStack(Supplier<T> build) {
        val built  = new AtomicReference<T>();
        val thread = new Thread(null, () -> built.set(build.get()), "large-stack", 1L << 30);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return built.get();
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("closing the repository makes every attribute it serves an error value")
    void whenTheRepositoryClosesThenItsAttributesBecomeErrorValues() {
        val values     = new CopyOnWriteArrayList<Value>();
        val invocation = invocation();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            repository.put(PDP_ID, AttributeAddress.fromInvocation(invocation), STORED);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).contains(STORED));

            repository.close();

            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).last().isInstanceOf(ErrorValue.class));
        }
    }

    @Test
    @DisplayName("an absent value and an explicit undefined are the same to a policy, so neither leads to a new notification")
    void whenUndefinedIsPutAtAnAbsentAddressThenNoNewNotification() {
        val values     = new CopyOnWriteArrayList<Value>();
        val invocation = invocation();
        val address    = AttributeAddress.fromInvocation(invocation);
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.UNDEFINED));

            repository.put(PDP_ID, address, Value.UNDEFINED);
            repository.put(PDP_ID, address, STORED);

            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.UNDEFINED, STORED));
        }
    }

    @Test
    @DisplayName("a new invocation gets its time of first observation while a binding observed before keeps its time")
    void whenASecondInvocationJoinsThenItGetsItsOwnObservationTime() {
        val clock  = new AtomicReference<>(Instant.EPOCH);
        val stamps = new CopyOnWriteArrayList<Instant>();
        val a      = invocation();
        val b      = invocation("ward.department");
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository), clock::get);
                val first = broker.open("first", Set.of(a), inputs -> {
                    stamps.add(inputs.get(a).timestamp());
                    return Set.of(a);
                })) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(stamps).containsExactly(Instant.EPOCH));
            clock.set(Instant.EPOCH.plusSeconds(10));
            try (val second = broker.open("second", Set.of(a, b), inputs -> {
                stamps.add(inputs.get(a).timestamp());
                stamps.add(inputs.get(b).timestamp());
                return Set.of(a, b);
            })) {
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(stamps).containsExactly(Instant.EPOCH, Instant.EPOCH, clock.get()));
            }
        }
    }

    @Test
    @DisplayName("a change that cannot be timestamped is taken over at the epoch, and a later one has its own time")
    void whenTimestampingAChangeFailsThenItIsTakenOverAtTheEpoch() {
        val           failOnRepository = new AtomicBoolean();
        val           timed            = Instant.EPOCH.plusSeconds(60);
        InstantSource clock            = () -> {
                                           if ("attribute-repository-worker".equals(Thread.currentThread().getName())
                                                   && failOnRepository.getAndSet(false)) {
                                               throw new DateTimeException("Observation clock stopped.");
                                           }
                                           return timed;
                                       };
        val           invocation       = invocation();
        val           address          = AttributeAddress.fromInvocation(invocation);
        val           bindings         = new CopyOnWriteArrayList<AttributeBinding>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository), clock);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    bindings.add(inputs.get(invocation));
                    return Set.of(invocation);
                })) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(bindings).hasSize(1));
            failOnRepository.set(true);

            repository.put(PDP_ID, address, Value.FALSE);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(bindings).hasSize(2));
            repository.put(PDP_ID, address, Value.TRUE);

            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(bindings).containsExactly(
                            new AttributeBinding(Value.UNDEFINED, timed),
                            new AttributeBinding(Value.FALSE, Instant.EPOCH), new AttributeBinding(Value.TRUE, timed)));
        }
    }

    @Test
    @DisplayName("an evaluation that takes long does not hold up the repository for other subscribers")
    void whenAListenerTakesLongThenOtherSubscribersStillReceiveChanges() {
        val held       = new CountDownLatch(1);
        val release    = new CountDownLatch(1);
        val slow       = invocation();
        val fast       = invocation("ward.department");
        val fastValues = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val slowSubscriber = broker.open("slow", Set.of(slow), inputs -> {
                    if (STORED.equals(inputs.get(slow).value())) {
                        held.countDown();
                        awaitLatch(release);
                    }
                    return Set.of(slow);
                });
                val fastSubscriber = broker.open("fast", Set.of(fast), inputs -> {
                    fastValues.add(inputs.get(fast).value());
                    return Set.of(fast);
                })) {
            try {
                repository.put(PDP_ID, AttributeAddress.fromInvocation(slow), STORED);
                assertThat(awaitLatch(held)).isTrue();

                repository.put(PDP_ID, AttributeAddress.fromInvocation(fast), STORED);

                await().atMost(LIMIT).untilAsserted(() -> assertThat(fastValues).contains(STORED));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    @DisplayName("addresses that move from an unloaded PIP to the repository become visible together, so a subscriber never sees values that never held together")
    void whenAPipIsUnloadedThenTheAddressesItServedMoveToTheRepositoryTogether() {
        val left  = invocation("pair.left");
        val right = invocation("pair.right");
        val pairs = new CopyOnWriteArrayList<List<Value>>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            repository.publish(Transaction.of(PDP_ID, new Put(AttributeAddress.fromInvocation(left), STORED),
                    new Put(AttributeAddress.fromInvocation(right), STORED)));
            val pip = broker.load(new Pair());
            try (val subscriber = broker.open("subscriber", Set.of(left, right), inputs -> {
                pairs.add(List.of(inputs.get(left).value(), inputs.get(right).value()));
                return Set.of(left, right);
            })) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pairs).containsExactly(List.of(FOUND, FOUND)));
                pip.unload();
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(pairs).containsExactly(List.of(FOUND, FOUND), List.of(STORED, STORED)));
            }
        }
    }

    @Test
    @DisplayName("two PDP ids that need the same address each get the value stored under their own PDP id")
    void whenTwoPdpIdsNeedTheSameAddressThenEachGetsItsOwnValue() {
        val ofAlpha     = invocationOf("alpha");
        val ofBeta      = invocationOf("beta");
        val address     = AttributeAddress.fromInvocation(ofAlpha);
        val alphaValues = new CopyOnWriteArrayList<Value>();
        val betaValues  = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            repository.put("alpha", address, STORED);
            repository.put("beta", address, NEWER);
            try (val alpha = broker.open("alpha", Set.of(ofAlpha), recordingInto(ofAlpha, alphaValues));
                    val beta = broker.open("beta", Set.of(ofBeta), recordingInto(ofBeta, betaValues))) {
                await().atMost(LIMIT).untilAsserted(() -> {
                    assertThat(alphaValues).containsExactly(STORED);
                    assertThat(betaValues).containsExactly(NEWER);
                });
            }
        }
    }

    @Test
    @DisplayName("a value put or removed under one PDP id is not told to a subscriber of the same address under another PDP id")
    void whenAValueChangesUnderOnePdpIdThenASubscriberOfAnotherPdpIdIsToldNothing() {
        val ofAlpha     = invocationOf("alpha");
        val ofBeta      = invocationOf("beta");
        val address     = AttributeAddress.fromInvocation(ofAlpha);
        val alphaValues = new CopyOnWriteArrayList<Value>();
        val betaValues  = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val alpha = broker.open("alpha", Set.of(ofAlpha), recordingInto(ofAlpha, alphaValues));
                val beta = broker.open("beta", Set.of(ofBeta), recordingInto(ofBeta, betaValues))) {
            await().atMost(LIMIT).untilAsserted(() -> {
                assertThat(alphaValues).containsExactly(Value.UNDEFINED);
                assertThat(betaValues).containsExactly(Value.UNDEFINED);
            });
            repository.put("alpha", address, STORED);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(alphaValues).last().isEqualTo(STORED));
            repository.put("beta", address, NEWER);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(betaValues).last().isEqualTo(NEWER));
            repository.remove("alpha", address);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(alphaValues).last().isEqualTo(Value.UNDEFINED));

            assertThat(alphaValues).containsExactly(Value.UNDEFINED, STORED, Value.UNDEFINED);
            assertThat(betaValues).containsExactly(Value.UNDEFINED, NEWER);
        }
    }

    @Test
    @DisplayName("a PDP id that lets go of an address leaves the subscription of the same address under another PDP id")
    void whenOnePdpIdLetsGoOfAnAddressThenAnotherPdpIdStillGetsItsChanges() {
        val ofAlpha    = invocationOf("alpha");
        val ofBeta     = invocationOf("beta");
        val address    = AttributeAddress.fromInvocation(ofAlpha);
        val betaValues = new CopyOnWriteArrayList<Value>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
                val beta = broker.open("beta", Set.of(ofBeta), recordingInto(ofBeta, betaValues))) {
            // A change put before the first value is delivered takes its place.
            await().atMost(LIMIT).untilAsserted(() -> assertThat(betaValues).containsExactly(Value.UNDEFINED));
            broker.open("alpha", Set.of(ofAlpha), inputs -> Set.of(ofAlpha)).close();
            repository.put("alpha", address, STORED);
            repository.put("beta", address, NEWER);

            await().atMost(LIMIT).untilAsserted(() -> assertThat(betaValues).last().isEqualTo(NEWER));
            assertThat(betaValues).containsExactly(Value.UNDEFINED, NEWER);
        }
    }

    /** Records each value of one attribute dependency and keeps depending on it. */
    private static AttributeBindingsListener recordingInto(AttributeFinderInvocation invocation, List<Value> values) {
        return inputs -> {
            values.add(inputs.get(invocation).value());
            return Set.of(invocation);
        };
    }

    private static AttributeFinderInvocation withEntityAndArguments(Value entity, List<Value> arguments) {
        val plain = invocation();
        return new AttributeFinderInvocation(plain.pdpId(), plain.attributeName(), entity, arguments, plain.options(),
                plain.ctx());
    }

    private static AttributeFinderInvocation withPollInterval(AttributeFinderInvocation invocation, Duration poll) {
        val options = invocation.options();
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(), new AttributeOptions(options.initialTimeOut(), poll, options.backoff(),
                        options.gracePeriod(), options.retries(), options.fresh()),
                invocation.ctx());
    }

    private static boolean awaitLatch(CountDownLatch latch) {
        try {
            return latch.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** A PIP with two attributes whose values it found together. */
    @PolicyInformationPoint(name = "pair")
    static final class Pair {
        @EnvironmentAttribute
        public Stream<Value> left() {
            return holding(FOUND);
        }

        @EnvironmentAttribute
        public Stream<Value> right() {
            return holding(FOUND);
        }

        private static Stream<Value> holding(Value value) {
            val stream = new LatestSlotStream<Value>();
            stream.put(value);
            return stream;
        }
    }

    /**
     * An in-memory repository that counts the addresses subscribed and taken
     * back. Its answers wait until released, holding its worker, so every later
     * job waits as well and the order of the repository is kept.
     */
    private static final class CountingRepository implements AttributeRepository {
        final AtomicInteger               subscribed   = new AtomicInteger();
        final AtomicInteger               unsubscribed = new AtomicInteger();
        final CountDownLatch              answering    = new CountDownLatch(1);
        private final CountDownLatch      release;
        private final AttributeRepository delegate     = new InMemoryAttributeRepository();

        CountingRepository(CountDownLatch release) {
            this.release = release;
        }

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            delegate.publish(transaction, callback);
        }

        @Override
        public void publish(Transaction transaction) {
            delegate.publish(transaction);
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            delegate.registerListener(listener);
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            subscribed.addAndGet(addresses.size());
            delegate.subscribe(pdpId, addresses, told -> {
                answering.countDown();
                awaitLatch(release);
                answer.accept(told);
            });
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            unsubscribed.addAndGet(addresses.size());
            delegate.unsubscribe(pdpId, addresses);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    /**
     * Keeps every carrier of the virtual thread scheduler busy until released,
     * so that a virtual thread started meanwhile does not run before the
     * release.
     */
    private static final class BusyCarriers implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean();

        BusyCarriers() {
            val carriers = Integer.getInteger("jdk.virtualThreadScheduler.parallelism",
                    Runtime.getRuntime().availableProcessors());
            val running  = new CountDownLatch(carriers);
            for (var carrier = 0; carrier < carriers; carrier++) {
                Thread.startVirtualThread(() -> {
                    running.countDown();
                    while (!released.get()) {
                        Thread.onSpinWait();
                    }
                });
            }
            assertThat(awaitLatch(running)).isTrue();
        }

        void release() {
            released.set(true);
        }

        @Override
        public void close() {
            release();
        }
    }

    /**
     * A repository that performs every job on the thread that hands it over,
     * one after the other. It answers a subscription before {@code subscribe}
     * returns and tells the change of a transaction before {@code publish}
     * returns. It serves the one PDP id of these tests.
     */
    private static final class AnsweringOnTheCallerRepository implements AttributeRepository {
        private final Map<AttributeAddress, Value> values     = new HashMap<>();
        private final Set<AttributeAddress>        subscribed = new HashSet<>();
        private RepositoryListener                 listener   = (pdpId, changes) -> {};

        @Override
        public synchronized void publish(Transaction transaction, Consumer<PublishResult> callback) {
            val changes = new HashMap<AttributeAddress, AttributeValue>();
            for (val operation : transaction.operations()) {
                val address = operation.address();
                switch (operation) {
                case Put(var ignored, var value, var timeToLive) -> values.put(address, value);
                case Remove ignored                              -> values.remove(address);
                }
                if (subscribed.contains(address)) {
                    changes.put(address, valueAt(address));
                }
            }
            if (!changes.isEmpty()) {
                listener.onChange(transaction.pdpId(), Map.copyOf(changes));
            }
            callback.accept(PublishResult.APPLIED);
        }

        @Override
        public void publish(Transaction transaction) {
            publish(transaction, result -> {});
        }

        @Override
        public synchronized void registerListener(RepositoryListener listener) {
            this.listener = listener;
        }

        @Override
        public synchronized void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            val told = new HashMap<AttributeAddress, AttributeValue>();
            for (val address : addresses) {
                subscribed.add(address);
                told.put(address, valueAt(address));
            }
            answer.accept(Map.copyOf(told));
        }

        @Override
        public synchronized void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            subscribed.removeAll(addresses);
        }

        @Override
        public void close() {
            // Nothing to release.
        }

        private AttributeValue valueAt(AttributeAddress address) {
            val value = values.get(address);
            return value == null ? AttributeValue.ABSENT : new Present(value);
        }
    }
}
