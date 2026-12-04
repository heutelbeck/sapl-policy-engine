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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.RepositoryUpdateListener;
import io.sapl.attributes.broker.repository.AttributeAssignment;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.BindingStatus;
import io.sapl.attributes.broker.repository.RepositoryBinding;
import io.sapl.attributes.broker.repository.RepositoryUpdate;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import lombok.val;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.AbstractList;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PolicyInformationPointAttributeBroker")
class PolicyInformationPointAttributeBrokerTests {

    private PolicyInformationPointAttributeBroker broker;

    @BeforeEach
    void setUp() {
        ControllablePip.reset();
        broker = new PolicyInformationPointAttributeBroker();
    }

    @AfterEach
    void tearDown() {
        broker.close();
    }

    private static AttributeFinderInvocation envInvocation(String fqn) {
        return envInvocation(fqn, false, List.of());
    }

    private static AttributeFinderInvocation envInvocation(String fqn, boolean fresh) {
        return envInvocation(fqn, fresh, List.of());
    }

    private static AttributeFinderInvocation envInvocation(String fqn, boolean fresh, List<Value> arguments) {
        return new AttributeFinderInvocation("test-pdp", fqn, arguments,
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100),
                        Duration.ZERO, 0L, fresh),
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }

    /**
     * The invocation of {@code ctrl.latest} with a secret of the PDP and a secret of
     * the authorization subscription, as a PIP is handed them.
     */
    private static AttributeFinderInvocation invocationWithSecrets(String pdpSecret, String subscriptionSecret) {
        return new AttributeFinderInvocation("test-pdp", "ctrl.latest", List.of(),
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100),
                        Duration.ZERO, 0L, false),
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.ofObject(Map.of("api key", Value.of(pdpSecret))),
                        Value.ofObject(Map.of("token", Value.of(subscriptionSecret)))));
    }

    private static class Recorder {
        final List<Map<AttributeFinderInvocation, AttributeBinding>> notifications = new CopyOnWriteArrayList<>();
        private final Set<AttributeFinderInvocation>                 attributeDependencies;

        Recorder(Set<AttributeFinderInvocation> attributeDependencies) {
            this.attributeDependencies = attributeDependencies;
        }

        AttributeBindingsListener asListener() {
            return bindings -> {
                notifications.add(bindings);
                return attributeDependencies;
            };
        }
    }

    private static Value valueFor(AttributeFinderInvocation invocation, Recorder r, int notificationIndex) {
        return r.notifications.get(notificationIndex).get(invocation).value();
    }

    private static void simulateSlowListener(long millis) {
        try {
            // No state to await: concurrent notifications only coincide if each listener holds
            // for a real interval.
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("a transfer becomes visible to an active evaluation and a new subscriber in one step")
    void whenEmployeeTransfersThenEveryEvaluationSeesACommittedPair() {
        val department            = envInvocation("work.department");
        val clearance             = envInvocation("work.clearance");
        val departmentKey         = RepositoryKey.fromInvocation(department);
        val clearanceKey          = RepositoryKey.fromInvocation(clearance);
        val freshClearance        = envInvocation("work.clearance", true);
        val attributeDependencies = Set.of(department, clearance, freshClearance);
        val recorder              = new Recorder(attributeDependencies);
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(List.of(new BoundValue(departmentKey, Value.of("HR"), null),
                    new BoundValue(clearanceKey, Value.of(5), null)));
            try (val existingSubscription = scoped.open("existing", attributeDependencies, recorder.asListener())) {
                repository.publish(List.of(new BoundValue(departmentKey, Value.of("IT"), null),
                        new BoundValue(clearanceKey, Value.of(1), null)));
                try (val joined = scoped.open("new", attributeDependencies, recorder.asListener())) {
                    assertThat(recorder.notifications)
                            .allSatisfy(notification -> assertThat(notification.get(freshClearance).value())
                                    .isEqualTo(notification.get(clearance).value()));
                    assertThat(recorder.notifications)
                            .extracting(notification -> List.of(notification.get(department).value(),
                                    notification.get(clearance).value()))
                            .containsExactly(List.of(Value.of("HR"), Value.of(5)), List.of(Value.of("IT"), Value.of(1)),
                                    List.of(Value.of("IT"), Value.of(1)));
                }
            }
        }
    }

    @Test
    @DisplayName("an independent PIP notification and a new subscriber during a transfer see the same committed employee")
    void whenTransferIsBeingPreparedThenIndependentSubscribersSeeACompleteState() throws Exception {
        val department            = envInvocation("work.department");
        val clearance             = envInvocation("work.clearance");
        val trigger               = envInvocation("ctrl.latest");
        val departmentKey         = RepositoryKey.fromInvocation(department);
        val clearanceKey          = RepositoryKey.fromInvocation(clearance);
        val attributeDependencies = Set.of(department, clearance, trigger);
        val existing              = new Recorder(attributeDependencies);
        val joining               = new Recorder(attributeDependencies);
        val preparing             = new CountDownLatch(1);
        val proceed               = new CountDownLatch(1);
        val newValues             = List.<AttributeAssignment>of(new BoundValue(departmentKey, Value.of("IT"), null),
                new BoundValue(clearanceKey, Value.of(1), null));
        val transfer              = new AbstractList<AttributeAssignment>() {
                                      @Override
                                      public int size() {
                                          return newValues.size();
                                      }

                                      @Override
                                      public AttributeAssignment get(int index) {
                                          if (index == 1) {
                                              preparing.countDown();
                                              try {
                                                  if (!proceed.await(5, TimeUnit.SECONDS)) {
                                                      throw new IllegalStateException("Transfer timed out");
                                                  }
                                              } catch (InterruptedException e) {
                                                  Thread.currentThread().interrupt();
                                                  throw new IllegalStateException(e);
                                              }
                                          }
                                          return newValues.get(index);
                                      }
                                  };
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            scoped.load(new ControllablePip());
            repository.publish(List.of(new BoundValue(departmentKey, Value.of("HR"), null),
                    new BoundValue(clearanceKey, Value.of(5), null)));
            try (val existingSubscription = scoped.open("active", attributeDependencies, existing.asListener())) {
                ControllablePip.awaitOpened(1);
                ControllablePip.emitToAll(Value.of("before"));
                Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !existing.notifications.isEmpty());
                val writing = CompletableFuture.runAsync(() -> repository.publish(transfer));
                try {
                    assertThat(preparing.await(2, TimeUnit.SECONDS)).isTrue();
                    ControllablePip.emitToAll(Value.of("during"));
                    Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> existing.notifications.stream()
                            .anyMatch(notification -> Value.of("during").equals(notification.get(trigger).value())));
                    try (val joined = scoped.open("joining", attributeDependencies, joining.asListener())) {
                        proceed.countDown();
                        writing.get(2, TimeUnit.SECONDS);
                        val before = List.<Value>of(Value.of("HR"), Value.of(5));
                        val after  = List.<Value>of(Value.of("IT"), Value.of(1));
                        assertThat(existing.notifications).extracting(notification -> List
                                .of(notification.get(department).value(), notification.get(clearance).value()))
                                .containsExactly(before, before, after);
                        assertThat(joining.notifications).extracting(notification -> List
                                .of(notification.get(department).value(), notification.get(clearance).value()))
                                .containsExactly(before, after);
                    }
                } finally {
                    proceed.countDown();
                }
            }
        }
    }

    @Test
    @DisplayName("losing a repository invalidates active bindings and later opens on an existing repository observation")
    void whenSourceClosesThenExistingAndNewSubscribersSeeSourceFailure() {
        val existing         = envInvocation("work.department");
        val later            = envInvocation("work.clearance");
        val existingRecorder = new Recorder(Set.of(existing));
        val newRecorder      = new Recorder(Set.of(later));
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(List.of(new BoundValue(RepositoryKey.fromInvocation(existing), Value.of("IT"), null),
                    new BoundValue(RepositoryKey.fromInvocation(later), Value.of(5), null)));
            try (val existingSubscription = scoped.open("existing", Set.of(existing), existingRecorder.asListener())) {
                repository.close();
                try (val joined = scoped.open("joined", Set.of(later), newRecorder.asListener())) {
                    assertThat(existingRecorder.notifications.getLast().get(existing).value())
                            .isInstanceOf(ErrorValue.class);
                    assertThat(newRecorder.notifications.getLast().get(later).value()).isInstanceOf(ErrorValue.class);
                }
            }
        }
    }

    @Test
    @DisplayName("a slow decision does not delay another employee's revocation or a new subscriber of that employee")
    void whenOneEvaluatorIsBlockedThenAnotherSubscribersRevocationIsImmediatelyVisible() throws Exception {
        val first     = envInvocation("work.first");
        val second    = envInvocation("work.second");
        val firstKey  = RepositoryKey.fromInvocation(first);
        val secondKey = RepositoryKey.fromInvocation(second);
        val blocked   = new CountDownLatch(1);
        val release   = new CountDownLatch(1);
        val current   = new Recorder(Set.of(second));
        val joined    = new Recorder(Set.of(second));
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(secondKey, Value.TRUE);
            try (val slow = scoped.open("slow", Set.of(first), bindings -> {
                if (Value.TRUE.equals(bindings.get(first).value())) {
                    blocked.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Waiting for revocation timed out");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                return Set.of(first);
            }); val following = scoped.open("live", Set.of(second), current.asListener())) {
                val publishing = CompletableFuture.runAsync(() -> repository.publish(firstKey, Value.TRUE));
                try {
                    assertThat(blocked.await(2, TimeUnit.SECONDS)).isTrue();
                    repository.publish(secondKey, Value.FALSE);
                    try (val warm = scoped.open("warm", Set.of(second), joined.asListener())) {
                        assertThat(current.notifications.getLast().get(second).value()).isEqualTo(Value.FALSE);
                        assertThat(joined.notifications.getLast().get(second).value()).isEqualTo(Value.FALSE);
                    }
                } finally {
                    release.countDown();
                }
                publishing.get(2, TimeUnit.SECONDS);
            }
        }
    }

    @Nested
    @DisplayName("Complete source state delivery")
    class SourceStateDelivery {

        private final AttributeFinderInvocation department    = envInvocation("work.department");
        private final RepositoryKey             departmentKey = RepositoryKey.fromInvocation(department);
        private final RepositoryKey             clearanceKey  = RepositoryKey
                .fromInvocation(envInvocation("work.clearance"));

        @Test
        @DisplayName("a blocked expiry notification leaves the repository free to tell a second expiry")
        void whenAnExpiryNotificationIsBlockedThenAnotherSubscriberIsStillToldItsExpiry() throws Exception {
            val clearance  = envInvocation("work.clearance");
            val entered    = new CompletableFuture<Void>();
            val release    = new CompletableFuture<Void>();
            val expired    = new CompletableFuture<Void>();
            val joined     = new CompletableFuture<Value>();
            val timeToLive = Duration.ofMillis(20);
            try (val repository = new InMemoryAttributeRepository();
                    val scoped = new PolicyInformationPointAttributeBroker(repository)) {
                repository.publish(List.of(new BoundValue(departmentKey, Value.TRUE, null),
                        new BoundValue(clearanceKey, Value.TRUE, null)));
                try (val slow = scoped.open("department", Set.of(department), inputs -> {
                    if (Value.UNDEFINED.equals(inputs.get(department).value())) {
                        entered.complete(null);
                        release.join();
                    }
                    return Set.of(department);
                }); val live = scoped.open("clearance", Set.of(clearance), inputs -> {
                    if (Value.UNDEFINED.equals(inputs.get(clearance).value())) {
                        expired.complete(null);
                    }
                    return Set.of(clearance);
                })) {
                    try {
                        // Keep the ordinary publisher from racing the first expiry for the same idle subscription.
                        val schedulerField = privateLookupIn(InMemoryAttributeRepository.class, lookup()).findVarHandle(
                                InMemoryAttributeRepository.class, "scheduler", ScheduledExecutorService.class);
                        val scheduler      = (ScheduledExecutorService) schedulerField.get(repository);
                        val published      = new CompletableFuture<Void>();
                        scheduler.execute(published::join);
                        try {
                            repository.publish(departmentKey, Value.TRUE, timeToLive);
                        } finally {
                            published.complete(null);
                        }
                        entered.get(5, TimeUnit.SECONDS);
                        repository.publish(clearanceKey, Value.TRUE, timeToLive);
                        assertThat(expired).as("live clearance subscriber after confirmed repository expiry")
                                .succeedsWithin(Duration.ofSeconds(5));
                        try (val later = scoped.open("joined", Set.of(clearance), inputs -> {
                            joined.complete(inputs.get(clearance).value());
                            return Set.of(clearance);
                        })) {
                            assertThat(joined.get(5, TimeUnit.SECONDS)).isEqualTo(Value.UNDEFINED);
                        }
                        assertThat(CompletableFuture.runAsync(slow::close))
                                .as("cancellation while the expiry listener is still blocked")
                                .succeedsWithin(Duration.ofSeconds(5));
                    } finally {
                        release.complete(null);
                    }
                }
            }
        }

        private Map<RepositoryKey, RepositoryBinding> baseline() {
            return Map.of(departmentKey, new RepositoryBinding(0, Value.of("HR")), clearanceKey,
                    new RepositoryBinding(0, Value.of(5)));
        }

        private RepositoryUpdate departmentUpdate(long sequence, String value) {
            return new RepositoryUpdate(sequence,
                    Map.of(departmentKey, new BindingStatus.Bound(new RepositoryBinding(sequence, Value.of(value)))),
                    null);
        }

        @Test
        @DisplayName("an update that arrives before the one before it waits for it, so a delayed earlier update cannot undo a later one")
        void whenAnUpdateArrivesBeforeItsPredecessorThenBothAreAppliedInTheOrderOfTheirNumbers() {
            val source   = new ManualSource(baseline());
            val recorder = new Recorder(Set.of(department));
            try (val scoped = new PolicyInformationPointAttributeBroker(source);
                    val ignored = scoped.open("department", Set.of(department), recorder.asListener())) {
                source.deliver(departmentUpdate(2, "legal"));
                assertThat(recorder.notifications).extracting(notification -> notification.get(department).value())
                        .containsExactly(Value.of("HR"));
                source.deliver(departmentUpdate(1, "IT"));
                assertThat(recorder.notifications).extracting(notification -> notification.get(department).value())
                        .containsExactly(Value.of("HR"), Value.of("legal"));
            }
        }

        @Test
        @DisplayName("a key that is subscribed while an update is under way holds only once that update is applied")
        void whenAKeyIsSubscribedWhileAnUpdateIsUnderWayThenItsBindingWaitsForThatUpdate() {
            // A policy can discover that it needs the clearance while a transaction that changed the
            // department and the clearance is still on its way to the broker. It must never see the new
            // clearance beside the old department: the two never were bound together.
            val source    = new ManualSource(baseline());
            val clearance = envInvocation("work.clearance");
            val both      = Set.of(department, clearance);
            val recorder  = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            source.answers.put(clearanceKey,
                    new SubscribedBinding(2, new BindingStatus.Bound(new RepositoryBinding(2, Value.of(1)))));
            try (val scoped = new PolicyInformationPointAttributeBroker(source);
                    val ignored = scoped.open("lazy", Set.of(department), bindings -> {
                        recorder.add(bindings);
                        return Value.of("HR").equals(bindings.get(department).value()) ? Set.of(department) : both;
                    })) {
                source.deliver(departmentUpdate(1, "IT"));
                Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> source.subscribed.contains(clearanceKey));
                assertThat(recorder).noneSatisfy(bindings -> assertThat(bindings).containsKey(clearance));
                source.deliver(departmentUpdate(2, "legal"));
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder).last().satisfies(bindings -> {
                            assertThat(bindings.get(department).value()).isEqualTo(Value.of("legal"));
                            assertThat(bindings.get(clearance).value()).isEqualTo(Value.of(1));
                        }));
                assertThat(recorder).filteredOn(bindings -> bindings.containsKey(clearance)).allSatisfy(
                        bindings -> assertThat(bindings.get(department).value()).isEqualTo(Value.of("legal")));
            }
        }

        @Test
        @DisplayName("a repository that cannot tell its bindings is an error value until it tells them again")
        void whenTheRepositoryIsUnavailableThenItsInvocationsAreErrorsUntilItTellsThemAgain() {
            val source   = new ManualSource(baseline());
            val recorder = new Recorder(Set.of(department));
            val lost     = Value.error("The connection is lost.");
            try (val scoped = new PolicyInformationPointAttributeBroker(source);
                    val ignored = scoped.open("department", Set.of(department), recorder.asListener())) {
                source.deliver(new RepositoryUpdate(1, Map.of(), lost));
                source.deliver(departmentUpdate(2, "legal"));
                assertThat(recorder.notifications).extracting(notification -> notification.get(department).value())
                        .containsExactly(Value.of("HR"), lost, Value.of("legal"));
            }
        }

        @Test
        @DisplayName("a queued known-input update survives discovery of a pending attribute dependency")
        void whenAKnownInputChangesDuringDiscoveryThenTheQueuedNotificationUsesAvailableInputs() throws Exception {
            val source    = new ManualSource(baseline());
            val extra     = envInvocation("ctrl.latest");
            val initial   = Set.of(department);
            val expanded  = Set.of(department, extra);
            val maps      = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            val expanding = new CountDownLatch(1);
            val proceed   = new CountDownLatch(1);
            try (val scoped = new PolicyInformationPointAttributeBroker(source)) {
                scoped.load(new ControllablePip());
                try (val ignored = scoped.open("dynamic", initial, bindings -> {
                    maps.add(bindings);
                    if (Value.of("HR").equals(bindings.get(department).value())) {
                        return initial;
                    }
                    expanding.countDown();
                    try {
                        if (!proceed.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Evaluation timed out");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    return expanded;
                })) {
                    val first      = departmentUpdate(1, "IT");
                    val second     = departmentUpdate(2, "legal");
                    val evaluating = CompletableFuture.runAsync(() -> source.deliver(first));
                    try {
                        assertThat(expanding.await(2, TimeUnit.SECONDS)).isTrue();
                        source.deliver(second);
                    } finally {
                        proceed.countDown();
                    }
                    evaluating.get(2, TimeUnit.SECONDS);
                    // The queued update can finish before the newly discovered listener connects.
                    Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !ControllablePip.STREAMS.isEmpty());
                    ControllablePip.emitToAll(Value.of("ready"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .until(() -> maps.stream().anyMatch(notification -> notification.containsKey(extra)));
                    assertThat(maps).extracting(Map::keySet).containsExactly(initial, initial, initial, expanded);
                    assertThat(maps.get(2)).containsOnlyKeys(department);
                    assertThat(maps.get(2).get(department).value()).isEqualTo(Value.of("legal"));
                    assertThat(maps.getLast().get(department).value()).isEqualTo(Value.of("legal"));
                } finally {
                    proceed.countDown();
                }
            }
        }
    }

    /**
     * Lets the test choose what subscribing a key tells and the order of the
     * updates, and tell an update through an observation that is closed.
     */
    private static final class ManualSource implements AttributeRepository {

        private final Map<RepositoryKey, RepositoryBinding> initial;
        // What subscribing a key tells instead of its initial binding.
        final Map<RepositoryKey, SubscribedBinding> answers    = new ConcurrentHashMap<>();
        final Set<RepositoryKey>                    subscribed = ConcurrentHashMap.newKeySet();
        private RepositoryUpdateListener            receiver;

        ManualSource(Map<RepositoryKey, RepositoryBinding> initial) {
            this.initial = initial;
        }

        @Override
        public void registerListener(RepositoryUpdateListener listener) {
            receiver = listener;
        }

        @Override
        public SubscribedBinding subscribe(RepositoryKey key) {
            subscribed.add(key);
            val answer = answers.get(key);
            if (answer != null) {
                return answer;
            }
            val binding = initial.get(key);
            return new SubscribedBinding(0,
                    binding == null ? new BindingStatus.Unbound() : new BindingStatus.Bound(binding));
        }

        @Override
        public void unsubscribe(RepositoryKey key) {
            // The transport may already have an old update in flight.
        }

        void deliver(RepositoryUpdate update) {
            receiver.onRepositoryUpdate(update);
        }

        @Override
        public void publish(List<AttributeAssignment> assignments) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
            // No resources.
        }
    }

    @Nested
    @DisplayName("Catalog: load happy paths")
    class CatalogLoadHappyPaths {

        @Test
        @DisplayName("loads a PIP with a single static method and exposes it via catalog and resolve")
        void whenLoadingStaticOnlyPipThenAvailable() {
            val handle = broker.load(new StaticPip());

            assertThat(handle.pipName()).isEqualTo("static");
            assertThat(handle.isLoaded()).isTrue();
            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("static.greeting"))).isPresent();
        }

        @Test
        @DisplayName("loads a PIP with instance methods bound to the instance")
        void whenLoadingInstancePipThenBound() {
            val handle = broker.load(new InstancePip());

            assertThat(handle.pipName()).isEqualTo("instance");
            assertThat(broker.resolve(envInvocation("instance.identity"))).isPresent();
        }

        @Test
        @DisplayName("loads a PIP mixing static and instance methods on the same class")
        void whenLoadingMixedPipThenBothShapesRegister() {
            broker.load(new MixedPip());

            assertThat(broker.resolve(envInvocation("mixed.staticPart"))).isPresent();
            assertThat(broker.resolve(envInvocation("mixed.instancePart"))).isPresent();
        }

        @Test
        @DisplayName("loading a PIP with no annotated methods returns a handle but registers no specs")
        void whenLoadingPipWithoutAttributesThenHandleButNoSpecs() {
            val handle = broker.load(new EmptyPip());

            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("empty.foo"))).isEmpty();
        }
    }

    @Nested
    @DisplayName("Catalog: failure modes are atomic")
    class CatalogAtomicity {

        @Test
        @DisplayName("instance with no @PolicyInformationPoint annotation throws and leaves catalog unchanged")
        void whenAnnotationMissingThenThrowsAndCatalogUnchanged() {
            broker.load(new StaticPip());
            val before   = broker.catalog();
            val unloaded = new Object();

            assertThatThrownBy(() -> broker.load(unloaded)).isInstanceOf(PipLoadException.class)
                    .hasMessage(PipCatalog.ERROR_ANNOTATION_MISSING.formatted(Object.class.getName()));
            assertThat(broker.catalog()).isEqualTo(before);
        }

        @Test
        @DisplayName("instance with an invalid attribute method signature throws and leaves catalog unchanged")
        void whenInvalidSignatureThenThrowsAndNoPartialRegistration() {
            val before  = broker.catalog();
            val invalid = new InvalidReturnTypePip();

            assertThatThrownBy(() -> broker.load(invalid)).isInstanceOf(PipLoadException.class);
            assertThat(broker.catalog()).isEqualTo(before);
            assertThat(broker.resolve(envInvocation("invalidreturn.good"))).isEmpty();
        }

        @Test
        @DisplayName("collision with already-loaded PIP throws and leaves catalog unchanged")
        void whenCollisionThenThrowsAndExistingHandleIntact() {
            val handleA   = broker.load(new StaticPip());
            val colliding = new CollidingStaticPip();

            assertThatThrownBy(() -> broker.load(colliding)).isInstanceOf(PipLoadException.class);
            assertThat(broker.catalog()).containsExactly(handleA);
            assertThat(handleA.isLoaded()).isTrue();
        }

        static List<Arguments> pipsWithDottedName() {
            return List.of(arguments("with an attribute", new DottedNamePip()),
                    arguments("without attributes", new EmptyDottedNamePip()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("pipsWithDottedName")
        @DisplayName("PIP whose declared name contains a dot is refused and leaves catalog unchanged")
        void whenPipNameContainsDotThenLoadIsRefusedAndCatalogUnchanged(String description, Object pip) {
            val handle = broker.load(new StaticPip());

            assertThatThrownBy(() -> broker.load(pip)).isInstanceOf(PipLoadException.class);
            assertThat(broker.catalog()).containsExactly(handle);
        }

        static List<Arguments> pipsWithKeywordNames() {
            return List.of(arguments("PIP named like a keyword", new KeywordNamePip()),
                    arguments("PIP named like a keyword without attributes", new EmptyKeywordNamePip()),
                    arguments("attribute whose method is named like a keyword", new KeywordMethodPip()),
                    arguments("attribute whose declared name is a keyword", new KeywordAttributeNamePip()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("pipsWithKeywordNames")
        @DisplayName("PIP is refused as a whole if its name or the name of an attribute is a keyword of the language")
        void whenPipOrAttributeIsNamedLikeAKeywordThenLoadIsRefusedAndCatalogUnchanged(String description, Object pip) {
            val handle = broker.load(new StaticPip());

            assertThatThrownBy(() -> broker.load(pip)).isInstanceOf(PipLoadException.class);
            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("keywords.fine"))).isEmpty();
        }

        @Test
        @DisplayName("PIP and attribute named like words the grammar accepts without backticks are loaded")
        void whenNamesAreReservedIdentifiersThenPipIsLoaded() {
            broker.load(new ReservedIdentifierPip());

            assertThat(broker.resolve(envInvocation("priority.first"))).isPresent();
        }

        @Test
        @DisplayName("swap to a PIP whose declared name contains a dot is refused and leaves the original loaded")
        void whenSwappingToPipWithDottedNameThenSwapIsRefusedAndOriginalIntact() {
            val handle = broker.load(new StaticPip());
            val dotted = new DottedNamePip();

            assertThatThrownBy(() -> broker.swap(handle, dotted)).isInstanceOf(PipLoadException.class);
            assertThat(handle.isLoaded()).isTrue();
            assertThat(broker.resolve(envInvocation("static.greeting"))).isPresent();
        }

        @Test
        @DisplayName("a PIP that declares one attribute twice with the same parameter shape is refused and leaves catalog unchanged")
        void whenAPipDeclaresAnAttributeTwiceThenLoadIsRefusedAndCatalogUnchanged() {
            val handle = broker.load(new StaticPip());
            val twice  = new AttributeDeclaredTwicePip();

            assertThatThrownBy(() -> broker.load(twice)).isInstanceOf(PipLoadException.class)
                    .hasMessage(PipCatalog.ERROR_SPEC_DECLARED_TWICE.formatted("twice", "value", "0"));
            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("twice.value"))).isEmpty();
        }

        @Test
        @DisplayName("a PIP whose attribute method narrows the return type of an interface method is loaded with its one attribute")
        void whenAnAttributeMethodNarrowsTheReturnTypeOfAnInterfaceMethodThenThePipIsLoaded() {
            val handle = broker.load(new NarrowingPip());

            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("narrowing.status"))).isPresent();
        }

        @Test
        @DisplayName("a public PIP that inherits its attribute method from a class that is not public is loaded with its one attribute")
        void whenAPublicPipInheritsItsAttributeMethodFromAClassThatIsNotPublicThenThePipIsLoaded() {
            val handle = broker.load(new InheritingPip());

            assertThat(broker.catalog()).containsExactly(handle);
            assertThat(broker.resolve(envInvocation("inheriting.status"))).isPresent();
        }

        @Test
        @DisplayName("partial-good then-collision PIP rolls back fully (first attribute also not registered)")
        void whenSecondAttributeCollidesThenFirstAlsoNotRegistered() {
            broker.load(new StaticPip());
            val partial = new PipWithGoodAttributeAndColliding();

            assertThatThrownBy(() -> broker.load(partial)).isInstanceOf(PipLoadException.class);
            assertThat(broker.resolve(envInvocation("static.newAttribute")))
                    .as("rolled back attribute should be absent").isEmpty();
            assertThat(broker.resolve(envInvocation("static.greeting"))).as("existing PIP unaffected").isPresent();
        }
    }

    @Nested
    @DisplayName("Catalog: unload")
    class CatalogUnload {

        @Test
        @DisplayName("unload removes specs from catalog and marks handle inactive")
        void whenUnloadingThenSpecsRemoved() {
            val handle = broker.load(new StaticPip());
            handle.unload();

            assertThat(handle.isLoaded()).isFalse();
            assertThat(broker.catalog()).isEmpty();
            assertThat(broker.resolve(envInvocation("static.greeting"))).isEmpty();
        }

        @Test
        @DisplayName("unload is idempotent")
        void whenUnloadingTwiceThenNoError() {
            val handle = broker.load(new StaticPip());
            handle.unload();
            handle.unload();

            assertThat(handle.isLoaded()).isFalse();
        }

        @Test
        @DisplayName("after unload, the same name can be loaded again")
        void whenReloadingAfterUnloadThenSucceeds() {
            broker.load(new StaticPip()).unload();

            val handle2 = broker.load(new StaticPip());
            assertThat(handle2.isLoaded()).isTrue();
            assertThat(broker.resolve(envInvocation("static.greeting"))).isPresent();
        }
    }

    @Nested
    @DisplayName("Catalog: resolve match priority")
    class CatalogResolve {

        @Test
        @DisplayName("EXACT match preferred over VARARGS for same arity")
        void whenExactAndVarargsAvailableThenExactWins() {
            broker.load(new ExactPip());
            broker.load(new VarargsPip());

            val resolved = broker.resolve(envInvocation("exactvarargs.foo", false, List.of(Value.of("a"))));
            assertThat(resolved).isPresent();
            assertThat(resolved.get().fullyQualifiedName()).isEqualTo("exactvarargs.foo");
            assertThat(resolved.get().hasVariableNumberOfArguments()).isFalse();
        }

        @Test
        @DisplayName("VARARGS match used when no exact-arity spec exists")
        void whenOnlyVarargsAvailableThenItMatches() {
            broker.load(new VarargsPip());

            val resolved = broker
                    .resolve(envInvocation("exactvarargs.foo", false, List.of(Value.of("a"), Value.of("b"))));
            assertThat(resolved).isPresent();
            assertThat(resolved.get().hasVariableNumberOfArguments()).isTrue();
        }

        @Test
        @DisplayName("an exact spec and a varargs spec for the same attribute coexist: overlapping arity is not a collision")
        void whenExactAndVarargsForSameAttributeThenNoCollisionAtLoad() {
            broker.load(new ExactPip());

            assertThatCode(() -> broker.load(new VarargsPip())).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("no match returns empty")
        void whenNoSpecMatchesThenEmpty() {
            broker.load(new StaticPip());

            assertThat(broker.resolve(envInvocation("static.unknown"))).isEmpty();
        }
    }

    @Nested
    @DisplayName("Catalog: swap")
    class CatalogSwap {

        @Test
        @DisplayName("swap replaces specs and yields a new handle while marking the old one unloaded")
        void whenSwappingThenNewHandleActiveOldInactive() {
            val v1 = broker.load(new InstancePip());
            val v2 = broker.swap(v1, new InstancePip());

            assertThat(v1.isLoaded()).isFalse();
            assertThat(v2.isLoaded()).isTrue();
            assertThat(broker.catalog()).containsExactly(v2);
            assertThat(broker.resolve(envInvocation("instance.identity"))).isPresent();
        }

        @Test
        @DisplayName("swap atomically rejects if new specs would collide with another loaded PIP, leaving original intact")
        void whenSwapWouldCollideThenThrowsAndOriginalIntact() {
            val a         = broker.load(new StaticPip());
            val target    = broker.load(new InstancePip());
            val colliding = new CollidingStaticPip();

            assertThatThrownBy(() -> broker.swap(target, colliding)).isInstanceOf(PipLoadException.class);
            assertThat(target.isLoaded()).isTrue();
            assertThat(a.isLoaded()).isTrue();
        }

        @Test
        @DisplayName("swap does NOT collide with the old handle's own specs (you can swap like-for-like)")
        void whenSwappingWithSameShapeThenAllowed() {
            val v1 = broker.load(new StaticPip());
            val v2 = broker.swap(v1, new StaticPip());

            assertThat(v1.isLoaded()).isFalse();
            assertThat(v2.isLoaded()).isTrue();
            assertThat(broker.resolve(envInvocation("static.greeting"))).isPresent();
        }
    }

    @Nested
    @DisplayName("Open/close lifecycle")
    class OpenCloseLifecycle {

        @Test
        @DisplayName("blank authorizationSubscriptionId throws")
        void whenBlankIdThenIllegalArgument() {
            val attributeDependencies = Set.of(envInvocation("static.greeting"));

            assertThatThrownBy(() -> broker.open("", attributeDependencies, s -> attributeDependencies))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("empty attribute dependencies throws")
        void whenEmptyDepsThenIllegalArgument() {
            val emptyAttributeDependencies = Set.<AttributeFinderInvocation>of();

            assertThatThrownBy(() -> broker.open("s1", emptyAttributeDependencies, s -> emptyAttributeDependencies))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("an attribute dependency that is null is refused before anything is opened, so a later subscriber of the same attribute is served")
        void whenAnAttributeDependencyIsNullThenOpenIsRefusedAndALaterSubscriberIsServed() {
            broker.load(new ControllablePip());
            val withNull = new LinkedHashSet<AttributeFinderInvocation>();
            withNull.add(envInvocation("ctrl.latest", true));
            withNull.add(null);
            val refused    = catchThrowable(() -> broker.open("refused", withNull, bindings -> withNull));
            val invocation = envInvocation("ctrl.latest", false);
            val served     = new Recorder(Set.of(invocation));
            broker.open("served", Set.of(invocation), served.asListener());

            ControllablePip.awaitOpened(1);
            ControllablePip.emitToAll(Value.of("v1"));

            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(served.notifications).isNotEmpty());
            assertThat(refused).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(PolicyInformationPointAttributeBroker.ERROR_ATTRIBUTE_DEPENDENCY_NULL);
        }

        @Test
        @DisplayName("an attribute dependency with an argument that is null is refused before anything is opened, so a later subscriber of another attribute it named is served")
        void whenAnArgumentIsNullThenOpenIsRefusedAndALaterSubscriberIsServed() {
            try (val repository = new InMemoryAttributeRepository();
                    val withRepository = new PolicyInformationPointAttributeBroker(repository)) {
                withRepository.load(new ControllablePip());
                val withNullArgument = new LinkedHashSet<AttributeFinderInvocation>();
                withNullArgument.add(envInvocation("ctrl.latest", true));
                withNullArgument.add(envInvocation("stored.value", false, Arrays.asList((Value) null)));
                val refused    = catchThrowable(
                        () -> withRepository.open("refused", withNullArgument, bindings -> withNullArgument));
                val invocation = envInvocation("ctrl.latest", false);
                val served     = new Recorder(Set.of(invocation));
                withRepository.open("served", Set.of(invocation), served.asListener());

                ControllablePip.awaitOpened(1);
                ControllablePip.emitToAll(Value.of("v1"));

                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(served.notifications).isNotEmpty());
                assertThat(refused).isInstanceOf(IllegalArgumentException.class)
                        .hasMessage(PolicyInformationPointAttributeBroker.ERROR_ATTRIBUTE_ARGUMENT_NULL);
            }
        }

        @Test
        @DisplayName("two subscriptions with the same authorizationSubscriptionId are both open, and closing one leaves the other")
        void whenTwoSubscriptionsCarryTheSameIdThenBothAreOpenAndClosingOneLeavesTheOther() {
            // The id names the authorization subscription in log messages. It does not have to be unique.
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envInvocation("constant.value"));
            val first                 = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            val second                = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            val closing               = broker.open("s1", attributeDependencies, bindings -> {
                                          first.add(bindings);
                                          return attributeDependencies;
                                      });
            try (val staying = broker.open("s1", attributeDependencies, bindings -> {
                second.add(bindings);
                return attributeDependencies;
            })) {
                Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                    assertThat(first).isNotEmpty();
                    assertThat(second).isNotEmpty();
                });
                closing.close();
                // The PIP is polled again and again. The subscription that stays open is notified on.
                val whenClosed = second.size();
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(second).hasSizeGreaterThan(whenClosed));
            }
        }

        @Test
        @DisplayName("opening after the broker is closed fails closed instead of leaking a half-built subscription")
        void whenOpenAfterBrokerClosedThenIllegalState() {
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envInvocation("constant.value"));
            broker.close();

            assertThatThrownBy(() -> broker.open("s1", attributeDependencies, s -> attributeDependencies))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("a key that cannot be subscribed at the repository is an error value for its invocation while other PDP ids are served, and a later subscriber attaches anew")
        void whenAKeyCannotBeSubscribedThenItsInvocationIsAnErrorAndALaterSubscriberAttachesAnew() {
            val unavailable         = new AtomicBoolean(true);
            val failure             = new IllegalStateException("activation failed");
            val delegate            = new InMemoryAttributeRepository();
            val attributeRepository = new AttributeRepository() {
                                        @Override
                                        public void close() {
                                            delegate.close();
                                        }

                                        @Override
                                        public void publish(List<AttributeAssignment> assignments) {
                                            delegate.publish(assignments);
                                        }

                                        @Override
                                        public void registerListener(RepositoryUpdateListener listener) {
                                            delegate.registerListener(listener);
                                        }

                                        @Override
                                        public SubscribedBinding subscribe(RepositoryKey key) {
                                            if ("unavailable".equals(key.pdpId()) && unavailable.get()) {
                                                throw failure;
                                            }
                                            return delegate.subscribe(key);
                                        }

                                        @Override
                                        public void unsubscribe(RepositoryKey key) {
                                            delegate.unsubscribe(key);
                                        }
                                    };
            val scopedBroker        = new PolicyInformationPointAttributeBroker(attributeRepository);
            try {
                val ok            = envInvocation("fallback.ok");
                val requested     = envInvocation("fallback.boom");
                val boom          = new AttributeFinderInvocation("unavailable", requested.attributeName().full(),
                        requested.arguments(), requested.options(), requested.ctx());
                val both          = new LinkedHashSet<>(List.of(ok, boom));
                val notifications = new CopyOnWriteArrayList<List<Value>>();
                try (val subscriber = scopedBroker.open("s1", both, inputs -> {
                    notifications.add(List.of(inputs.get(ok).value(), inputs.get(boom).value()));
                    return both;
                })) {
                    assertThat(notifications).containsExactly(List.of(Value.UNDEFINED, Value.error(failure)));
                }
                unavailable.set(false);
                try (val later = scopedBroker.open("s2", both, inputs -> {
                    notifications.add(List.of(inputs.get(ok).value(), inputs.get(boom).value()));
                    return both;
                })) {
                    assertThat(notifications).containsExactly(List.of(Value.UNDEFINED, Value.error(failure)),
                            List.of(Value.UNDEFINED, Value.UNDEFINED));
                }
            } finally {
                scopedBroker.close();
                attributeRepository.close();
            }
        }

        @Test
        @DisplayName("subscription id reusable after close")
        void whenReuseIdAfterCloseThenOk() {
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envInvocation("constant.value"));
            val sub                   = broker.open("s1", attributeDependencies, s -> attributeDependencies);
            sub.close();

            val sub2 = broker.open("s1", attributeDependencies, s -> attributeDependencies);
            sub2.close();
        }
    }

    @Nested
    @DisplayName("Gate")
    class Gate {

        @Test
        @DisplayName("single-dep PIP with immediate value notifies the subscriber synchronously on open")
        void whenSingleDepReadyThenNotifiesImmediately() {
            broker.load(new ConstantPip());
            val invocation = envInvocation("constant.value");
            val recorder   = new Recorder(Set.of(invocation));

            try (val sub = broker.open("s1", Set.of(invocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(invocation, recorder, 0)).isEqualTo(Value.of("constant"));
            }
        }

        @Test
        @DisplayName("multi-dep gate stays closed until the last dep is bound")
        void whenMultiDepThenGateOpensWhenAllReady() {
            broker.load(new ConstantPip());
            broker.load(new ControllablePip());
            val constantInvocation = envInvocation("constant.value");
            val ctrlInvocation     = envInvocation("ctrl.latest");
            val recorder           = new Recorder(Set.of(constantInvocation, ctrlInvocation));

            try (val sub = broker.open("s1", Set.of(constantInvocation, ctrlInvocation), recorder.asListener())) {
                Awaitility.await().pollDelay(Duration.ofMillis(150)).atMost(Duration.ofMillis(250))
                        .untilAsserted(() -> assertThat(recorder.notifications).isEmpty());

                ControllablePip.awaitOpened(1);
                ControllablePip.emitToAll(Value.of("ctrl1"));

                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(constantInvocation, recorder, 0)).isEqualTo(Value.of("constant"));
                assertThat(valueFor(ctrlInvocation, recorder, 0)).isEqualTo(Value.of("ctrl1"));
            }
        }

        @Test
        @DisplayName("ErrorValue counts as a fulfilled value (gate opens with it in the attribute bindings)")
        void whenErrorValueThenGateOpens() {
            broker.load(new ErroringPip());
            val invocation = envInvocation("erroring.always");
            val recorder   = new Recorder(Set.of(invocation));

            try (val sub = broker.open("s1", Set.of(invocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(invocation, recorder, 0)).isInstanceOf(ErrorValue.class);
            }
        }

        @Test
        @DisplayName("bare-Value PIP returning Java null surfaces an ErrorValue (gate opens, no hang)")
        void whenBareValueReturnsJavaNullThenErrorValue() {
            broker.load(new NullReturningPip());
            val invocation = envInvocation("nullpip.value");
            val recorder   = new Recorder(Set.of(invocation));

            try (val sub = broker.open("s1", Set.of(invocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(invocation, recorder, 0)).isInstanceOfSatisfying(ErrorValue.class,
                        e -> assertThat(e.message())
                                .isEqualTo(AttributeMethodSignatureProcessor.ERROR_ATTRIBUTE_RETURNED_NULL
                                        .formatted("nullpip.value")));
            }
        }
    }

    @Nested
    @DisplayName("Listener contract-violation backstop")
    class ListenerContractViolation {

        @Test
        @DisplayName("a listener that returns empty attribute dependencies on a notification is ignored without crashing the broker")
        void whenListenerReturnsEmptyDepsOnNotificationThenBrokerSurvivesAndOtherSubscribersAreStillNotified() {
            broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest", false);
            val notified   = new CountDownLatch(1);
            broker.open("bad", Set.of(invocation), bindings -> {
                notified.countDown();
                return Set.<AttributeFinderInvocation>of();
            });
            val good = new Recorder(Set.of(invocation));
            broker.open("good", Set.of(invocation), good.asListener());

            ControllablePip.awaitOpened(1);
            ControllablePip.emitToAll(Value.of("v1"));

            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(notified.getCount()).isZero();
                assertThat(good.notifications).hasSizeGreaterThanOrEqualTo(1);
            });
        }

        @ParameterizedTest(name = "the listener {0}")
        @MethodSource
        @DisplayName("a listener that breaks its contract on a notification is ignored, and the source goes on notifying every subscriber")
        void whenListenerBreaksItsContractOnNotificationThenOtherSubscribersAreNotifiedOfEveryValue(String violation,
                AttributeBindingsListener listener) {
            broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest", false);
            broker.open("bad", Set.of(invocation), listener);
            val good = new Recorder(Set.of(invocation));
            broker.open("good", Set.of(invocation), good.asListener());

            ControllablePip.awaitOpened(1);
            for (val value : List.of(Value.of("v1"), Value.of("v2"))) {
                ControllablePip.emitToAll(value);
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(good.notifications).isNotEmpty().last()
                                .satisfies(last -> assertThat(last.get(invocation).value()).isEqualTo(value)));
            }
        }

        static List<Arguments> whenListenerBreaksItsContractOnNotificationThenOtherSubscribersAreNotifiedOfEveryValue() {
            AttributeBindingsListener throwsAnException      = bindings -> {
                                                                 throw new IllegalStateException(
                                                                         "The listener under test throws.");
                                                             };
            AttributeBindingsListener throwsAnError          = bindings -> {
                                                                 throw new AssertionError(
                                                                         "The listener under test fails.");
                                                             };
            AttributeBindingsListener returnsANullDependency = bindings -> {
                                                                 val wanted = new HashSet<AttributeFinderInvocation>();
                                                                 wanted.add(null);
                                                                 return wanted;
                                                             };
            AttributeBindingsListener returnsAnUnreadableSet = bindings -> new AbstractSet<>() {
                                                                 @Override
                                                                 public Iterator<AttributeFinderInvocation> iterator() {
                                                                     throw new ConcurrentModificationException(
                                                                             "The set under test changes while it is read.");
                                                                 }

                                                                 @Override
                                                                 public int size() {
                                                                     return 1;
                                                                 }
                                                             };
            return List.of(arguments("throws an exception", throwsAnException),
                    arguments("throws an error", throwsAnError),
                    arguments("returns an attribute dependency that is null", returnsANullDependency),
                    arguments("returns attribute dependencies that cannot be read", returnsAnUnreadableSet));
        }
    }

    @Nested
    @DisplayName("Sharing and fresh")
    class SharingAndFresh {

        @Test
        @DisplayName("two subscribers same invocation, fresh=false: share one attribute subscription")
        void whenSameInvocationFreshFalseThenShareAttributeSubscription() {
            broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest", false);

            val r1   = new Recorder(Set.of(invocation));
            val r2   = new Recorder(Set.of(invocation));
            val sub1 = broker.open("s1", Set.of(invocation), r1.asListener());
            val sub2 = broker.open("s2", Set.of(invocation), r2.asListener());

            ControllablePip.awaitOpened(1);
            assertThat(ControllablePip.STREAMS).hasSize(1);

            ControllablePip.emitToAll(Value.of("shared"));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(r1.notifications).hasSizeGreaterThanOrEqualTo(1);
                assertThat(r2.notifications).hasSizeGreaterThanOrEqualTo(1);
            });
            assertThat(valueFor(invocation, r1, 0)).isEqualTo(Value.of("shared"));
            assertThat(valueFor(invocation, r2, 0)).isEqualTo(Value.of("shared"));

            sub1.close();
            sub2.close();
        }

        @Test
        @DisplayName("fresh=true creates a private attribute subscription not shared with fresh=false subscribers")
        void whenFreshTrueThenPrivateAttributeSubscription() {
            broker.load(new ControllablePip());
            val sharedInvocation = envInvocation("ctrl.latest", false);
            val freshInvocation  = envInvocation("ctrl.latest", true);

            val r1 = new Recorder(Set.of(sharedInvocation));
            val r2 = new Recorder(Set.of(freshInvocation));
            val s1 = broker.open("s1", Set.of(sharedInvocation), r1.asListener());
            val s2 = broker.open("s2", Set.of(freshInvocation), r2.asListener());

            ControllablePip.awaitOpened(2);
            assertThat(ControllablePip.STREAMS).hasSize(2);

            s1.close();
            s2.close();
        }

        @Test
        @DisplayName("invocations that differ in their secrets share no attribute subscription")
        void whenInvocationsDifferInTheirSecretsThenTheyShareNoAttributeSubscription() {
            broker.load(new ControllablePip());
            val alice          = invocationWithSecrets("key of the pdp", "token of alice");
            val aliceAgain     = invocationWithSecrets("key of the pdp", "token of alice");
            val bob            = invocationWithSecrets("key of the pdp", "token of bob");
            val otherPdpSecret = invocationWithSecrets("another key", "token of alice");

            try (val first = broker.open("alice", Set.of(alice), new Recorder(Set.of(alice)).asListener());
                    val second = broker.open("alice again", Set.of(aliceAgain),
                            new Recorder(Set.of(aliceAgain)).asListener())) {
                ControllablePip.awaitOpened(1);
                val openedForEqualSecrets = ControllablePip.STREAMS.size();
                try (val third = broker.open("bob", Set.of(bob), new Recorder(Set.of(bob)).asListener())) {
                    ControllablePip.awaitOpened(2);
                    val openedForAnotherSubscriptionSecret = ControllablePip.STREAMS.size();
                    try (val fourth = broker.open("other", Set.of(otherPdpSecret),
                            new Recorder(Set.of(otherPdpSecret)).asListener())) {
                        ControllablePip.awaitOpened(3);
                        assertThat(List.of(openedForEqualSecrets, openedForAnotherSubscriptionSecret,
                                ControllablePip.STREAMS.size())).containsExactly(1, 2, 3);
                    }
                }
            }
        }

        @Test
        @DisplayName("a fresh invocation keeps its own poll interval")
        void whenFreshReadThenPolledAtItsOwnInterval() {
            CountingPip.READS.set(0);
            broker.load(new CountingPip());
            val freshInvocation = envInvocation("counting.reads", true);
            val recorder        = new Recorder(Set.of(freshInvocation));

            try (val sub = broker.open("s1", Set.of(freshInvocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications)
                                .anySatisfy(notification -> assertThat(notification.get(freshInvocation).value())
                                        .isEqualTo(Value.of(2))));
            }
        }
    }

    @Nested
    @DisplayName("Errors and missing PIPs")
    class ErrorsAndMissing {

        @Test
        @DisplayName("invocation with no loaded PIP yields UNDEFINED immediately")
        void whenNoLoadedPipThenUndefinedImmediately() {
            val invocation = envInvocation("nothing.here");
            val recorder   = new Recorder(Set.of(invocation));

            try (val sub = broker.open("s1", Set.of(invocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(invocation, recorder, 0)).isEqualTo(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("Hot-unload during a live subscription")
    class HotUnload {

        @Test
        @DisplayName("PIP unload while a subscriber is subscribed binds UNDEFINED")
        void whenUnloadDuringSubscriptionThenUndefinedDelivered() {
            val handle     = broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest");
            val recorder   = new Recorder(Set.of(invocation));
            val sub        = broker.open("s1", Set.of(invocation), recorder.asListener());

            ControllablePip.awaitOpened(1);
            ControllablePip.emitToAll(Value.of("v1"));
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
            val before = recorder.notifications.size();

            handle.unload();

            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.notifications.size()).isGreaterThan(before));
            val last = recorder.notifications.get(recorder.notifications.size() - 1).get(invocation).value();
            assertThat(last).isEqualTo(Value.UNDEFINED);

            sub.close();
        }
    }

    @Nested
    @DisplayName("A swap keeps the attribute binding")
    class HotSwap {

        @Test
        @DisplayName("swap with same attribute does NOT bind a transient ErrorValue")
        void whenSwappingSameShapeThenNoTransientError() {
            val v1         = broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest");
            val recorder   = new Recorder(Set.of(invocation));
            val sub        = broker.open("s1", Set.of(invocation), recorder.asListener());

            ControllablePip.awaitOpened(1);
            ControllablePip.emitToAll(Value.of("v1"));
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));

            broker.swap(v1, new ControllablePip());

            ControllablePip.awaitOpened(2);
            ControllablePip.emitToAll(Value.of("v2"));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(recorder.notifications)
                    .anySatisfy(s -> assertThat(s.get(invocation).value()).isEqualTo(Value.of("v2"))));

            for (val snap : recorder.notifications) {
                assertThat(snap.get(invocation).value()).isNotInstanceOf(ErrorValue.class);
            }

            sub.close();
        }
    }

    @Nested
    @DisplayName("Subscription and broker close")
    class CloseLifecycle {

        @Test
        @DisplayName("closing the only subscriber of an attribute subscription closes it (refcount=0)")
        void whenLastSubscriberClosesThenAttributeSubscriptionIsClosed() {
            broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest");
            val recorder   = new Recorder(Set.of(invocation));

            val sub = broker.open("s1", Set.of(invocation), recorder.asListener());
            ControllablePip.awaitOpened(1);
            assertThat(ControllablePip.STREAMS).hasSize(1);

            sub.close();

            val recorder2 = new Recorder(Set.of(invocation));
            val sub2      = broker.open("s2", Set.of(invocation), recorder2.asListener());
            ControllablePip.awaitOpened(2);
            assertThat(ControllablePip.STREAMS).hasSizeGreaterThanOrEqualTo(2);
            sub2.close();
        }

        @Test
        @DisplayName("Subscription.close is idempotent")
        void whenSubscriptionClosedTwiceThenOk() {
            broker.load(new ConstantPip());
            val sub = broker.open("s1", Set.of(envInvocation("constant.value")),
                    s -> Set.of(envInvocation("constant.value")));

            sub.close();
            sub.close();
        }

        @Test
        @DisplayName("Broker.close releases all subscribers and attribute subscriptions")
        void whenStoreCloseThenEverythingReleased() {
            broker.load(new ControllablePip());
            val invocation = envInvocation("ctrl.latest");
            val recorder   = new Recorder(Set.of(invocation));
            broker.open("s1", Set.of(invocation), recorder.asListener());

            broker.close();
            broker.close(); // idempotent
        }
    }

    @Nested
    @DisplayName("Stream completion")
    class StreamCompletion {

        @Test
        @DisplayName("PIP stream completes after first emission; the attribute binding stays")
        void whenStreamCompletesThenLastValueRetained() {
            broker.load(new ConstantPip());
            val invocation = envInvocation("constant.value");
            val recorder   = new Recorder(Set.of(invocation));

            try (val sub = broker.open("s1", Set.of(invocation), recorder.asListener())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));
                Awaitility.await().pollDelay(Duration.ofMillis(100)).atMost(Duration.ofMillis(200))
                        .untilAsserted(() -> {
                            val last = recorder.notifications.get(recorder.notifications.size() - 1).get(invocation)
                                    .value();
                            assertThat(last).isEqualTo(Value.of("constant"));
                        });
            }
        }
    }

    @Nested
    @DisplayName("Threading: per-subscriber listener serialization")
    class Threading {

        @Test
        @DisplayName("rapid pushes to one attribute subscription call the listener of the subscriber serially (never concurrently)")
        void whenRapidPushesThenListenerNeverConcurrent() {
            broker.load(new ControllablePip());
            val invocation          = envInvocation("ctrl.latest");
            val concurrentEntries   = new AtomicInteger();
            val maxConcurrent       = new AtomicInteger();
            val concurrencyDetected = new AtomicBoolean(false);

            try (val sub = broker.open("s1", Set.of(invocation), bindings -> {
                val cur = concurrentEntries.incrementAndGet();
                if (cur > 1) {
                    concurrencyDetected.set(true);
                }
                maxConcurrent.accumulateAndGet(cur, Math::max);
                try {
                    simulateSlowListener(5);
                } finally {
                    concurrentEntries.decrementAndGet();
                }
                return Set.of(invocation);
            })) {
                for (int i = 0; i < 50; i++) {
                    ControllablePip.awaitOpened(1);
                    ControllablePip.emitToAll(Value.of(i));
                }
                // Wait until the listener has been called at least once AND the broker
                // has quiesced. Without the "maxConcurrent >= 1" condition, the await would return
                // immediately because concurrentEntries starts at 0. That would race the test
                // against the very first notification.
                Awaitility.await().atMost(Duration.ofSeconds(10))
                        .until(() -> maxConcurrent.get() >= 1 && concurrentEntries.get() == 0);
            }

            assertThat(concurrencyDetected).isFalse();
            assertThat(maxConcurrent.get()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Attribute binding freshness")
    class AttributeBindingFreshness {

        /** Controllable timestamp source so arrival stamping is deterministic. */
        private static final class SettableClock implements InstantSource {
            private volatile Instant now;

            SettableClock(Instant start) {
                this.now = start;
            }

            void set(Instant instant) {
                this.now = instant;
            }

            @Override
            public Instant instant() {
                return now;
            }
        }

        @Test
        @DisplayName("each value-arrival is stamped with the timestamp source at the moment it arrived, "
                + "not when the attribute binding is read")
        void whenValuesArriveAtDifferentTimesThenEachStampedAtItsArrival() {
            val firstArrival  = Instant.parse("2026-01-01T00:00:00Z");
            val secondArrival = firstArrival.plusSeconds(300);
            val clock         = new SettableClock(firstArrival);

            try (val freshnessBroker = new PolicyInformationPointAttributeBroker(null, clock)) {
                freshnessBroker.load(new ControllablePip());
                val invocation = envInvocation("ctrl.latest");
                val recorder   = new Recorder(Set.of(invocation));

                try (val sub = freshnessBroker.open("freshness", Set.of(invocation), recorder.asListener())) {
                    ControllablePip.awaitOpened(1);
                    ControllablePip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(1));

                    clock.set(secondArrival);
                    ControllablePip.emitToAll(Value.of("v2"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .untilAsserted(() -> assertThat(recorder.notifications).hasSizeGreaterThanOrEqualTo(2));

                    assertThat(recorder.notifications.get(0).get(invocation).timestamp()).isEqualTo(firstArrival);
                    assertThat(recorder.notifications.get(1).get(invocation).timestamp()).isEqualTo(secondArrival);
                }
            }
        }
    }

    @Nested
    @DisplayName("Catalog mutation racing broker close")
    class CatalogMutationRacingClose {

        @Test
        @DisplayName("a load that makes a PIP the source while the broker is closed leaves no stream of that PIP open")
        void whenLoadPromotionRacesCloseThenReplacementNotLeaked() throws InterruptedException {
            PromoteRacePip.reset();
            val attributeRepository = new InMemoryAttributeRepository();
            val racingBroker        = new PolicyInformationPointAttributeBroker(attributeRepository);

            // The unmatched "promote.target" invocation becomes a live
            // repository-backed attribute subscription, eligible for promotion when
            // PromoteRacePip is loaded.
            val invocation = envInvocation("promote.target");
            val recorder   = new Recorder(Set.of(invocation));
            racingBroker.open("s1", Set.of(invocation), recorder.asListener());

            // The load makes the PIP the source. Its attribute finder blocks in its call, so that the
            // broker is closed while the call is under way.
            val loader = new Thread(() -> racingBroker.load(new PromoteRacePip()));
            loader.start();

            assertThat(PromoteRacePip.REACHED_OPEN.await(2, TimeUnit.SECONDS)).isTrue();
            racingBroker.close();
            PromoteRacePip.PROCEED_GATE.countDown();
            loader.join(2000);
            attributeRepository.close();

            assertThat(loader.isAlive()).isFalse();
            // The call is given up when the broker closes. If it still returns a stream, that stream is closed.
            Awaitility.await().during(Duration.ofMillis(200)).atMost(Duration.ofSeconds(2)).untilAsserted(
                    () -> assertThat(PromoteRacePip.replacement() == null || PromoteRacePip.STREAM_CLOSED.get())
                            .as("no stream of the PIP is left open").isTrue());
        }
    }

    @PolicyInformationPoint(name = "counting")
    static class CountingPip {
        static final AtomicInteger READS = new AtomicInteger();

        @EnvironmentAttribute
        public static Value reads() {
            return Value.of(READS.incrementAndGet());
        }
    }

    @PolicyInformationPoint(name = "constant")
    static class ConstantPip {
        @EnvironmentAttribute
        public static Value value() {
            return Value.of("constant");
        }
    }

    @PolicyInformationPoint(name = "erroring")
    static class ErroringPip {
        @EnvironmentAttribute
        public static Value always() {
            return Value.error("always-fail");
        }
    }

    @PolicyInformationPoint(name = "nullpip")
    static class NullReturningPip {
        @EnvironmentAttribute
        public static Value value() {
            return null;
        }
    }

    @PolicyInformationPoint(name = "static")
    static class StaticPip {
        @EnvironmentAttribute
        public static Value greeting() {
            return Value.of("hello");
        }
    }

    @PolicyInformationPoint(name = "instance")
    static class InstancePip {
        @EnvironmentAttribute
        public Stream<Value> identity(AttributeAccessContext ctx) {
            return Streams.just(Value.of("instance"));
        }
    }

    @PolicyInformationPoint(name = "mixed")
    static class MixedPip {
        @EnvironmentAttribute
        public static Value staticPart() {
            return Value.of(1);
        }

        @EnvironmentAttribute
        public Stream<Value> instancePart() {
            return Streams.just(Value.of(2));
        }
    }

    @PolicyInformationPoint(name = "dotted.name")
    static class DottedNamePip {
        @EnvironmentAttribute
        public static Value value() {
            return Value.of("dotted");
        }
    }

    @PolicyInformationPoint(name = "dotted.name")
    static class EmptyDottedNamePip {
    }

    @PolicyInformationPoint(name = "all")
    static class KeywordNamePip {
        @EnvironmentAttribute
        public static Value fine() {
            return Value.TRUE;
        }
    }

    @PolicyInformationPoint(name = "import")
    static class EmptyKeywordNamePip {
    }

    @PolicyInformationPoint(name = "keywords")
    static class KeywordMethodPip {
        @EnvironmentAttribute
        public static Value fine() {
            return Value.TRUE;
        }

        @EnvironmentAttribute
        public static Value all() {
            return Value.TRUE;
        }
    }

    @PolicyInformationPoint(name = "priority")
    static class ReservedIdentifierPip {
        @EnvironmentAttribute
        public static Value first() {
            return Value.TRUE;
        }
    }

    @PolicyInformationPoint(name = "keywords")
    static class KeywordAttributeNamePip {
        @EnvironmentAttribute
        public static Value fine() {
            return Value.TRUE;
        }

        @EnvironmentAttribute(name = "in")
        public static Value contained() {
            return Value.TRUE;
        }
    }

    @PolicyInformationPoint(name = "empty")
    static class EmptyPip {
        public static int unrelated() {
            return 0;
        }
    }

    /** Same FQN + arity as {@link StaticPip#greeting()}. */
    @PolicyInformationPoint(name = "static")
    static class CollidingStaticPip {
        @EnvironmentAttribute
        public static Value greeting() {
            return Value.of("conflict");
        }
    }

    @PolicyInformationPoint(name = "twice")
    static class AttributeDeclaredTwicePip {
        @EnvironmentAttribute(name = "value")
        public static Value first() {
            return Value.of("first");
        }

        @EnvironmentAttribute(name = "value")
        public static Value second() {
            return Value.of("second");
        }
    }

    interface StatusSource {
        Value status();
    }

    @PolicyInformationPoint(name = "narrowing")
    static class NarrowingPip implements StatusSource {
        @Override
        @EnvironmentAttribute
        public TextValue status() {
            return Value.of("available");
        }
    }

    static class InheritedStatus {
        @EnvironmentAttribute
        public Value status() {
            return Value.of("available");
        }
    }

    @PolicyInformationPoint(name = "inheriting")
    public static class InheritingPip extends InheritedStatus {
    }

    @PolicyInformationPoint(name = "static")
    static class PipWithGoodAttributeAndColliding {
        @EnvironmentAttribute
        public static Value newAttribute() {
            return Value.of("fine");
        }

        @EnvironmentAttribute(name = "greeting")
        public static Value greetingThatCollides() {
            return Value.of("collides");
        }
    }

    @PolicyInformationPoint(name = "invalidreturn")
    static class InvalidReturnTypePip {
        @EnvironmentAttribute
        public static Value good() {
            return Value.of("ok");
        }

        @EnvironmentAttribute
        public static int bad() {
            return 0;
        }
    }

    @PolicyInformationPoint(name = "exactvarargs")
    static class ExactPip {
        @EnvironmentAttribute(name = "foo")
        public static Value fooExact(TextValue first) {
            return first;
        }
    }

    @PolicyInformationPoint(name = "exactvarargs")
    static class VarargsPip {
        @EnvironmentAttribute(name = "foo")
        public static Value fooVarargs(TextValue... rest) {
            return Value.of(rest.length);
        }
    }

    /**
     * Each invocation creates a fresh {@link LatestSlotStream}. The test pushes via
     * {@link #emitToAll} to deliver
     * values to all currently open attribute subscriptions.
     */
    @PolicyInformationPoint(name = "ctrl")
    static class ControllablePip {
        static final List<LatestSlotStream<Value>> STREAMS = new CopyOnWriteArrayList<>();

        static void reset() {
            for (val s : new ArrayList<>(STREAMS)) {
                try {
                    s.close();
                } catch (RuntimeException ignored) {
                    // best-effort cleanup
                }
            }
            STREAMS.clear();
        }

        /** Waits until the wrappers have called the attribute finder at least {@code count} times. */
        static void awaitOpened(int count) {
            Awaitility.await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> STREAMS.size() >= count);
        }

        static void emitToAll(Value v) {
            for (val s : STREAMS) {
                s.put(v);
            }
        }

        @EnvironmentAttribute
        public Stream<Value> latest() {
            val s = new LatestSlotStream<Value>();
            STREAMS.add(s);
            return s;
        }
    }

    /**
     * PIP whose attribute blocks during its synchronous first open until
     * {@link #PROCEED_GATE} is released, then
     * returns a tracked stream. Lets a test deterministically interleave a catalog
     * mutation with
     * {@code broker.close()}: the load thread parks here while close runs.
     */
    @PolicyInformationPoint(name = "promote")
    static class PromoteRacePip {
        static final CountDownLatch                           REACHED_OPEN  = new CountDownLatch(1);
        static final CountDownLatch                           PROCEED_GATE  = new CountDownLatch(1);
        static final AtomicBoolean                            STREAM_CLOSED = new AtomicBoolean(false);
        static final AtomicReference<LatestSlotStream<Value>> REPLACEMENT   = new AtomicReference<>();

        static void reset() {
            STREAM_CLOSED.set(false);
            REPLACEMENT.set(null);
        }

        static LatestSlotStream<Value> replacement() {
            return REPLACEMENT.get();
        }

        @EnvironmentAttribute
        public Stream<Value> target(AttributeAccessContext ctx) {
            REACHED_OPEN.countDown();
            try {
                PROCEED_GATE.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            val stream = new LatestSlotStream<Value>();
            stream.onClose(() -> STREAM_CLOSED.set(true));
            REPLACEMENT.set(stream);
            return stream;
        }
    }
}
