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

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.Serial;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.SaplVersion;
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
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

@Timeout(20)
@DisplayName("Atomic capture while a repository transaction is applied")
class RepositoryTransactionAtomicityTests {

    @Test
    @Timeout(30)
    @DisplayName("two keys that are always changed together are never seen apart by a subscriber that needs the second one only some of the time")
    void whenTwoKeysAreAlwaysChangedTogetherThenALazySubscriberNeverSeesThemApart() {
        // The second attribute is subscribed at the repository and unsubscribed again and again while the
        // transactions go on. Whenever the listener sees both, they must stem from the same transaction.
        val a             = invocation("work.a", List.of(Value.of(1)));
        val c             = invocation("work.c", List.of(Value.of(1)));
        val aKey          = AttributeAddress.fromInvocation(a);
        val cKey          = AttributeAddress.fromInvocation(c);
        val apart         = new CopyOnWriteArrayList<List<Value>>();
        val both          = new AtomicInteger();
        val notifications = new AtomicInteger();
        val lastOfA       = new AtomicReference<Value>();
        val transactions  = 2000;
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(Transaction.of(a.pdpId(), new Put(aKey, Value.of(0)), new Put(cKey, Value.of(0))));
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
                    // Each transaction is applied before the next one, so the queue of the repository never fills up.
                    val result = new CompletableFuture<PublishResult>();
                    repository.publish(Transaction.of(a.pdpId(), new Put(aKey, value), new Put(cKey, value)),
                            result::complete);
                    assertThat(result).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(PublishResult.APPLIED);
                }
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    assertThat(lastOfA).hasValue(Value.of(transactions));
                    assertThat(both).as("notifications that carried both attributes").hasPositiveValue();
                });
                assertThat(apart).as("pairs that never were bound together").isEmpty();
            }
        }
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
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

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
