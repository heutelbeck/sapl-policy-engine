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

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import lombok.val;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Timeout(20)
@DisplayName("Attribute collection and updates of previously evaluated inputs")
class BrokerReadinessTests {

    @Test
    @DisplayName("concurrent first deliveries with delayed notifications produce one complete notification")
    void whenFirstDeliveriesRaceThenDelayedNotificationsDoNotRepeatTheCapturedNotification() throws Exception {
        val invocations           = pendingInvocations(20);
        val attributeDependencies = Set.copyOf(invocations);
        val notifications         = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val broker = broker(null);
                val subscription = broker.open("concurrent-initial", attributeDependencies, inputs -> {
                    notifications.add(inputs);
                    return attributeDependencies;
                })) {
            val tasks     = new ArrayList<FutureTask<Void>>();
            val producers = new ArrayList<Thread>();
            for (val invocation : invocations) {
                val task = new FutureTask<Void>(() -> {
                    publish(subscription, invocation, Value.TRUE);
                    return null;
                });
                tasks.add(task);
                producers.add(Thread.ofVirtual().unstarted(task));
            }
            val field      = privateLookupIn(PolicyInformationPointAttributeBroker.class, lookup())
                    .findVarHandle(PolicyInformationPointAttributeBroker.class, "lock", ReentrantLock.class);
            val brokerLock = (ReentrantLock) field.get(broker);
            brokerLock.lock();
            try {
                producers.forEach(Thread::start);
                await().atMost(Duration.ofSeconds(5))
                        .until(() -> producers.stream().allMatch(brokerLock::hasQueuedThread));
            } finally {
                brokerLock.unlock();
            }
            for (val task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
            // A producer can join an existing drain and return before the listener runs.
            awaitNotifications(notifications, 1);
            val changed = invocations.getFirst();
            publish(subscription, changed, Value.FALSE);
            await().atMost(Duration.ofSeconds(5))
                    .until(() -> Value.FALSE.equals(notifications.getLast().get(changed).value()));
            assertThat(notifications).satisfiesExactly(
                    first -> assertThat(first).containsOnlyKeys(invocations)
                            .allSatisfy((invocation, binding) -> assertThat(binding.value()).isEqualTo(Value.TRUE)),
                    next -> assertThat(next).containsOnlyKeys(invocations));
        }
    }

