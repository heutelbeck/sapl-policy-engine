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

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.Palette;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.repository.AttributeAssignment;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.RepositoryState;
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
@DisplayName("Accepting a repository state and the meaning of explicit bindings")
class RepositoryStateAcceptanceTests {
    private static final RepositoryKey KEY = RepositoryKey.fromInvocation(invocation());

    @Test
    @DisplayName("shutdown closes a repository registration that is still preparing to take the place of a PIP")
    void whenTheBrokerClosesBeforeRepositoryHandoffThenTheReturnedRegistrationIsReleased() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val source     = new ViewSource() {
                           @Override
                           public StateRegistration observeState(String tenant, Consumer<RepositoryState> observer) {
                               entered.complete(null);
                               release.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                               return super.observeState(tenant, observer);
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
                assertThat(source.closed).hasValue(1);
            }
        }
    }

    @Test
    @DisplayName("an explicitly published undefined with generation minus one is a new observation")
    void whenTheFirstBindingHasGenerationMinusOneThenBothObserversDistinguishItFromAbsence() {
        val source       = new ViewSource();
        val brokerValues = new CopyOnWriteArrayList<Value>();
        val scalarValues = new CopyOnWriteArrayList<Value>();
        val invocation   = invocation();
        try (val broker = new PolicyInformationPointAttributeBroker(source);
                val managed = broker.open("managed", Set.of(invocation), inputs -> {
                    brokerValues.add(inputs.get(invocation).value());
                    return Set.of(invocation);
                });
                val scalar = source.observe(invocation, scalarValues::add)) {
            val update = new RepositoryState(2L,
                    Map.of(KEY, new RepositoryState.RepositoryBinding(-1L, Value.UNDEFINED)), null);
            source.observers.forEach(observer -> observer.accept(update));
            source.observers.forEach(observer -> observer.accept(update));
            assertThat(List.of(brokerValues, scalarValues))
                    .allSatisfy(values -> assertThat(values).containsExactly(Value.UNDEFINED, Value.UNDEFINED));
        }
    }

    @Test
    @DisplayName("a new invocation gets its time of first observation while a previously observed binding retains its time")
    void whenASecondKeyJoinsAnEstablishedRouteThenItGetsItsOwnObservationTime() {
        val source = new ViewSource();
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
                assertThat(source.observers).hasSize(1);
            }
        }
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "newer revision already accepted before timestamp failure = {0}")
    @DisplayName("a view that cannot be timestamped is applied at the epoch unless a newer one overtook it, and the repository observation stays registered")
    void whenTimestampingAnIncomingViewFailsThenItIsAppliedAtTheEpochAndTheRepositoryObservationStaysRegistered(
            boolean overtaken) throws Exception {
        val           source     = new ViewSource();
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
            val old = source.observers.getFirst();
            old.accept(view(3, Value.TRUE));
            armed.set(true);
            val publish = CompletableFuture.runAsync(() -> old.accept(view(5, Value.FALSE)),
                    Thread::startVirtualThread);
            try {
                enter.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                if (overtaken) {
                    old.accept(view(6, Value.FALSE));
                }
            } finally {
                resume.complete(null);
            }
            publish.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            old.accept(view(4, Value.TRUE));
            if (overtaken) {
                assertThat(bindings).containsExactly(unbound, granted, new AttributeBinding(Value.FALSE, timed));
            } else {
                val withoutTime = new AttributeBinding(Value.FALSE, Instant.EPOCH);
                assertThat(bindings).containsExactly(unbound, granted, withoutTime);
                old.accept(view(9, Value.TRUE));
                assertThat(bindings).containsExactly(unbound, granted, withoutTime, granted);
                val late = new CopyOnWriteArrayList<AttributeBinding>();
                try (val second = broker.open("late", Set.of(invocation), inputs -> {
                    late.add(inputs.get(invocation));
                    return Set.of(invocation);
                })) {
                    assertThat(late).containsExactly(granted);
                }
            }
            assertThat(source.observers).as("the repository observation stays registered").hasSize(1);
            assertThat(source.closed).hasValue(0);
        }
    }

    @Test
    @DisplayName("a view that cannot be timestamped during the handoff from an unloaded PIP reaches the subscriber as the current state")
    void whenAViewCannotBeTimestampedDuringPipUnloadThenTheSubscriberReceivesTheCurrentState() throws Exception {
        val           source       = new ViewSource();
        val           entered      = new CompletableFuture<Void>();
        val           resume       = new CompletableFuture<Void>();
        val           unloading    = new AtomicReference<Thread>();
        val           failNext     = new AtomicBoolean();
        val           clockFailure = new DateTimeException("Observation clock stopped.");
        InstantSource clock        = () -> {
                                       if (unloading.compareAndSet(Thread.currentThread(), null)) {
                                           entered.complete(null);
                                           resume.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                                       }
                                       if (failNext.getAndSet(false)) {
                                           throw clockFailure;
                                       }
                                       return Instant.EPOCH;
                                   };
        val           target       = invocation();
        val           other        = invocation("ward.department");
        val           values       = new CopyOnWriteArrayList<Value>();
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
                    val registration = source.observers.getFirst();
                    registration.accept(view(2, Value.TRUE));
                    failNext.set(true);
                    registration.accept(view(3, Value.FALSE));
                } finally {
                    resume.complete(null);
                }
                removal.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                assertThat(values).containsExactly(Value.FALSE);
            }
        }
    }

    @Test
    @DisplayName("a PIP that is loaded while the registration of its attribute fails still takes the attribute over")
    void whenARegistrationFailsWhileAPipIsLoadedThenThePipTakesOver() throws Exception {
        val entered    = new CompletableFuture<Void>();
        val refuse     = new CompletableFuture<Void>();
        val failure    = new IllegalStateException("The repository refuses the registration.");
        val repository = new ViewSource() {
                           @Override
                           public StateRegistration observeState(String tenant, Consumer<RepositoryState> observer) {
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
                    assertThat(values).startsWith(Value.error(failure)).endsWith(Value.TRUE)
                            .containsOnly(Value.error(failure), Value.TRUE);
                });
            }
        }
    }

    private static RepositoryState view(long revision, Value value) {
        return new RepositoryState(revision, Map.of(KEY, new RepositoryState.RepositoryBinding(revision, value)), null);
    }

    @Test
    @DisplayName("a repository that throws an Error at registration is an error value for the subscriber instead of an open that never returns")
    void whenTheRegistrationThrowsAnErrorThenTheSubscriberOpensWithAnErrorValue() throws Exception {
        val repository = new ViewSource() {
                           @Override
                           public StateRegistration observeState(String tenant, Consumer<RepositoryState> observer) {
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

    private static class ViewSource implements AttributeRepository {
        final List<Consumer<RepositoryState>> observers = new CopyOnWriteArrayList<>();
        final AtomicInteger                   closed    = new AtomicInteger();

        @Override
        public StateRegistration observeState(String tenant, Consumer<RepositoryState> observer) {
            observers.add(observer);
            return new StateRegistration() {
                @Override
                public RepositoryState initialState() {
                    return new RepositoryState(1, Map.of(), null);
                }

                @Override
                public void close() {
                    closed.incrementAndGet();
                }
            };
        }

        @Override
        public void publish(List<AttributeAssignment> assignments) {
            throw new UnsupportedOperationException("This source delivers prepared repository views.");
        }

        @Override
        public void close() {
            observers.clear();
        }
    }
}
