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

import java.io.Serial;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.NumberValue;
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
@DisplayName("Atomic capture while a repository transaction is applied")
class RepositoryTransactionAtomicityTests {

    @Test
    @DisplayName("an independent request for a notification and a new subscriber cannot capture a partially applied transfer")
    void whenSubscribersArriveBetweenTwoBindingsOfOneUpdateThenBothSeeTheCommittedTransfer() throws Exception {
        val barrier  = new BindingBarrier();
        val a        = invocation("work.a", List.of(barrier.invocationArgument()));
        val c        = invocation("work.c", List.of(barrier.invocationArgument()));
        val trigger  = invocation("external.signal", List.of(Value.of("wake")));
        val pending  = invocation("external.signal", List.of(Value.of("pending")));
        val pair     = Set.of(a, c);
        val expanded = Set.of(a, c, trigger, pending);
        val existing = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
        val joining  = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();

        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository);
                val worker = Executors.newVirtualThreadPerTaskExecutor()) {
            broker.load(new ExternalPip());
            repository.publish(List.of(binding(a, Value.TRUE), binding(c, Value.FALSE)));
            try (val handle = broker.open("existing", Set.of(a, c, trigger), inputs -> {
                existing.add(inputs);
                return expanded;
            })) {
                val subscription           = (PolicyInformationPointAttributeBroker.Subscriber) handle;
                val signal                 = subscription.attributeSubscriptions.get(trigger);
                val attributeSubscriptionA = subscription.attributeSubscriptions.get(a);
                val attributeSubscriptionC = subscription.attributeSubscriptions.get(c);
                signal.accept(signal.source(), Value.FALSE);
                assertThat(existing).singleElement()
                        .satisfies(inputs -> assertPair(inputs, a, c, Value.TRUE, Value.FALSE));
                assertThat(subscription.attributeSubscriptions.get(pending).attributeBinding()).isEmpty();

                val field          = privateLookupIn(PolicyInformationPointAttributeBroker.class, lookup())
                        .findVarHandle(PolicyInformationPointAttributeBroker.class, "lock", ReentrantLock.class);
                val brokerLock     = (ReentrantLock) field.get(broker);
                val notifyPip      = new FutureTask<Void>(() -> signal.accept(signal.source(), Value.TRUE), null);
                val openSubscriber = new FutureTask<AttributeBroker.AttributeDependenciesSubscription>(
                        () -> broker.open("joining", pair, inputs -> {
                                               joining.add(inputs);
                                               return pair;
                                           }));
                val notifier       = Thread.ofVirtual().unstarted(notifyPip);
                val opener         = Thread.ofVirtual().unstarted(openSubscriber);
                val transfer       = worker.submit(() -> {
                                       barrier.armForCurrentThread();
                                       repository.publish(List.of(binding(a, Value.FALSE), binding(c, Value.TRUE)));
                                   });
                try {
                    barrier.halfway.get(5, TimeUnit.SECONDS);
                    // The barrier publishes the first write and holds the second. Both committed pairs have unequal
                    // values.
                    assertThat(attributeSubscriptionA.attributeBinding().orElseThrow().value())
                            .isEqualTo(attributeSubscriptionC.attributeBinding().orElseThrow().value());
                    notifier.start();
                    opener.start();
                    await().atMost(Duration.ofSeconds(5))
                            .until(() -> (brokerLock.hasQueuedThread(notifier) || notifyPip.isDone())
                                    && (brokerLock.hasQueuedThread(opener) || openSubscriber.isDone()));
                    assertThat(existing).singleElement()
                            .satisfies(inputs -> assertPair(inputs, a, c, Value.TRUE, Value.FALSE));
                    assertThat(joining).isEmpty();
                    assertThat(brokerLock.hasQueuedThread(notifier)).isTrue();
                    assertThat(brokerLock.hasQueuedThread(opener)).isTrue();
                } finally {
                    barrier.resume.complete(null);
                }
                transfer.get(5, TimeUnit.SECONDS);
                notifyPip.get(5, TimeUnit.SECONDS);
                try (val joined = openSubscriber.get(5, TimeUnit.SECONDS)) {
                    assertThat(joining).isNotEmpty()
                            .allSatisfy(inputs -> assertPair(inputs, a, c, Value.FALSE, Value.TRUE));
                    assertThat(existing).allSatisfy(inputs -> {
                        assertThat(inputs).containsOnlyKeys(a, c, trigger);
                        assertThat(List.of(inputs.get(a).value(), inputs.get(c).value()))
                                .isIn(List.of(Value.TRUE, Value.FALSE), List.of(Value.FALSE, Value.TRUE));
                    }).anySatisfy(inputs -> {
                        assertThat(inputs.get(trigger).value()).isEqualTo(Value.TRUE);
                        assertPair(inputs, a, c, Value.FALSE, Value.TRUE);
                    });
                }
            } finally {
                barrier.resume.complete(null);
            }
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("two keys that are always changed together are never seen apart by a subscriber that needs the second one only some of the time")
    void whenTwoKeysAreAlwaysChangedTogetherThenALazySubscriberNeverSeesThemApart() {
        // The second attribute is subscribed at the repository and unsubscribed again and again while the
        // transactions go on. Whenever the listener sees both, they must stem from the same transaction.
        val a             = invocation("work.a", List.of(Value.of(1)));
        val c             = invocation("work.c", List.of(Value.of(1)));
        val aKey          = RepositoryKey.fromInvocation(a);
        val cKey          = RepositoryKey.fromInvocation(c);
        val apart         = new CopyOnWriteArrayList<List<Value>>();
        val both          = new AtomicInteger();
        val notifications = new AtomicInteger();
        val lastOfA       = new AtomicReference<Value>();
        val transactions  = 2000;
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository)) {
            repository
                    .publish(List.of(new BoundValue(aKey, Value.of(0), null), new BoundValue(cKey, Value.of(0), null)));
            try (val subscription = broker.open("lazy", Set.of(a), bindings -> {
                val seenA = bindings.get(a);
                val seenC = bindings.get(c);
                if (seenA != null) {
                    lastOfA.set(seenA.value());
                }
                if (seenA != null && seenC != null) {
                    both.incrementAndGet();
                    if (!seenA.value().equals(seenC.value())) {
                        apart.add(List.of(seenA.value(), seenC.value()));
                    }
                }
                return notifications.incrementAndGet() % 3 == 0 ? Set.of(a) : Set.of(a, c);
            })) {
                for (int transaction = 1; transaction <= transactions; transaction++) {
                    val value = Value.of(transaction);
                    repository.publish(List.of(new BoundValue(aKey, value, null), new BoundValue(cKey, value, null)));
                }
                await().atMost(Duration.ofSeconds(10))
                        .untilAsserted(() -> assertThat(lastOfA).hasValue(Value.of(transactions)));
                assertThat(apart).as("pairs that never were bound together").isEmpty();
                assertThat(both).as("notifications that carried both attributes").hasPositiveValue();
            }
        }
    }

    private static void assertPair(Map<AttributeFinderInvocation, AttributeBinding> inputs, AttributeFinderInvocation a,
            AttributeFinderInvocation c, Value expectedA, Value expectedC) {
        assertThat(inputs.get(a).value()).isEqualTo(expectedA);
        assertThat(inputs.get(c).value()).isEqualTo(expectedC);
    }

    private static BoundValue binding(AttributeFinderInvocation invocation, Value value) {
        // The key carries the argument of the invocation, so that the broker pauses when it looks the key up.
        return new BoundValue(RepositoryKey.fromInvocation(invocation), value, null);
    }

    private static AttributeFinderInvocation invocation(String name, List<Value> arguments) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new AttributeFinderInvocation("installation", name, arguments,
                new AttributeOptions(Duration.ofMinutes(1), Duration.ofMinutes(1), Duration.ofMillis(100),
                        Duration.ZERO, 0L, false),
                context);
    }

    private static final class BindingBarrier {
        final CompletableFuture<Void> halfway = new CompletableFuture<>();
        final CompletableFuture<Void> resume  = new CompletableFuture<>();
        private volatile Thread       publisher;
        private LookupNumber          firstLookup;

        NumberValue invocationArgument() {
            return new NumberValue(new LookupNumber(this));
        }

        void armForCurrentThread() {
            publisher = Thread.currentThread();
        }

        void onKeyHash(LookupNumber number) {
            // Only the lookup of the second distinct repository key while the broker applies the update of the
            // transfer pauses. The first key is bound by then, the second is not.
            if (publisher != Thread.currentThread() || halfway.isDone() || !isApplyingAnUpdate()) {
                return;
            }
            if (firstLookup == null) {
                firstLookup = number;
            } else if (firstLookup != number) {
                halfway.complete(null);
                resume.orTimeout(10, TimeUnit.SECONDS).join();
            }
        }
    }

    private static boolean isApplyingAnUpdate() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> "apply".equals(frame.getMethodName())
                && PolicyInformationPointAttributeBroker.class.getName().equals(frame.getClassName())));
    }

    private static final class LookupNumber extends BigDecimal {
        @Serial
        private static final long serialVersionUID = 1L;

        private final transient BindingBarrier barrier;

        LookupNumber(BindingBarrier barrier) {
            super(1);
            this.barrier = barrier;
        }

        @Override
        public int signum() {
            // NumberValue uses signum when hashing a numeric repository key. Its numeric result stays unchanged.
            barrier.onKeyHash(this);
            return super.signum();
        }
    }

    @PolicyInformationPoint(name = "external")
    static class ExternalPip {
        @EnvironmentAttribute
        public Stream<Value> signal(TextValue key) {
            return new LatestSlotStream<>();
        }
    }
}
