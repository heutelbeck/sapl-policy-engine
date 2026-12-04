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
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.Palette;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.repository.AttributeAssignment;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.RepositoryUpdateListener;
import io.sapl.attributes.broker.repository.BindingStatus;
import io.sapl.attributes.broker.repository.RepositoryBinding;
import io.sapl.attributes.broker.repository.RepositoryUpdate;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@Timeout(20)
@DisplayName("Applying updates of the repository and the meaning of explicit bindings")
class RepositoryUpdateTests {
    private static final RepositoryKey KEY    = RepositoryKey.fromInvocation(invocation());
    private static final Value         FOUND  = Value.of("found by the PIP");
    private static final Value         STORED = Value.of("stored in the repository");

    @Test
    @DisplayName("a key that is subscribed while the broker closes is unsubscribed again")
    void whenTheBrokerClosesWhileAKeyIsSubscribedThenTheSubscriptionIsTakenBack() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val source     = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               entered.complete(null);
                               release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                               return super.subscribe(key);
                           }
                       };
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(source)) {
            val handle = broker.load(new Palette(LatestSlotStream::new));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> Set.of(invocation))) {
                val replacement = CompletableFuture.runAsync(handle::unload, Thread::startVirtualThread);
                try {
                    entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    broker.close();
                } finally {
                    release.complete(null);
                }
                replacement.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                assertThat(source.unsubscribed).hasValue(1);
            }
        }
    }

    @Test
    @DisplayName("a repository that was closed before the broker registered makes a subscribed key an error value at once")
    void whenTheRepositoryWasClosedBeforeTheBrokerRegisteredThenAKeyIsAnErrorValueAtOnce() {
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
    @DisplayName("an explicitly bound undefined is a new attribute binding, apart from a key without a binding")
    void whenUndefinedIsBoundToAKeyThenItIsToldApartFromAKeyWithoutABinding() {
        val source     = new UpdateSource();
        val values     = new CopyOnWriteArrayList<Value>();
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(source);
                val managed = broker.open("managed", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            val explicit = update(1, Value.UNDEFINED);
            source.tell(explicit);
            source.tell(explicit);
            assertThat(values).containsExactly(Value.UNDEFINED, Value.UNDEFINED);
        }
    }

    @Test
    @DisplayName("a new invocation gets its time of first observation while a previously observed binding retains its time")
    void whenASecondKeyJoinsAnEstablishedRouteThenItGetsItsOwnObservationTime() {
        val source = new UpdateSource();
        val clock  = new AtomicReference<>(Instant.EPOCH);
        val stamps = new CopyOnWriteArrayList<Instant>();
        val a      = invocation();
        val b      = invocation("ward.department");
        try (val broker = new PolicyInformationPointAttributeBroker(source, clock::get);
                val first = broker.open("first", Set.of(a), inputs -> {
                    stamps.add(inputs.get(a).timestamp());
                    return Set.of(a);
                })) {
            clock.set(Instant.EPOCH.plusSeconds(10));
            try (val second = broker.open("second", Set.of(a, b), inputs -> {
                stamps.add(inputs.get(a).timestamp());
                stamps.add(inputs.get(b).timestamp());
                return Set.of(a, b);
            })) {
                assertThat(stamps).containsExactly(Instant.EPOCH, Instant.EPOCH, clock.get());
                assertThat(source.subscribed).as("each key is subscribed once").hasValue(2);
            }
        }
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "a later update arrived before the timestamp failure = {0}")
    @DisplayName("an update that cannot be timestamped is applied at the epoch, a later one keeps its own time, and the repository stays observed")
    void whenTimestampingAnUpdateFailsThenItIsAppliedAtTheEpochAndTheRepositoryStaysObserved(boolean overtaken)
            throws Exception {
        val           source     = new UpdateSource();
        val           enter      = new CompletableFuture<Void>();
        val           resume     = new CompletableFuture<Void>();
        val           armed      = new AtomicBoolean();
        val           timed      = Instant.EPOCH.plusSeconds(60);
        InstantSource clock      = () -> {
                                     if (armed.compareAndSet(true, false)) {
                                         enter.complete(null);
                                         resume.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                                         throw new DateTimeException("Observation clock stopped.");
                                     }
                                     return timed;
                                 };
        val           invocation = invocation();
        val           bindings   = new CopyOnWriteArrayList<AttributeBinding>();
        val           unbound    = new AttributeBinding(Value.UNDEFINED, timed);
        val           granted    = new AttributeBinding(Value.TRUE, timed);
        try (val broker = new PolicyInformationPointAttributeBroker(source, clock);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    bindings.add(inputs.get(invocation));
                    return Set.of(invocation);
                })) {
            source.tell(update(1, Value.TRUE));
            armed.set(true);
            val publish = CompletableFuture.runAsync(() -> source.tell(update(2, Value.FALSE)),
                    Thread::startVirtualThread);
            try {
                enter.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                if (overtaken) {
                    source.tell(update(3, Value.FALSE));
                }
            } finally {
                resume.complete(null);
            }
            publish.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            // An update that was applied already is ignored when it is told again.
            source.tell(update(1, Value.TRUE));
            if (overtaken) {
                assertThat(bindings).containsExactly(unbound, granted, new AttributeBinding(Value.FALSE, timed));
            } else {
                val withoutTime = new AttributeBinding(Value.FALSE, Instant.EPOCH);
                assertThat(bindings).containsExactly(unbound, granted, withoutTime);
                source.tell(update(3, Value.TRUE));
                assertThat(bindings).containsExactly(unbound, granted, withoutTime, granted);
                val late = new CopyOnWriteArrayList<AttributeBinding>();
                try (val second = broker.open("late", Set.of(invocation), inputs -> {
                    late.add(inputs.get(invocation));
                    return Set.of(invocation);
                })) {
                    assertThat(late).containsExactly(granted);
                }
            }
            assertThat(source.unsubscribed).as("the key stays subscribed").hasValue(0);
        }
    }

    @Test
    @DisplayName("an update that cannot be timestamped while the repository takes over from an unloaded PIP reaches the subscriber")
    void whenAnUpdateCannotBeTimestampedDuringPipUnloadThenTheSubscriberReceivesTheCurrentValue() throws Exception {
        val           source        = new UpdateSource();
        val           entered       = new CompletableFuture<Void>();
        val           resume        = new CompletableFuture<Void>();
        val           unloading     = new AtomicReference<Thread>();
        val           readsOfUnload = new AtomicInteger();
        val           failNext      = new AtomicBoolean();
        val           clockFailure  = new DateTimeException("Observation clock stopped.");
        InstantSource clock         = () -> {
                                        // The unload reads the time a second time after it subscribed the key at the
                                        // repository.
                                        if (unloading.get() == Thread.currentThread()
                                                && readsOfUnload.incrementAndGet() == 2) {
                                            entered.complete(null);
                                            resume.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                                        }
                                        if (failNext.getAndSet(false)) {
                                            throw clockFailure;
                                        }
                                        return Instant.EPOCH;
                                    };
        val           target        = invocation();
        val           other         = invocation("ward.department");
        val           values        = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker(source, clock);
                val resident = broker.open("resident", Set.of(other), inputs -> Set.of(other))) {
            val pip = broker.load(new Palette(LatestSlotStream::new));
            try (val subscriber = broker.open("subscriber", Set.of(target), inputs -> {
                values.add(inputs.get(target).value());
                return Set.of(target);
            })) {
                val removal = CompletableFuture.runAsync(() -> {
                    unloading.set(Thread.currentThread());
                    pip.unload();
                }, Thread::startVirtualThread);
                try {
                    entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    source.tell(update(1, Value.TRUE));
                    failNext.set(true);
                    source.tell(update(2, Value.FALSE));
                } finally {
                    resume.complete(null);
                }
                removal.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                // Both updates are newer than what the repository told when the key was subscribed. A
                // subscriber that is still busy with the first sees only the second.
                assertThat(values).endsWith(Value.FALSE).isSubsetOf(Value.TRUE, Value.FALSE);
            }
        }
    }

    @Test
    @DisplayName("a PIP that is loaded while the registration of its attribute fails takes the attribute over, and the failure of the source it replaced is not shown")
    void whenARegistrationFailsWhileAPipIsLoadedThenThePipTakesOver() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val refuse     = new CompletableFuture<Void>();
        val failure    = new IllegalStateException("The repository refuses the registration.");
        val repository = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               entered.complete(null);
                               refuse.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                               throw failure;
                           }
                       };
        val invocation = invocation();
        val sources    = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        val values     = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
            val opened = CompletableFuture.supplyAsync(() -> broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            }), Thread::startVirtualThread);
            entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            // The PIP is selected for the attribute while its registration is still under way.
            // The registration then fails before the PIP is in place. The broker opens a
            // source of the PIP for every attempt to put it in place, and uses the last one.
            broker.load(new Palette(() -> {
                refuse.complete(null);
                opened.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                val source = new LatestSlotStream<Value>();
                sources.add(source);
                return source;
            }));
            try (val subscriber = opened.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                await().atMost(LIMIT).untilAsserted(() -> {
                    sources.forEach(source -> source.put(Value.TRUE));
                    assertThat(values).isNotEmpty().containsOnly(Value.TRUE);
                });
            }
        }
    }

    @Test
    @DisplayName("keys that move from an unloaded PIP to the repository become visible together, so a subscriber never sees values that never held together")
    void whenAPipIsUnloadedThenTheKeysItServedMoveToTheRepositoryTogether() {
        val left  = invocation("pair.left");
        val right = invocation("pair.right");
        val pairs = new CopyOnWriteArrayList<List<Value>>();
        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(List.of(new BoundValue(RepositoryKey.fromInvocation(left), STORED, null),
                    new BoundValue(RepositoryKey.fromInvocation(right), STORED, null)));
            val pip = broker.load(new Pair());
            try (val subscriber = broker.open("subscriber", Set.of(left, right), inputs -> {
                pairs.add(List.of(inputs.get(left).value(), inputs.get(right).value()));
                return Set.of(left, right);
            })) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pairs).containsExactly(List.of(FOUND, FOUND)));
                pip.unload();
                assertThat(pairs).containsExactly(List.of(FOUND, FOUND), List.of(STORED, STORED));
            }
        }
    }

    @Test
    @DisplayName("a repository that throws an Error when a key is unsubscribed does not keep a PIP that is loaded from taking the attribute over")
    void whenUnsubscribingThrowsAnErrorThenALoadedPipStillTakesOver() {
        val repository = new UpdateSource() {
                           @Override
                           public void unsubscribe(RepositoryKey key) {
                               throw new AssertionError("The repository under test fails to unsubscribe.");
                           }
                       };
        val invocation = invocation();
        val values     = new CopyOnWriteArrayList<Value>();
        val found      = new LatestSlotStream<Value>();
        found.put(FOUND);
        try (val broker = new PolicyInformationPointAttributeBroker(repository);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                    values.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                })) {
            val loading = catchThrowable(() -> broker.load(new Palette(() -> found)));
            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(Value.UNDEFINED, FOUND));
            assertThat(loading).isNull();
        }
    }

    @Test
    @DisplayName("a repository that tells nothing when a key is subscribed makes the attribute an error value instead of keeping the value of an unloaded PIP")
    void whenTheRepositoryTellsNothingThenTheAttributeIsAnErrorValue() {
        val repository = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               super.subscribe(key);
                               return null;
                           }
                       };
        val invocation = invocation();
        val values     = new CopyOnWriteArrayList<Value>();
        val found      = new LatestSlotStream<Value>();
        found.put(FOUND);
        try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
            val pip = broker.load(new Palette(() -> found));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(values).containsExactly(FOUND));
                pip.unload();
                assertThat(values).containsExactly(FOUND,
                        Value.error(PolicyInformationPointAttributeBroker.ERROR_REPOSITORY_TOLD_NOTHING));
            }
        }
    }

    @Test
    @DisplayName("closing the broker takes back a key the repository has subscribed, also while the subscription of another key of the same step is pending")
    void whenTheBrokerClosesWhileAnotherKeyIsPendingThenAKeyTheRepositorySubscribedIsTakenBack() throws Exception {
        val left       = invocation("pair.left");
        val right      = invocation("pair.right");
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val repository = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               // The first key is subscribed at once, the second waits.
                               if (subscribed.get() == 1) {
                                   entered.complete(null);
                                   release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                               }
                               return super.subscribe(key);
                           }
                       };
        try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
            val pip = broker.load(new Pair());
            broker.open("subscriber", Set.of(left, right), inputs -> Set.of(left, right));
            val unloading = CompletableFuture.runAsync(pip::unload, Thread::startVirtualThread);
            try {
                entered.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                broker.close();
                assertThat(repository.unsubscribed).hasValue(1);
            } finally {
                release.complete(null);
            }
            unloading.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(repository.unsubscribed).hasValue(2);
        }
    }

    @Test
    @DisplayName("a repository that subscribes a key and tells nothing gets the subscription back, so it keeps no subscription nobody takes back")
    void whenTheRepositoryTellsNothingThenTheKeyIsUnsubscribed() {
        val repository = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               super.subscribe(key);
                               return null;
                           }
                       };
        val invocation = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(repository);
                val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> Set.of(invocation))) {
            assertThat(repository.unsubscribed).hasValue(repository.subscribed.get()).hasValue(1);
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

    private static RepositoryUpdate update(long sequence, Value value) {
        return new RepositoryUpdate(sequence,
                Map.of(KEY, new BindingStatus.Bound(new RepositoryBinding(sequence, value))), null);
    }

    @Test
    @DisplayName("a repository that throws an Error at registration is an error value for the subscriber instead of an open that never returns")
    void whenTheRegistrationThrowsAnErrorThenTheSubscriberOpensWithAnErrorValue() throws Exception {
        val repository = new UpdateSource() {
                           @Override
                           public SubscribedBinding subscribe(RepositoryKey key) {
                               throw new NoClassDefFoundError("io/example/MissingDriver");
                           }
                       };
        val invocation = invocation();
        val values     = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
            val opened = CompletableFuture.supplyAsync(() -> broker.open("subscriber", Set.of(invocation), inputs -> {
                values.add(inputs.get(invocation).value());
                return Set.of(invocation);
            }), Thread::startVirtualThread);
            try (val subscriber = opened.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                assertThat(values).singleElement().isInstanceOf(ErrorValue.class);
            }
        }
    }

    /** A repository whose updates the test tells by hand. A key that is subscribed has no binding. */
    private static class UpdateSource implements AttributeRepository {
        final AtomicInteger                       subscribed   = new AtomicInteger();
        final AtomicInteger                       unsubscribed = new AtomicInteger();
        private volatile RepositoryUpdateListener listener;

        void tell(RepositoryUpdate update) {
            listener.onRepositoryUpdate(update);
        }

        @Override
        public void registerListener(RepositoryUpdateListener registered) {
            listener = registered;
        }

        @Override
        public SubscribedBinding subscribe(RepositoryKey key) {
            subscribed.incrementAndGet();
            return new SubscribedBinding(0, new BindingStatus.Unbound());
        }

        @Override
        public void unsubscribe(RepositoryKey key) {
            unsubscribed.incrementAndGet();
        }

        @Override
        public void publish(List<AttributeAssignment> assignments) {
            throw new UnsupportedOperationException("This repository tells prepared updates.");
        }

        @Override
        public void close() {
            // No resources.
        }
    }
}
