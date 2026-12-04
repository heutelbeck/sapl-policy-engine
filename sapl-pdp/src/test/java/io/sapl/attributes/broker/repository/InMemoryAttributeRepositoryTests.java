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
package io.sapl.attributes.broker.repository;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.RepositoryUpdateListener;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.AttributeAssignment.UnboundValue;
import lombok.val;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("InMemoryAttributeRepository")
class InMemoryAttributeRepositoryTests {

    private InMemoryAttributeRepository repository;

    @BeforeEach
    void setUp() {
        repository = new InMemoryAttributeRepository();
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    private static final String TEST_PDP_ID = "test-pdp";

    private static AttributeFinderInvocation invocation(String fqn) {
        return invocation(fqn, TEST_PDP_ID);
    }

    private static AttributeFinderInvocation invocation(String fqn, String pdpId) {
        return new AttributeFinderInvocation(pdpId, fqn, List.of(),
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100),
                        Duration.ZERO, 0L, false),
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }

    private static RepositoryKey repoKey(String fqn) {
        return new RepositoryKey(null, fqn, List.of(), TEST_PDP_ID);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("the same attribute observed by two different pdpIds maps to distinct repository keys (tenant isolation)")
    void whenSameAttributeDifferentPdpIdThenDistinctRepositoryKeys() {
        val keyTenantA = RepositoryKey.fromInvocation(invocation("env.shared", "tenant-a"));
        val keyTenantB = RepositoryKey.fromInvocation(invocation("env.shared", "tenant-b"));

        assertThat(keyTenantA).isNotEqualTo(keyTenantB);
    }

    /**
     * Observes one key the way a simple observer does: its value at once, and its
     * value after every update that changes it.
     */
    private static Listening observe(AttributeRepository observed, AttributeFinderInvocation invocation,
            Consumer<Value> onValue) {
        val key         = RepositoryKey.fromInvocation(invocation);
        val observation = new Listening(observed, update -> {
                            val unavailable = update.unavailable();
                            val status      = update.changed().get(key);
                            if (unavailable != null) {
                                onValue.accept(unavailable);
                            } else if (status != null) {
                                onValue.accept(status.value());
                            }
                        });
        onValue.accept(observation.subscribe(key).status().value());
        return observation;
    }

    /**
     * A repository has one listener. A test wants to look at its updates from
     * several places, so this one listener hands every update on to all of them,
     * in the order they were added.
     */
    private static final class Fanout implements RepositoryUpdateListener {
        private static final Map<AttributeRepository, Fanout> BY_REPOSITORY = Collections
                .synchronizedMap(new IdentityHashMap<>());

        private final List<RepositoryUpdateListener> targets = new CopyOnWriteArrayList<>();

        static Fanout of(AttributeRepository repository) {
            return BY_REPOSITORY.computeIfAbsent(repository, absent -> {
                val fanout = new Fanout();
                repository.registerListener(fanout);
                return fanout;
            });
        }

        @Override
        public void onRepositoryUpdate(RepositoryUpdate update) {
            targets.forEach(target -> target.onRepositoryUpdate(update));
        }
    }

    /**
     * One place that looks at the updates of a repository, and the keys it has
     * subscribed. It takes every subscription back when it is closed.
     */
    private static final class Listening implements AutoCloseable {
        private final AttributeRepository      repository;
        private final RepositoryUpdateListener listener;
        private final List<RepositoryKey>      keys = new CopyOnWriteArrayList<>();

        Listening(AttributeRepository repository, RepositoryUpdateListener listener) {
            this.repository = repository;
            this.listener   = listener;
            Fanout.of(repository).targets.add(listener);
        }

        SubscribedBinding subscribe(RepositoryKey key) {
            keys.add(key);
            return repository.subscribe(key);
        }

        void unsubscribe(RepositoryKey key) {
            keys.remove(key);
            repository.unsubscribe(key);
        }

        @Override
        public void close() {
            keys.forEach(repository::unsubscribe);
            keys.clear();
            Fanout.of(repository).targets.remove(listener);
        }
    }

    private static final class Recorder implements Consumer<Value> {
        final List<Value> values = new CopyOnWriteArrayList<>();

        @Override
        public void accept(Value value) {
            values.add(value);
        }
    }

    /** A listener that records every update it is told. */
    private final class Watch implements AutoCloseable {
        final List<RepositoryUpdate> updates = new CopyOnWriteArrayList<>();
        final Listening              observation;

        Watch(RepositoryKey... keys) {
            observation = new Listening(repository, updates::add);
            for (val key : keys) {
                observation.subscribe(key);
            }
        }

        /** The value of each of these keys in every update, or null where an update did not change the key. */
        List<List<Value>> values(RepositoryKey... keys) {
            return updates.stream().map(update -> {
                val values = new java.util.ArrayList<Value>();
                for (val key : keys) {
                    val status = update.changed().get(key);
                    values.add(status == null ? null : status.value());
                }
                return (List<Value>) values;
            }).toList();
        }

        @Override
        public void close() {
            observation.close();
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("concurrent transactions on one key are numbered, so an observer that keeps the latest update ends on what the repository holds")
    void whenTransactionsRaceThenTheUpdateWithTheHighestNumberIsWhatTheRepositoryHolds() throws InterruptedException {
        val key = repoKey("env.race");
        for (int round = 0; round < 300; round++) {
            try (val repo = new InMemoryAttributeRepository()) {
                val latest      = new AtomicReference<RepositoryUpdate>();
                val observation = new Listening(repo, update -> {
                                    // Updates are told outside the lock and can overtake each other.
                                    LockSupport.parkNanos(1_000);
                                    latest.accumulateAndGet(update, (held,
                                            told) -> held == null || told.sequence() > held.sequence() ? told : held);
                                });
                observation.subscribe(key);
                val barrier = new CyclicBarrier(2);
                val writerA = Thread.ofVirtual().unstarted(publisher(repo, barrier, Value.of(1)));
                val writerB = Thread.ofVirtual().unstarted(publisher(repo, barrier, Value.of(2)));
                writerA.start();
                writerB.start();
                writerA.join();
                writerB.join();
                val held = observation.subscribe(key);
                assertThat(latest.get().sequence()).as("round %d", round).isEqualTo(held.sequence()).isEqualTo(2L);
                assertThat(latest.get().changed().get(key)).as("round %d", round).isEqualTo(held.status());
            }
        }
    }

    private static Runnable publisher(InMemoryAttributeRepository repo, CyclicBarrier barrier, Value value) {
        return () -> {
            try {
                barrier.await();
            } catch (InterruptedException | BrokenBarrierException e) {
                Thread.currentThread().interrupt();
                return;
            }
            repo.publish(repoKey("env.race"), value);
        };
    }

    @Test
    @DisplayName("one transaction tells one update, with the final assignment for each key")
    void whenATransactionTakesEffectThenAnObservationIsToldOneUpdateWithItsFinalBindings() {
        val department = repoKey("work.department");
        val clearance  = repoKey("work.clearance");
        try (val watch = new Watch(department, clearance)) {
            repository.publish(List.of(new BoundValue(department, Value.of("HR"), null),
                    new BoundValue(clearance, Value.of(5), null)));
            repository.publish(List.of(new UnboundValue(department), new BoundValue(department, Value.of("IT"), null),
                    new BoundValue(clearance, Value.of(1), null)));
            assertThat(watch.values(department, clearance)).containsExactly(List.of(Value.of("HR"), Value.of(5)),
                    List.of(Value.of("IT"), Value.of(1)));
            assertThat(watch.updates).extracting(RepositoryUpdate::sequence).containsExactly(1L, 2L);
        }
    }

    @Test
    @DisplayName("a transaction that changes no subscribed key tells nothing, and an update holds only subscribed keys")
    void whenATransactionChangesOtherKeysThenAnObservationIsToldOnlyTheKeysItHasSubscribed() {
        val department = repoKey("work.department");
        val clearance  = repoKey("work.clearance");
        try (val watch = new Watch(department)) {
            repository.publish(clearance, Value.of(5));
            repository.publish(List.of(new BoundValue(department, Value.of("HR"), null),
                    new BoundValue(clearance, Value.of(1), null)));
            assertThat(watch.updates).singleElement().satisfies(update -> {
                assertThat(update.sequence()).isEqualTo(1L);
                assertThat(update.changed()).containsOnlyKeys(department);
            });
        }
    }

    @Test
    @DisplayName("a key that is unsubscribed as often as it was subscribed is told no more")
    void whenAKeyIsUnsubscribedAsOftenAsItWasSubscribedThenItsChangesAreToldNoMore() {
        val department = repoKey("work.department");
        try (val watch = new Watch(department, department)) {
            watch.observation.unsubscribe(department);
            repository.publish(department, Value.of("HR"));
            watch.observation.unsubscribe(department);
            repository.publish(department, Value.of("IT"));
            assertThat(watch.values(department)).containsExactly(List.of(Value.of("HR")));
        }
    }

    @Test
    @DisplayName("a transaction spanning tenants leaves both tenants and their listeners untouched")
    void whenATransactionSpansTenantsThenNoAssignmentTakesEffect() {
        val first   = repoKey("work.department");
        val other   = new RepositoryKey(null, "work.clearance", List.of(), "other");
        val changes = List.<AttributeAssignment>of(new BoundValue(first, Value.of("IT"), null),
                new BoundValue(other, Value.of(5), null));
        try (val watch = new Watch(first)) {
            assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() -> repository.publish(changes));
            assertThat(watch.observation.subscribe(first))
                    .isEqualTo(new SubscribedBinding(0, new BindingStatus.Unbound()));
            assertThat(watch.updates).isEmpty();
        }
    }

    @Test
    @DisplayName("renewing the same value cancels its former expiry without extending another binding")
    void whenEqualValueIsReboundThenOnlyItsCurrentLifetimeApplies() {
        val renewed = repoKey("work.renewed");
        val expires = repoKey("work.expires");
        val value   = Value.of("active");
        try (val watch = new Watch(renewed, expires)) {
            repository.publish(renewed, value, Duration.ofMillis(80));
            repository.publish(List.of(new BoundValue(renewed, value, null),
                    new BoundValue(expires, value, Duration.ofMillis(160))));
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .until(() -> new BindingStatus.Unbound().equals(watch.updates.getLast().changed().get(expires)));
            assertThat(watch.observation.subscribe(renewed).status().value()).isEqualTo(value);
            assertThat(watch.values(renewed)).doesNotContain(List.of(Value.UNDEFINED));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("bindings of one transaction with the same time to live end together in one update")
    void whenBindingsOfOneTransactionHaveTheSameTimeToLiveThenTheyEndTogether() {
        // A grant and its restriction are published together for a limited time. If the restriction ended a moment
        // before the grant, a policy would see a grant without a restriction, which nobody ever published.
        val given      = repoKey("grant.given");
        val restricted = repoKey("grant.restricted");
        val timeToLive = Duration.ofMillis(50);
        try (val watch = new Watch(given, restricted)) {
            repository.publish(List.of(new BoundValue(given, Value.TRUE, timeToLive),
                    new BoundValue(restricted, Value.TRUE, timeToLive)));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(watch.updates).hasSize(2));
            assertThat(watch.values(given, restricted)).containsExactly(List.of(Value.TRUE, Value.TRUE),
                    List.of(Value.UNDEFINED, Value.UNDEFINED));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("a key that is bound anew leaves the bindings it would have ended with")
    void whenAKeyIsBoundAnewThenItLeavesTheBindingsItWouldHaveEndedWith() {
        val given      = repoKey("grant.given");
        val restricted = repoKey("grant.restricted");
        val timeToLive = Duration.ofMillis(100);
        try (val watch = new Watch(given, restricted)) {
            repository.publish(List.of(new BoundValue(given, Value.TRUE, timeToLive),
                    new BoundValue(restricted, Value.TRUE, timeToLive)));
            repository.publish(restricted, Value.of("for good"));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(watch.updates).hasSize(3));
            assertThat(watch.updates.getLast().changed()).containsOnlyKeys(given).containsEntry(given,
                    new BindingStatus.Unbound());
            assertThat(watch.observation.subscribe(restricted).status().value()).isEqualTo(Value.of("for good"));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("an observer of an expiry in one tenant cannot extend another tenant's grant")
    void whenAnExpiryObserverIsBlockedThenAnotherTenantExpiresAndIsNotified() throws Exception {
        val first      = repoKey("access.grant");
        val second     = new RepositoryKey(null, "access.grant", List.of(), "other");
        val entered    = new CompletableFuture<Void>();
        val release    = new CompletableFuture<Void>();
        val expired    = new CompletableFuture<Void>();
        val timeToLive = Duration.ofMillis(20);
        try (val slow = new SeenThenGone(first, entered, release); val fastSeen = new SeenThenGone(second, expired)) {
            repository.publish(first, Value.TRUE, timeToLive);
            entered.get(2, TimeUnit.SECONDS);
            repository.publish(second, Value.TRUE, timeToLive);
            assertThat(expired).succeedsWithin(Duration.ofSeconds(2));
            assertThat(fastSeen.observation.subscribe(second).status()).isEqualTo(new BindingStatus.Unbound());
        } finally {
            release.complete(null);
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("a key whose time to live has passed is read as unbound when it is subscribed, also before its end has been carried out, and its end is told")
    void whenTheTimeToLiveHasPassedThenASubscriptionReadsTheKeyAsUnbound() throws Exception {
        val key        = repoKey("access.grant");
        val timeToLive = Duration.ofMillis(20);
        val release    = new CountDownLatch(1);
        // The repository ends bindings on one thread. While it is busy, no end is carried out.
        val busy = expiryScheduler().submit(() -> {
            release.await();
            return null;
        });
        try (val watch = new Watch(key)) {
            repository.publish(key, Value.TRUE, timeToLive);
            Thread.sleep(timeToLive.multipliedBy(5));
            val subscribed = repository.subscribe(key);
            assertThat(subscribed.status()).isEqualTo(new BindingStatus.Unbound());
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(
                    () -> assertThat(watch.values(key)).containsExactly(List.of(Value.TRUE), List.of(Value.UNDEFINED)));
            assertThat(watch.updates.getLast().sequence()).isEqualTo(subscribed.sequence());
        } finally {
            release.countDown();
            busy.get(2, TimeUnit.SECONDS);
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("a subscription after two times to live have passed ends the earlier binding before the later one")
    void whenTwoTimesToLiveHavePassedThenASubscriptionEndsTheEarlierBindingFirst() throws Exception {
        // A grant that ends before its restriction must never be seen alive while the restriction is already gone.
        val given      = repoKey("grant.given");
        val restricted = repoKey("grant.restricted");
        val release    = new CountDownLatch(1);
        // The repository ends bindings on one thread. While it is busy, no end is carried out.
        val busy = expiryScheduler().submit(() -> {
            release.await();
            return null;
        });
        try (val watch = new Watch(given, restricted)) {
            repository.publish(List.of(new BoundValue(given, Value.TRUE, Duration.ofMillis(20)),
                    new BoundValue(restricted, Value.TRUE, Duration.ofMillis(40))));
            Thread.sleep(200);
            assertThat(repository.subscribe(restricted).status()).isEqualTo(new BindingStatus.Unbound());
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(watch.updates).hasSizeGreaterThanOrEqualTo(3));
            val inSequence = watch.updates.stream().sorted(Comparator.comparingLong(RepositoryUpdate::sequence))
                    .map(update -> update.changed().keySet()).toList();
            assertThat(inSequence).containsExactly(Set.of(given, restricted), Set.of(given), Set.of(restricted));
        } finally {
            release.countDown();
            busy.get(2, TimeUnit.SECONDS);
        }
    }

    private ScheduledExecutorService expiryScheduler() throws ReflectiveOperationException {
        val type = InMemoryAttributeRepository.class;
        return (ScheduledExecutorService) privateLookupIn(type, lookup())
                .findVarHandle(type, "scheduler", ScheduledExecutorService.class).get(repository);
    }

    /** Observes one key and completes when the key was bound and then lost its binding. */
    private final class SeenThenGone implements AutoCloseable {
        final Listening          observation;
        private volatile boolean bound;

        SeenThenGone(RepositoryKey key, CompletableFuture<Void> gone) {
            this(key, gone, CompletableFuture.completedFuture(null));
        }

        /** After it has completed {@code gone}, the observer stays blocked until {@code release} completes. */
        SeenThenGone(RepositoryKey key, CompletableFuture<Void> gone, CompletableFuture<Void> release) {
            observation = new Listening(repository, update -> {
                val status = update.changed().get(key);
                if (status instanceof BindingStatus.Bound) {
                    bound = true;
                } else if (status instanceof BindingStatus.Unbound && bound) {
                    gone.complete(null);
                    release.join();
                }
            });
            observation.subscribe(key);
        }

        @Override
        public void close() {
            observation.close();
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("a listener that is still busy with the end of one binding is told the later ends all the same")
    void whenTheListenerIsBlockedInAnExpiryThenItIsStillToldTheLaterExpiries() throws Exception {
        val key          = repoKey("access.grant");
        val entered      = new CompletableFuture<Void>();
        val release      = new CompletableFuture<Void>();
        val fastExpiries = new LinkedBlockingQueue<RepositoryUpdate>();
        val unbound      = new BindingStatus.Unbound();
        // The one that goes on is told first, so that the one that blocks does not keep an update from it.
        val fast = new Listening(repository, update -> {
                     if (unbound.equals(update.changed().get(key))) {
                         fastExpiries.add(update);
                     }
                 });
        val slow = new Listening(repository, update -> {
                     if (unbound.equals(update.changed().get(key)) && entered.complete(null)) {
                         release.join();
                     }
                 });
        try (slow; fast) {
            slow.subscribe(key);
            fast.subscribe(key);
            val timeToLive = Duration.ofMillis(20);
            repository.publish(key, Value.TRUE, timeToLive);
            entered.get(2, TimeUnit.SECONDS);
            assertThat(fastExpiries.poll(2, TimeUnit.SECONDS)).isNotNull();
            for (int renewal = 0; renewal < 3; renewal++) {
                repository.publish(key, Value.TRUE, timeToLive);
                assertThat(fastExpiries.poll(2, TimeUnit.SECONDS)).isNotNull();
            }
        } finally {
            release.complete(null);
        }
    }

    @Nested
    @DisplayName("when no entry exists")
    class WhenNoEntryExists {

        @Test
        @DisplayName("then observe notifies the observer synchronously with UNDEFINED")
        void thenObserveNotifiesSynchronouslyWithUndefined() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                assertThat(recorder.values).containsExactly(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("when a value is published before observe")
    class WhenValuePublishedBeforeObserve {

        @Test
        @DisplayName("then observe notifies the observer synchronously with the published value")
        void thenObserveNotifiesSynchronouslyWithThePublishedValue() {
            repository.publish(repoKey("env.x"), Value.of("hello"));

            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                assertThat(recorder.values).containsExactly(Value.of("hello"));
            }
        }
    }

    @Nested
    @DisplayName("when publish happens after observe")
    class WhenPublishHappensAfterObserve {

        @Test
        @DisplayName("then the observer is notified of the new value")
        void thenTheObserverIsNotifiedOfTheNewValue() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.publish(repoKey("env.x"), Value.of("v1"));
                assertThat(recorder.values).containsExactly(Value.UNDEFINED, Value.of("v1"));
            }
        }

        @Test
        @DisplayName("then re-publish notifies again with the updated value")
        void thenRePublishNotifiesAgainWithTheUpdatedValue() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.publish(repoKey("env.x"), Value.of("v1"));
                repository.publish(repoKey("env.x"), Value.of("v2"));
                assertThat(recorder.values).containsExactly(Value.UNDEFINED, Value.of("v1"), Value.of("v2"));
            }
        }
    }

    @Nested
    @DisplayName("when an entry is removed")
    class WhenAnEntryIsRemoved {

        @Test
        @DisplayName("then the observer is notified of UNDEFINED")
        void thenTheObserverIsNotifiedOfUndefined() {
            repository.publish(repoKey("env.x"), Value.of("v1"));
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.remove(repoKey("env.x"));
                assertThat(recorder.values).containsExactly(Value.of("v1"), Value.UNDEFINED);
            }
        }

        @Test
        @DisplayName("then removing a key with no entry is a no-op")
        void thenRemovingAKeyWithNoEntryIsANoop() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.remove(repoKey("env.x"));
                assertThat(recorder.values).containsExactly(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("when an entry has a time to live")
    class WhenAnEntryHasATimeToLive {

        @Test
        @DisplayName("then the entry expires and the observer sees UNDEFINED")
        void thenTheEntryExpiresAndTheObserverSeesUndefined() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.publish(repoKey("env.x"), Value.of("v1"), Duration.ofMillis(100));
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.values).endsWith(Value.UNDEFINED));
            }
        }

        @Test
        @DisplayName("then republish without a time to live cancels the prior expiry")
        void thenRepublishWithoutTimeToLiveCancelsThePriorExpiry() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.publish(repoKey("env.x"), Value.of("v1"), Duration.ofMillis(100));
                repository.publish(repoKey("env.x"), Value.of("v2"));

                Awaitility.await().pollDelay(Duration.ofMillis(500)).until(() -> true);
                assertThat(recorder.values).endsWith(Value.of("v2"));
            }
        }

        @Test
        @DisplayName("then explicit remove cancels a pending expiry")
        void thenExplicitRemoveCancelsAPendingExpiry() {
            val recorder = new Recorder();
            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                repository.publish(repoKey("env.x"), Value.of("v1"), Duration.ofMinutes(10));
                repository.remove(repoKey("env.x"));
                assertThat(recorder.values).endsWith(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("when multiple observers track keys")
    class WhenMultipleObserversTrackKeys {

        @Test
        @DisplayName("then a publish notifies only the observers of that key")
        void thenAPublishNotifiesOnlyTheObserversOfThatKey() {
            val rcdrX = new Recorder();
            val rcdrY = new Recorder();
            try (val sx = observe(repository, invocation("env.x"), rcdrX);
                    val sy = observe(repository, invocation("env.y"), rcdrY)) {
                repository.publish(repoKey("env.x"), Value.of("only-x"));
                assertThat(rcdrX.values).containsExactly(Value.UNDEFINED, Value.of("only-x"));
                assertThat(rcdrY.values).containsExactly(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("when an observer is closed")
    class WhenAnObserverIsClosed {

        @Test
        @DisplayName("then no observer is notified on subsequent publishes")
        void thenNoObserverIsNotifiedOnSubsequentPublishes() {
            val recorder = new Recorder();
            val handle   = observe(repository, invocation("env.x"), recorder);
            val before   = recorder.values.size();

            handle.close();
            repository.publish(repoKey("env.x"), Value.of("v1"));

            assertThat(recorder.values).hasSize(before);
        }

        @Test
        @DisplayName("then close is idempotent")
        void thenCloseIsIdempotent() {
            val handle = observe(repository, invocation("env.x"), new Recorder());
            handle.close();
            handle.close();
        }
    }

    @Nested
    @DisplayName("when the repository is closed")
    class WhenTheRepositoryIsClosed {

        @Test
        @DisplayName("then the listener is told that the bindings are unavailable, with the next number")
        void thenTheListenerIsToldThatTheBindingsAreUnavailable() {
            val key = repoKey("env.x");
            try (val watch = new Watch(key)) {
                repository.publish(key, Value.of("v1"));
                repository.close();
                assertThat(watch.updates).last().satisfies(update -> {
                    assertThat(update.unavailable()).isNotNull();
                    assertThat(update.sequence()).isEqualTo(2L);
                });
            }
        }

        @Test
        @DisplayName("then a second listener is refused, because a repository has one")
        void whenAListenerIsRegisteredThenASecondOneIsRefused() {
            try (val fresh = new InMemoryAttributeRepository()) {
                fresh.registerListener(update -> {});
                assertThatThrownBy(() -> fresh.registerListener(update -> {})).isInstanceOf(IllegalStateException.class)
                        .hasMessage(InMemoryAttributeRepository.ERROR_LISTENER_ALREADY_REGISTERED);
            }
        }

        @Test
        @DisplayName("then subsequent publishes are silently ignored")
        void thenSubsequentPublishesAreSilentlyIgnored() {
            val recorder  = new Recorder();
            val listening = observe(repository, invocation("env.x"), recorder);
            repository.close();
            val atClose = List.copyOf(recorder.values);
            repository.publish(repoKey("env.x"), Value.of("v1"));

            assertThat(recorder.values).containsExactlyElementsOf(atClose);
            assertThat(atClose.getLast()).isInstanceOf(ErrorValue.class);
            listening.close();
        }

        @Test
        @DisplayName("then close is idempotent")
        void thenCloseIsIdempotent() {
            repository.close();
            assertThatCode(repository::close).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("then observe after close yields a one-shot ErrorValue and is never notified again")
        void thenObserveAfterCloseYieldsErrorValue() {
            repository.close();
            val recorder = new Recorder();

            try (val ignored = observe(repository, invocation("env.x"), recorder)) {
                assertThat(recorder.values).singleElement().isInstanceOf(ErrorValue.class);
            }
        }
    }

    @Nested
    @DisplayName("when a slow observer is in flight on one key")
    class WhenSlowObserverInFlight {

        @Test
        @Timeout(5)
        @DisplayName("then an expiry on an unrelated key notifies its own observer concurrently "
                + "rather than queuing behind the slow observer")
        void thenExpiryOnUnrelatedKeyIsDeliveredWhileSlowObserverStillRunning() throws Exception {
            val             slowEntered       = new java.util.concurrent.CountDownLatch(1);
            val             expiryObserved    = new java.util.concurrent.CountDownLatch(1);
            val             unblockSlow       = new java.util.concurrent.CountDownLatch(1);
            Consumer<Value> slowObserver      = value -> {
                                                  // The synchronous initial UNDEFINED delivery happens on the
                                                  // main thread inside observe(...). Blocking on it would park the
                                                  // main thread, so the concurrent scenario could never be set up.
                                                  // Only the real "trigger" value, delivered from the separate
                                                  // virtual thread below, parks the slow observer.
                                                  if (Value.UNDEFINED.equals(value)) {
                                                      return;
                                                  }
                                                  slowEntered.countDown();
                                                  try {
                                                      unblockSlow.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                                  } catch (InterruptedException e) {
                                                      Thread.currentThread().interrupt();
                                                  }
                                              };
            val             expiringValueSeen = new java.util.concurrent.atomic.AtomicBoolean(false);
            Consumer<Value> fastObserver      = value -> {
                                                  if (!Value.UNDEFINED.equals(value)) {
                                                      // The published value precedes the expiry UNDEFINED.
                                                      expiringValueSeen.set(true);
                                                  } else if (expiringValueSeen.get()) {
                                                      // Only the expiry UNDEFINED (after the published value)
                                                      // counts, not the initial registration UNDEFINED.
                                                      expiryObserved.countDown();
                                                  }
                                              };

            try (val ignored1 = observe(repository, invocation("env.slow"), slowObserver);
                    val ignored2 = observe(repository, invocation("env.ttl"), fastObserver)) {

                // Drive the slow observer from a separate thread so the main
                // thread retains control to publish to the unrelated key.
                Thread.startVirtualThread(() -> repository.publish(repoKey("env.slow"), Value.of("trigger")));

                assertThat(slowEntered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                        .as("slow observer must be entered before we test the expiry on unrelated key").isTrue();

                // Publish to the unrelated key with a short time to live. Expiry is delivered
                // independently. The slow observer is still parked
                // in its accept(...) call right now.
                repository.publish(repoKey("env.ttl"), Value.of("with-ttl"), Duration.ofMillis(50));

                // The expiry must reach the fast observer regardless of the
                // in-flight call of the slow observer.
                assertThat(expiryObserved.await(2, java.util.concurrent.TimeUnit.SECONDS))
                        .as("The expiry of env.ttl must be delivered while the observer of env.slow is still running")
                        .isTrue();

                unblockSlow.countDown();
            }
        }
    }

    @Nested
    @DisplayName("when input is invalid")
    class WhenInputIsInvalid {

        @Test
        @DisplayName("then a zero time to live is rejected")
        void thenAZeroTimeToLiveIsRejected() {
            val key   = repoKey("env.x");
            val value = Value.of("v");
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .isThrownBy(() -> repository.publish(key, value, Duration.ZERO))
                    .withMessage(AttributeAssignment.BoundValue.ERROR_TIME_TO_LIVE_NOT_POSITIVE);
        }

        @Test
        @DisplayName("then a negative time to live is rejected")
        void thenANegativeTimeToLiveIsRejected() {
            val key      = repoKey("env.x");
            val value    = Value.of("v");
            val negative = Duration.ofMillis(-1);
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .isThrownBy(() -> repository.publish(key, value, negative))
                    .withMessage(AttributeAssignment.BoundValue.ERROR_TIME_TO_LIVE_NOT_POSITIVE);
        }
    }

}