    @ValueSource(ints = { 1, 20 })
    @ParameterizedTest(name = "collect {0} initial attributes")
    @DisplayName("initial deliveries form one complete input before evaluation")
    void whenInitialAttributesArriveThenEvaluationWaitsForTheWholeSet(int count) {
        val invocations           = pendingInvocations(count);
        val attributeDependencies = Set.copyOf(invocations);
        val notifications         = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val broker = broker(null); val subscription = broker.open("initial", attributeDependencies, inputs -> {
            notifications.add(inputs);
            return attributeDependencies;
        })) {
            for (val invocation : invocations) {
                assertThat(notifications).isEmpty();
                publish(subscription, invocation, Value.TRUE);
            }
            awaitNotifications(notifications, 1);
            assertThat(notifications).singleElement()
                    .satisfies(inputs -> assertThat(inputs).containsOnlyKeys(invocations));
        }
    }

    @Test
    @DisplayName("updates of collected first values do not bypass collection for the same subscription")
    void whenCollectedFirstValuesChangeThenTheyRemainNewUntilDeliveredToEvaluation() {
        val a             = invocation("work.a", List.of());
        val pending       = pendingInvocations(20);
        val expanded      = expanded(a, pending);
        val notifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val repository = new InMemoryAttributeRepository(); val broker = broker(repository)) {
            repository.publish(List.of(binding(a, Value.TRUE)));
            try (val subscription = broker.open("collecting", Set.of(a), inputs -> {
                notifications.add(inputs);
                return expanded;
            })) {
                awaitNotifications(notifications, 1);
                publish(subscription, pending.getFirst(), Value.TRUE);
                publish(subscription, pending.getFirst(), Value.FALSE);
                assertThat(notifications).singleElement().satisfies(inputs -> assertThat(inputs).containsOnlyKeys(a));
                for (val invocation : pending.subList(1, pending.size())) {
                    assertThat(notifications).hasSize(1);
                    publish(subscription, invocation, Value.TRUE);
                }
                awaitNotifications(notifications, 2);
                assertThat(notifications.getLast()).satisfies(inputs -> {
                    assertThat(inputs).containsOnlyKeys(expanded);
                    assertThat(inputs.get(pending.getFirst()).value()).isEqualTo(Value.FALSE);
                });
            }
        }
    }

    @Test
    @DisplayName("known inputs are tracked separately for subscribers sharing the same attribute subscriptions")
    void whenAKnownInputChangesThenAWarmSubscriberIsNotifiedWhileAColdSubscriberStillCollects() {
        val a                 = invocation("work.a", List.of());
        val pending           = pendingInvocations(2);
        val expanded          = expanded(a, pending);
        val warmNotifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        val coldNotifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val repository = new InMemoryAttributeRepository(); val broker = broker(repository)) {
            repository.publish(List.of(binding(a, Value.TRUE)));
            try (val warm = broker.open("warm", Set.of(a), inputs -> {
                warmNotifications.add(inputs);
                return expanded;
            }); val cold = broker.open("cold", expanded, inputs -> {
                coldNotifications.add(inputs);
                return expanded;
            })) {
                awaitNotifications(warmNotifications, 1);
                repository.publish(List.of(binding(a, Value.FALSE)));
                awaitNotifications(warmNotifications, 2);
                assertThat(warmNotifications.getLast()).satisfies(inputs -> {
                    assertThat(inputs).containsOnlyKeys(a);
                    assertThat(inputs.get(a).value()).isEqualTo(Value.FALSE);
                });
                assertThat(coldNotifications).isEmpty();
                publish(warm, pending.getFirst(), Value.TRUE);
                assertThat(warmNotifications).hasSize(2);
                assertThat(coldNotifications).isEmpty();
                publish(warm, pending.getLast(), Value.TRUE);
                awaitNotifications(warmNotifications, 3);
                awaitNotifications(coldNotifications, 1);
                assertThat(warmNotifications.getLast())
                        .satisfies(inputs -> assertThat(inputs).containsOnlyKeys(expanded));
                assertThat(coldNotifications).singleElement()
                        .satisfies(inputs -> assertThat(inputs).containsOnlyKeys(expanded));
            }
        }
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "known input supplied by PIP: {0}")
    @DisplayName("a renewal is visible even when its value and observation timestamp are equal")
    void whenAKnownBindingIsRenewedThenPendingFirstValuesCannotHideTheRenewal(boolean pipSource) {
        AttributeFinderInvocation a;
        if (pipSource) {
            a = invocation("pending.value", List.of(Value.of("known")));
        } else {
            a = invocation("work.a", List.of());
        }
        val expanded      = expanded(a, pendingInvocations(1));
        val notifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val repository = new InMemoryAttributeRepository(); val broker = broker(repository)) {
            if (!pipSource) {
                repository.publish(List.of(binding(a, Value.TRUE)));
            }
            try (val subscription = broker.open("renewal", Set.of(a), inputs -> {
                notifications.add(inputs);
                return expanded;
            })) {
                if (pipSource) {
                    publish(subscription, a, Value.TRUE);
                }
                awaitNotifications(notifications, 1);
                if (pipSource) {
                    publish(subscription, a, Value.TRUE);
                } else {
                    repository.publish(List.of(binding(a, Value.TRUE)));
                }
                awaitNotifications(notifications, 2);
                assertThat(notifications.getFirst().get(a)).isEqualTo(notifications.getLast().get(a))
                        .isNotSameAs(notifications.getLast().get(a));
            }
        }
    }

    @Test
    @DisplayName("queued known changes survive discovering new pending inputs and remain source-consistent")
    void whenATransferOverlapsDiscoveryThenParallelSubscribersSeeCommittedViewsAndTheQueuedNotificationRuns()
            throws Exception {
        val a        = invocation("work.a", List.of());
        val c        = invocation("work.c", List.of());
        val initial  = Set.of(a, c);
        val expanded = new HashSet<>(expanded(a, pendingInvocations(20)));
        expanded.add(c);
        val entered           = new CompletableFuture<Void>();
        val resume            = new CompletableFuture<Void>();
        val slowNotifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        val fastNotifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = broker(repository);
                val worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory())) {
            repository.publish(List.of(binding(a, Value.TRUE), binding(c, Value.FALSE)));
            val opening = worker.submit(() -> broker.open("slow", initial, inputs -> {
                slowNotifications.add(inputs);
                if (slowNotifications.size() == 1) {
                    entered.complete(null);
                    resume.orTimeout(5, TimeUnit.SECONDS).join();
                }
                return expanded;
            }));
            try {
                entered.get(5, TimeUnit.SECONDS);
                try (val fast = broker.open("fast", initial, inputs -> {
                    fastNotifications.add(inputs);
                    return expanded;
                })) {
                    awaitNotifications(fastNotifications, 1);
                    repository.publish(List.of(binding(a, Value.FALSE), binding(c, Value.TRUE)));
                    awaitNotifications(fastNotifications, 2);
                    assertThat(slowNotifications).singleElement()
                            .satisfies(inputs -> assertPair(inputs, a, c, Value.TRUE, Value.FALSE));
                    resume.complete(null);
                    try (val slow = opening.get(5, TimeUnit.SECONDS)) {
                        awaitNotifications(slowNotifications, 2);
                        assertThat(slowNotifications.getLast())
                                .satisfies(inputs -> assertPair(inputs, a, c, Value.FALSE, Value.TRUE));
                        assertThat(fastNotifications.getLast())
                                .satisfies(inputs -> assertPair(inputs, a, c, Value.FALSE, Value.TRUE));
                    }
                }
            } finally {
                resume.complete(null);
            }
        }
    }

    @Test
    @DisplayName("a changed attribute dependency removed by the running evaluation does not request another notification")
    void whenAChangedDependencyIsDroppedThenOnlyRetainedInputsCanRequestAnotherNotification() throws Exception {
        val a             = invocation("work.a", List.of());
        val c             = invocation("work.c", List.of());
        val expanded      = expanded(a, pendingInvocations(1));
        val entered       = new CompletableFuture<Void>();
        val resume        = new CompletableFuture<Void>();
        val notifications = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = broker(repository);
                val worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory())) {
            repository.publish(List.of(binding(a, Value.TRUE), binding(c, Value.FALSE)));
            val opening = worker.submit(() -> broker.open("dropping", Set.of(a, c), inputs -> {
                notifications.add(inputs);
                entered.complete(null);
                resume.orTimeout(5, TimeUnit.SECONDS).join();
                return expanded;
            }));
            try {
                entered.get(5, TimeUnit.SECONDS);
                repository.publish(List.of(binding(c, Value.TRUE)));
            } finally {
                resume.complete(null);
            }
            try (val subscription = opening.get(5, TimeUnit.SECONDS)) {
                assertThat(notifications).hasSize(1);
            }
        }
    }

    private static void awaitNotifications(List<?> notifications, int expected) {
        await().pollDelay(Duration.ZERO).atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(notifications).hasSize(expected));
    }

    private static void assertPair(Map<AttributeFinderInvocation, AttributeBinding> inputs, AttributeFinderInvocation a,
            AttributeFinderInvocation c, Value expectedA, Value expectedC) {
        assertThat(inputs).containsOnlyKeys(a, c);
        assertThat(inputs.get(a).value()).isEqualTo(expectedA);
        assertThat(inputs.get(c).value()).isEqualTo(expectedC);
    }

    private static PolicyInformationPointAttributeBroker broker(InMemoryAttributeRepository repository) {
        val broker = new PolicyInformationPointAttributeBroker(repository, InstantSource.fixed(Instant.EPOCH));
        broker.load(new PendingPip());
        return broker;
    }

    private static BoundValue binding(AttributeFinderInvocation invocation, Value value) {
        return new BoundValue(RepositoryKey.fromInvocation(invocation), value, null);
    }

    private static Set<AttributeFinderInvocation> expanded(AttributeFinderInvocation a,
            List<AttributeFinderInvocation> pending) {
        val result = new HashSet<>(pending);
        result.add(a);
        return Set.copyOf(result);
    }

    private static List<AttributeFinderInvocation> pendingInvocations(int count) {
        val invocations = new ArrayList<AttributeFinderInvocation>();
        for (int i = 0; i < count; i++) {
            invocations.add(invocation("pending.value", List.of(Value.of("attribute" + i))));
        }
        return List.copyOf(invocations);
    }

    private static AttributeFinderInvocation invocation(String name, List<Value> arguments) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new AttributeFinderInvocation("readiness", name, arguments, new AttributeOptions(Duration.ofMinutes(1),
                Duration.ofMinutes(1), Duration.ofMillis(100), Duration.ZERO, 0L, false), context);
    }

    private static void publish(AttributeBroker.AttributeDependenciesSubscription subscription,
            AttributeFinderInvocation invocation, Value value) {
        // Synchronous mailbox delivery isolates broker scheduling from the asynchronous PIP pump.
        val subscriber            = (PolicyInformationPointAttributeBroker.Subscriber) subscription;
        val attributeSubscription = (PolicyInformationPointAttributeSubscription) subscriber.attributeSubscriptions
                .get(invocation);
        attributeSubscription.publishImmediate(value);
    }

    @PolicyInformationPoint(name = "pending")
    static class PendingPip {
        @EnvironmentAttribute
        public Stream<Value> value(TextValue key) {
            return new LatestSlotStream<>();
        }
    }
}
