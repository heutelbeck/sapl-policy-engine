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

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;

import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.LIMIT;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocation;
import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

@Timeout(20)
@DisplayName("Attribute sources that open subscriptions of their own, as a PIP does when it calls a service behind a PEP")
class NestedAttachmentTests {

    private static final AttributeFinderInvocation RECORD = invocation("ward.patientRecord");
    private static final AttributeFinderInvocation RESULT = invocation("lab.result");
    private static final AttributeFinderInvocation BED    = invocation("ward.bed");
    private static final AttributeFinderInvocation OTHER  = invocation("ward.other");

    @Test
    @DisplayName("a source that needs an attribute another thread is attaching waits for it and receives its value")
    void whenANestedSubscriptionNeedsAPipAnotherThreadAttachesThenItWaitsForItsValue() throws Exception {
        val entered  = new CountDownLatch(1);
        val release  = new CountDownLatch(1);
        val nested   = new AtomicReference<Thread>();
        val received = new CompletableFuture<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Lab(() -> {
                entered.countDown();
                awaitLatch(release);
                return streamOf(Value.TRUE);
            }));
            broker.load(new Ward(() -> {
                nested.set(Thread.currentThread());
                val value = firstValue(broker, "nested", RESULT);
                received.complete(value);
                return streamOf(value);
            }));
            val direct = CompletableFuture.supplyAsync(() -> firstValue(broker, "direct", RESULT),
                    Thread::startVirtualThread);
            awaitLatch(entered);
            val outer = CompletableFuture.supplyAsync(() -> firstValue(broker, "outer", RECORD),
                    Thread::startVirtualThread);
            awaitWaiting(nested);
            release.countDown();
            assertThat(List.of(received.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS),
                    outer.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS),
                    direct.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))).containsOnly(Value.TRUE);
        }
    }

    @Test
    @DisplayName("a source that needs a repository attribute while the repository is slow waits for it and receives its value")
    void whenANestedSubscriptionNeedsARepositoryAttributeWhileTheRepositoryIsSlowThenItWaitsForItsValue()
            throws Exception {
        val entered    = new CountDownLatch(1);
        val release    = new CountDownLatch(1);
        val nested     = new AtomicReference<Thread>();
        val received   = new CompletableFuture<Value>();
        val repository = new SlowRepository(entered, release);
        repository.delegate.put(BED.pdpId(), AttributeAddress.fromInvocation(BED), Value.TRUE);
        try (val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            broker.load(new Ward(() -> {
                nested.set(Thread.currentThread());
                val value = firstValue(broker, "nested", BED);
                received.complete(value);
                return streamOf(value);
            }));
            val registering = CompletableFuture.supplyAsync(() -> firstValue(broker, "registering", OTHER),
                    Thread::startVirtualThread);
            awaitLatch(entered);
            val outer = CompletableFuture.supplyAsync(() -> firstValue(broker, "outer", RECORD),
                    Thread::startVirtualThread);
            awaitWaiting(nested);
            release.countDown();
            assertThat(List.of(received.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS),
                    outer.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))).containsOnly(Value.TRUE);
            assertThat(registering.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isEqualTo(Value.UNDEFINED);
        } finally {
            repository.close();
        }
    }

    @Test
    @DisplayName("two sources that need each other on two threads are in a dependency cycle that both observe as an error value instead of a deadlock")
    void whenTwoSourcesNeedEachOtherOnTwoThreadsThenTheDependencyCycleIsReported() throws Exception {
        val bothEntered = new CountDownLatch(2);
        val thrown      = new CopyOnWriteArrayList<RuntimeException>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new Lab(() -> needing(broker, bothEntered, thrown, RECORD)));
            broker.load(new Ward(() -> needing(broker, bothEntered, thrown, RESULT)));
            val result          = CompletableFuture.supplyAsync(() -> firstValue(broker, "result", RESULT),
                    Thread::startVirtualThread);
            val patientRecord   = CompletableFuture.supplyAsync(() -> firstValue(broker, "record", RECORD),
                    Thread::startVirtualThread);
            val dependencyCycle = Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE);
            assertThat(List.of(result.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS),
                    patientRecord.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))).containsOnly(dependencyCycle);
            assertThat(thrown).isEmpty();
        }
    }

    @ParameterizedTest(name = "fresh: {0}, while its stream is read: {1}")
    @CsvSource({ "false, false", "true, false", "false, true", "true, true" })
    @DisplayName("a source that depends on its own attribute is in a dependency cycle and observes it as an error value at once")
    void whenASourceDependsOnItsOwnAttributeThenItObservesTheDependencyCycle(boolean isFresh,
            boolean whileItsStreamIsRead) throws Exception {
        val observed = new CompletableFuture<Value>();
        val own      = isFresh ? fresh(RECORD) : RECORD;
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            Supplier<Value> asking = () -> {
                val value = firstValue(broker, "nested", own);
                observed.complete(value);
                return Value.TRUE;
            };
            broker.load(new Ward(() -> whileItsStreamIsRead ? new AskingStream(asking) : streamOf(asking.get())));
            try (val outer = broker.open("outer", Set.of(RECORD), inputs -> Set.of(RECORD))) {
                assertThat(observed.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                        .isEqualTo(Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE));
            }
        }
    }

    private static AttributeFinderInvocation fresh(AttributeFinderInvocation invocation) {
        val options = invocation.options();
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(), new AttributeOptions(options.initialTimeOut(), options.pollInterval(),
                        options.backoff(), options.gracePeriod(), options.retries(), true),
                invocation.ctx());
    }

    /** A stream that asks for its only value when it is read for the first time. */
    private static final class AskingStream implements Stream<Value> {
        private final LatestSlotStream<Value> values   = new LatestSlotStream<>();
        private final AtomicBoolean           hasAsked = new AtomicBoolean();
        private final Supplier<Value>         asking;

        AskingStream(Supplier<Value> asking) {
            this.asking = asking;
        }

        private void askOnce() {
            if (hasAsked.compareAndSet(false, true)) {
                values.put(asking.get());
            }
        }

        @Override
        public Value awaitNext() throws InterruptedException {
            askOnce();
            return values.awaitNext();
        }

        @Override
        public Poll<Value> tryNext() {
            askOnce();
            return values.tryNext();
        }

        @Override
        public void close() {
            values.close();
        }
    }

    private static Stream<Value> needing(AttributeBroker broker, CountDownLatch bothEntered,
            List<RuntimeException> thrown, AttributeFinderInvocation other) {
        bothEntered.countDown();
        awaitLatch(bothEntered);
        try {
            return streamOf(firstValue(broker, "needs-" + other.attributeName().full(), other));
        } catch (IllegalStateException failure) {
            thrown.add(failure);
            return streamOf(Value.FALSE);
        }
    }

    private static Value firstValue(AttributeBroker broker, String id, AttributeFinderInvocation invocation) {
        val first = new CompletableFuture<Value>();
        broker.open(id, Set.of(invocation), inputs -> {
            first.complete(inputs.get(invocation).value());
            return Set.of(invocation);
        });
        return first.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private static Stream<Value> streamOf(Value value) {
        val stream = new LatestSlotStream<Value>();
        stream.put(value);
        return stream;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitWaiting(AtomicReference<Thread> thread) {
        await().atMost(LIMIT).until(() -> thread.get() != null && (thread.get().getState() == Thread.State.WAITING
                || thread.get().getState() == Thread.State.TIMED_WAITING));
    }

    @PolicyInformationPoint(name = "lab")
    static final class Lab {
        private final Supplier<Stream<Value>> source;

        Lab(Supplier<Stream<Value>> source) {
            this.source = source;
        }

        @EnvironmentAttribute
        public Stream<Value> result() {
            return source.get();
        }
    }

    @PolicyInformationPoint(name = "ward")
    static final class Ward {
        private final Supplier<Stream<Value>> source;

        Ward(Supplier<Stream<Value>> source) {
            this.source = source;
        }

        @EnvironmentAttribute
        public Stream<Value> patientRecord() {
            return source.get();
        }
    }

    /**
     * A repository that takes its time to answer a subscription, as one behind a
     * network does. It holds its worker until released, so every later job waits
     * as well and the order of the repository is kept.
     */
    private static final class SlowRepository implements AttributeRepository {
        final InMemoryAttributeRepository delegate = new InMemoryAttributeRepository();
        private final CountDownLatch      entered;
        private final CountDownLatch      release;

        SlowRepository(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            delegate.registerListener(listener);
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            delegate.subscribe(pdpId, addresses, told -> {
                entered.countDown();
                awaitLatch(release);
                answer.accept(told);
            });
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            delegate.unsubscribe(pdpId, addresses);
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
        public void close() {
            delegate.close();
        }
    }
}
