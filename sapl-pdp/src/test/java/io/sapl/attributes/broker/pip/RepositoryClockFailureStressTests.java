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

import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@Timeout(90)
@DisplayName("A clock that fails while a repository publishes under load")
class RepositoryClockFailureStressTests {

    private static final String   PDP_ID                     = "hospital";
    private static final int      NUMBER_OF_INVOCATIONS      = 16;
    private static final int      INVOCATIONS_PER_SUBSCRIBER = 4;
    private static final int      STABLE_SUBSCRIBERS         = 200;
    private static final int      CHURNING_THREADS           = 4;
    private static final Duration OUTAGES                    = Duration.ofSeconds(3);
    private static final Duration RECOVERY_BUDGET            = Duration.ofSeconds(45);
    private static final Duration BACKOFF                    = Duration.ofMillis(20);
    private static final Duration PAUSE_SLACK                = Duration.ofSeconds(5);

    @Test
    @DisplayName("while the clock throws again and again under load, the keys stay subscribed at the repository, no subscriber sees an error, and every subscriber sees the final values")
    void whenTheClockThrowsUnderLoadThenTheKeysStaySubscribedAndEverySubscriberSeesTheFinalValues() throws Exception {
        val           clockDown      = new AtomicBoolean();
        val           clockFailures  = new AtomicInteger();
        val           repository     = new PublishingRepository();
        InstantSource clock          = () -> {
                                         if (clockDown.get()) {
                                             clockFailures.incrementAndGet();
                                             throw new DateTimeException("Observation clock stopped.");
                                         }
                                         return Instant.EPOCH;
                                     };
        val           invocations    = invocations();
        val           subscribers    = new ArrayList<RecordingSubscriber>();
        val           stop           = new AtomicBoolean();
        val           failures       = new CopyOnWriteArrayList<Throwable>();
        val           errorsObserved = new AtomicInteger();
        try (repository; val broker = new PolicyInformationPointAttributeBroker(registryOf(repository), clock)) {
            for (int i = 0; i < STABLE_SUBSCRIBERS; i++) {
                subscribers.add(
                        new RecordingSubscriber(broker, errorsObserved, "stable-" + i, invocationsOf(invocations, i)));
            }
            val workers = new ArrayList<Thread>();
            workers.add(Thread.startVirtualThread(() -> guarded(failures, () -> {
                while (!stop.get()) {
                    clockDown.set(ThreadLocalRandom.current().nextInt(3) == 0);
                    pause(Duration.ofMillis(40));
                }
            })));
            workers.add(Thread.startVirtualThread(() -> guarded(failures, () -> {
                while (!stop.get()) {
                    repository.publish(Value.of(ThreadLocalRandom.current().nextInt(1000)));
                    pause(Duration.ofMillis(5));
                }
            })));
            for (int thread = 0; thread < CHURNING_THREADS; thread++) {
                val prefix = "churn-" + thread + "-";
                workers.add(Thread.startVirtualThread(() -> guarded(failures, () -> {
                    for (int i = 0; !stop.get(); i++) {
                        new RecordingSubscriber(broker, errorsObserved, prefix + i, invocationsOf(invocations, i))
                                .close();
                    }
                })));
            }
            pause(OUTAGES);
            stop.set(true);
            for (val worker : workers) {
                worker.join();
            }
            clockDown.set(false);
            val last = Value.of("final");
            await().atMost(RECOVERY_BUDGET).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
                repository.publish(last);
                assertThat(subscribers).allSatisfy(subscriber -> assertThat(subscriber.latest())
                        .as("the latest values of %s", subscriber.id).containsOnly(last));
            });
            assertThat(failures).as("failures of the workers and of the subscribers").isEmpty();
            repository.subscribersLeave.set(true);
            subscribers.forEach(RecordingSubscriber::close);
        }
        assertThat(clockFailures).as("times the clock threw during the outages").hasPositiveValue();
        assertThat(errorsObserved).as("error values the subscribers observed").hasValue(0);
        // The stable subscribers depend on every address throughout, so none is taken back and subscribed again.
        assertThat(repository.unsubscribedWhileNeeded).as("addresses taken back while subscribers depend on them")
                .isEmpty();
        assertThat(repository.subscribed).as("keys subscribed at the repository").hasValue(NUMBER_OF_INVOCATIONS);
        assertThat(repository.unsubscribed).as("subscriptions taken back once the subscribers left")
                .hasValue(NUMBER_OF_INVOCATIONS);
    }

    private static List<AttributeFinderInvocation> invocations() {
        val context     = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        val invocations = new ArrayList<AttributeFinderInvocation>();
        for (int i = 0; i < NUMBER_OF_INVOCATIONS; i++) {
            invocations.add(new AttributeFinderInvocation(PDP_ID, "ward.bed" + i, List.of(),
                    new AttributeOptions(Duration.ofMinutes(1), Duration.ofHours(1), BACKOFF, Duration.ZERO, 0L, false),
                    context));
        }
        return invocations;
    }

    private static Set<AttributeFinderInvocation> invocationsOf(List<AttributeFinderInvocation> invocations,
            int subscriber) {
        val chosen = new LinkedHashSet<AttributeFinderInvocation>();
        for (int i = 0; i < INVOCATIONS_PER_SUBSCRIBER; i++) {
            chosen.add(invocations.get((subscriber + i * 3) % invocations.size()));
        }
        return chosen;
    }

    private static void pause(Duration duration) {
        await().pollDelay(duration).atMost(duration.plus(PAUSE_SLACK)).until(() -> true);
    }

    private static void guarded(List<Throwable> failures, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | Error failure) {
            failures.add(failure);
        }
    }

    /** A subscriber that remembers the latest value of each of its invocations. */
    private static final class RecordingSubscriber implements AutoCloseable {
        final String                                            id;
        final Set<AttributeFinderInvocation>                    invocations;
        final Map<AttributeFinderInvocation, Value>             latest = new ConcurrentHashMap<>();
        final AttributeBroker.AttributeDependenciesSubscription subscription;

        RecordingSubscriber(AttributeBroker broker,
                AtomicInteger errorsObserved,
                String id,
                Set<AttributeFinderInvocation> invocations) {
            this.id           = id;
            this.invocations  = invocations;
            this.subscription = broker.open(id, invocations, inputs -> {
                                  inputs.forEach((invocation, binding) -> {
                                                        if (binding.value() instanceof ErrorValue) {
                                                            errorsObserved.incrementAndGet();
                                                        }
                                                        latest.put(invocation, binding.value());
                                                    });
                                  return invocations;
                              });
        }

        List<Value> latest() {
            val values = new ArrayList<Value>();
            for (val invocation : invocations) {
                values.add(latest.getOrDefault(invocation, Value.UNDEFINED));
            }
            return values;
        }

        @Override
        public void close() {
            subscription.close();
        }
    }

    /**
     * An in-memory repository that puts one value at every address in one
     * transaction and counts how often addresses are subscribed and taken back.
     */
    private static final class PublishingRepository implements AttributeRepository {
        final AtomicInteger                  subscribed              = new AtomicInteger();
        final AtomicInteger                  unsubscribed            = new AtomicInteger();
        final AtomicBoolean                  subscribersLeave        = new AtomicBoolean();
        final List<AttributeAddress>         unsubscribedWhileNeeded = new CopyOnWriteArrayList<>();
        private final AttributeRepository    delegate                = new InMemoryAttributeRepository();
        private final List<AttributeAddress> addresses               = new ArrayList<>(NUMBER_OF_INVOCATIONS);

        PublishingRepository() {
            for (val invocation : invocations()) {
                addresses.add(AttributeAddress.fromInvocation(invocation));
            }
        }

        void publish(Value value) {
            delegate.publish(new Transaction(PDP_ID,
                    addresses.stream().map(address -> (AttributeOperation) new Put(address, value)).toList()));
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
        public void subscribe(String pdpId, Set<AttributeAddress> subscribedAddresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            subscribed.addAndGet(subscribedAddresses.size());
            delegate.subscribe(pdpId, subscribedAddresses, answer);
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> unsubscribedAddresses) {
            unsubscribed.addAndGet(unsubscribedAddresses.size());
            if (!subscribersLeave.get()) {
                unsubscribedWhileNeeded.addAll(unsubscribedAddresses);
            }
            delegate.unsubscribe(pdpId, unsubscribedAddresses);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
