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
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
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
    private static final Value FOUND  = Value.of("found by the PIP");
    private static final Value STORED = Value.of("stored in the repository");

    @Test
    @DisplayName("closing the broker takes back every address it subscribed, also one whose answer is still to come")
    void whenTheBrokerClosesWhileAnAnswerIsPendingThenEverySubscriptionIsTakenBack() throws Exception {
        val release    = new CountDownLatch(1);
        val repository = new CountingRepository(release);
        val invocation = invocation();
        try (repository) {
            try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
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
        try (repository; val broker = new PolicyInformationPointAttributeBroker(repository)) {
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
        try (val broker = new PolicyInformationPointAttributeBroker(repository);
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
                val broker = new PolicyInformationPointAttributeBroker(repository);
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
                repository.put(AttributeAddress.fromInvocation(invocation), STORED);

                assertThat(holding.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                await().atMost(LIMIT).untilAsserted(() -> assertThat(seen).contains(STORED));
            } finally {
                release.countDown();
            }
        }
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
                val broker = new PolicyInformationPointAttributeBroker(repository);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            repository.put(AttributeAddress.fromInvocation(invocation), STORED);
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
                val broker = new PolicyInformationPointAttributeBroker(repository);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.UNDEFINED));

            repository.put(address, Value.UNDEFINED);
            repository.put(address, STORED);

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
                val broker = new PolicyInformationPointAttributeBroker(repository, clock::get);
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
                                           if (Thread.currentThread().getName().equals("attribute-repository-worker")
                                                   && failOnRepository.getAndSet(false)) {
                                               throw new DateTimeException("Observation clock stopped.");
                                           }
                                           return timed;
                                       };
        val           invocation       = invocation();
        val           address          = AttributeAddress.fromInvocation(invocation);
        val           bindings         = new CopyOnWriteArrayList<AttributeBinding>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository, clock);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    bindings.add(inputs.get(invocation));
                    return Set.of(invocation);
                })) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(bindings).hasSize(1));
            failOnRepository.set(true);

            repository.put(address, Value.FALSE);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(bindings).hasSize(2));
            repository.put(address, Value.TRUE);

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
                val broker = new PolicyInformationPointAttributeBroker(repository);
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
                repository.put(AttributeAddress.fromInvocation(slow), STORED);
                assertThat(awaitLatch(held)).isTrue();

                repository.put(AttributeAddress.fromInvocation(fast), STORED);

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
                val broker = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(Transaction.of(new Put(AttributeAddress.fromInvocation(left), STORED),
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
        public void subscribe(Set<AttributeAddress> addresses, Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            subscribed.addAndGet(addresses.size());
            delegate.subscribe(addresses, told -> {
                answering.countDown();
                awaitLatch(release);
                answer.accept(told);
            });
        }

        @Override
        public void unsubscribe(Set<AttributeAddress> addresses) {
            unsubscribed.addAndGet(addresses.size());
            delegate.unsubscribe(addresses);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
