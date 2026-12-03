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
import io.sapl.attributes.broker.repository.AttributeAssignment;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.RepositoryState;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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

    private static AttributeFinderInvocation envKey(String fqn) {
        return envInvocation(fqn);
    }

    private static AttributeFinderInvocation envKey(String fqn, boolean fresh) {
        return envInvocation(fqn, fresh);
    }

    private static class Recorder {
        final List<Map<AttributeFinderInvocation, AttributeBinding>> snapshots = new CopyOnWriteArrayList<>();
        private final Set<AttributeFinderInvocation>                 attributeDependencies;

        Recorder(Set<AttributeFinderInvocation> attributeDependencies) {
            this.attributeDependencies = attributeDependencies;
        }

        AttributeBindingsListener asCallback() {
            return snapshot -> {
                snapshots.add(snapshot);
                return attributeDependencies;
            };
        }
    }

    private static Value valueFor(AttributeFinderInvocation key, Recorder r, int snapshotIndex) {
        return r.snapshots.get(snapshotIndex).get(key).value();
    }

    private static void simulateSlowCallback(long millis) {
        try {
            // No state to await: concurrent dispatch only coincides if each callback holds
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
        val department            = envKey("work.department");
        val clearance             = envKey("work.clearance");
        val departmentKey         = RepositoryKey.fromInvocation(department);
        val clearanceKey          = RepositoryKey.fromInvocation(clearance);
        val freshClearance        = envKey("work.clearance", true);
        val attributeDependencies = Set.of(department, clearance, freshClearance);
        val rounds                = new Recorder(attributeDependencies);
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(List.of(new BoundValue(departmentKey, Value.of("HR"), null),
                    new BoundValue(clearanceKey, Value.of(5), null)));
            try (val active = scoped.open("existing", attributeDependencies, rounds.asCallback())) {
                repository.publish(List.of(new BoundValue(departmentKey, Value.of("IT"), null),
                        new BoundValue(clearanceKey, Value.of(1), null)));
                try (val joined = scoped.open("new", attributeDependencies, rounds.asCallback())) {
                    assertThat(rounds.snapshots).allSatisfy(round -> assertThat(round.get(freshClearance).value())
                            .isEqualTo(round.get(clearance).value()));
                    assertThat(rounds.snapshots)
                            .extracting(round -> List.of(round.get(department).value(), round.get(clearance).value()))
                            .containsExactly(List.of(Value.of("HR"), Value.of(5)), List.of(Value.of("IT"), Value.of(1)),
                                    List.of(Value.of("IT"), Value.of(1)));
                }
            }
        }
    }

    @Test
    @DisplayName("an independent PIP wake and a new subscriber during a transfer see the same committed employee")
    void whenTransferIsBeingPreparedThenIndependentReadersSeeACompleteState() throws Exception {
        val department            = envKey("work.department");
        val clearance             = envKey("work.clearance");
        val trigger               = envKey("ctrl.latest");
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
            try (val active = scoped.open("active", attributeDependencies, existing.asCallback())) {
                ControllablePip.emitToAll(Value.of("before"));
                Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !existing.snapshots.isEmpty());
                val writing = CompletableFuture.runAsync(() -> repository.publish(transfer));
                try {
                    assertThat(preparing.await(2, TimeUnit.SECONDS)).isTrue();
                    ControllablePip.emitToAll(Value.of("during"));
                    Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> existing.snapshots.stream()
                            .anyMatch(round -> Value.of("during").equals(round.get(trigger).value())));
                    try (val joined = scoped.open("joining", attributeDependencies, joining.asCallback())) {
                        proceed.countDown();
                        writing.get(2, TimeUnit.SECONDS);
                        val before = List.<Value>of(Value.of("HR"), Value.of(5));
                        val after  = List.<Value>of(Value.of("IT"), Value.of(1));
                        assertThat(existing.snapshots)
                                .extracting(
                                        round -> List.of(round.get(department).value(), round.get(clearance).value()))
                                .containsExactly(before, before, after);
                        assertThat(joining.snapshots)
                                .extracting(
                                        round -> List.of(round.get(department).value(), round.get(clearance).value()))
                                .containsExactly(before, after);
                    }
                } finally {
                    proceed.countDown();
                }
            }
        }
    }

    @Test
    @DisplayName("losing a repository invalidates active bindings and later opens on an already observed route")
    void whenSourceClosesThenActiveAndNewReadersSeeSourceFailure() {
        val existing       = envKey("work.department");
        val later          = envKey("work.clearance");
        val existingRounds = new Recorder(Set.of(existing));
        val newRounds      = new Recorder(Set.of(later));
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(List.of(new BoundValue(RepositoryKey.fromInvocation(existing), Value.of("IT"), null),
                    new BoundValue(RepositoryKey.fromInvocation(later), Value.of(5), null)));
            try (val active = scoped.open("existing", Set.of(existing), existingRounds.asCallback())) {
                repository.close();
                try (val joined = scoped.open("joined", Set.of(later), newRounds.asCallback())) {
                    assertThat(existingRounds.snapshots.getLast().get(existing).value()).isInstanceOf(ErrorValue.class);
                    assertThat(newRounds.snapshots.getLast().get(later).value()).isInstanceOf(ErrorValue.class);
                }
            }
        }
    }

    @Test
    @DisplayName("a slow decision does not delay another employee's revocation or a new reader of that employee")
    void whenOneEvaluatorIsBlockedThenAnotherReadersRevocationIsImmediatelyVisible() throws Exception {
        val first     = envKey("work.first");
        val second    = envKey("work.second");
        val firstKey  = RepositoryKey.fromInvocation(first);
        val secondKey = RepositoryKey.fromInvocation(second);
        val blocked   = new CountDownLatch(1);
        val release   = new CountDownLatch(1);
        val current   = new Recorder(Set.of(second));
        val joined    = new Recorder(Set.of(second));
        try (val repository = new InMemoryAttributeRepository();
                val scoped = new PolicyInformationPointAttributeBroker(repository)) {
            repository.publish(secondKey, Value.TRUE);
            try (val slow = scoped.open("slow", Set.of(first), round -> {
                if (Value.TRUE.equals(round.get(first).value())) {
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
            }); val reading = scoped.open("live", Set.of(second), current.asCallback())) {
                val publishing = CompletableFuture.runAsync(() -> repository.publish(firstKey, Value.TRUE));
                try {
                    assertThat(blocked.await(2, TimeUnit.SECONDS)).isTrue();
                    repository.publish(secondKey, Value.FALSE);
                    try (val warm = scoped.open("warm", Set.of(second), joined.asCallback())) {
                        assertThat(current.snapshots.getLast().get(second).value()).isEqualTo(Value.FALSE);
                        assertThat(joined.snapshots.getLast().get(second).value()).isEqualTo(Value.FALSE);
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

        private final AttributeFinderInvocation department    = envKey("work.department");
        private final RepositoryKey             departmentKey = RepositoryKey.fromInvocation(department);
        private final RepositoryKey             clearanceKey  = RepositoryKey.fromInvocation(envKey("work.clearance"));

        @Test
        @DisplayName("a blocked expiry round leaves the same route free to deliver a second expiry")
        void whenAnExpiryRoundIsBlockedThenAnotherConsumerOnTheRouteCanObserveItsExpiry() throws Exception {
            val clearance = envKey("work.clearance");
            val entered   = new CompletableFuture<Void>();
            val release   = new CompletableFuture<Void>();
            val committed = new CompletableFuture<Void>();
            val expired   = new CompletableFuture<Void>();
            val joined    = new CompletableFuture<Value>();
            val ttl       = Duration.ofMillis(20);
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
                }); val witness = repository.observeState(clearanceKey.pdpId(), state -> {
                    if (Value.UNDEFINED.equals(state.value(clearanceKey))) {
                        committed.complete(null);
                    }
                })) {
                    try {
                        // Keep the ordinary publisher from racing the first expiry for the same idle subscription.
                        val schedulerField = privateLookupIn(InMemoryAttributeRepository.class, lookup()).findVarHandle(
                                InMemoryAttributeRepository.class, "scheduler", ScheduledExecutorService.class);
                        val scheduler      = (ScheduledExecutorService) schedulerField.get(repository);
                        val published      = new CompletableFuture<Void>();
                        scheduler.execute(published::join);
                        try {
                            repository.publish(departmentKey, Value.TRUE, ttl);
                        } finally {
                            published.complete(null);
                        }
                        entered.get(5, TimeUnit.SECONDS);
                        repository.publish(clearanceKey, Value.TRUE, ttl);
                        committed.get(5, TimeUnit.SECONDS);
                        assertThat(expired).as("live clearance consumer after confirmed repository expiry")
                                .succeedsWithin(Duration.ofSeconds(5));
                        try (val later = scoped.open("joined", Set.of(clearance), inputs -> {
                            joined.complete(inputs.get(clearance).value());
                            return Set.of(clearance);
                        })) {
                            assertThat(joined.get(5, TimeUnit.SECONDS)).isEqualTo(Value.UNDEFINED);
                        }
                        assertThat(CompletableFuture.runAsync(slow::close))
                                .as("cancellation while the expiry callback is still blocked")
                                .succeedsWithin(Duration.ofSeconds(5));
                    } finally {
                        release.complete(null);
                    }
                }
            }
        }

        private RepositoryState baseline() {
            return new RepositoryState(0,
                    Map.of(departmentKey, new RepositoryState.RepositoryBinding(0, Value.of("HR")), clearanceKey,
                            new RepositoryState.RepositoryBinding(0, Value.of(5))),
                    null);
        }

        @Test
        @DisplayName("a newer complete state preserves disjoint changes and a delayed prior delivery cannot undo it")
        void whenSuccessorArrivesFirstThenEarlierDisjointChangeStillWakesItsSubscribers() {
            val source   = new ManualSource(baseline());
            val recorder = new Recorder(Set.of(department));
            try (val scoped = new PolicyInformationPointAttributeBroker(source);
                    val ignored = scoped.open("department", Set.of(department), recorder.asCallback())) {
                val changedDepartment = new RepositoryState.RepositoryBinding(1, Value.of("IT"));
                source.deliver(new RepositoryState(2, Map.of(departmentKey, changedDepartment, clearanceKey,
                        new RepositoryState.RepositoryBinding(2, Value.of(1))), null));
                source.deliver(new RepositoryState(1,
                        Map.of(departmentKey, changedDepartment, clearanceKey, baseline().binding(clearanceKey)),
                        null));
                assertThat(recorder.snapshots).extracting(round -> round.get(department).value())
                        .containsExactly(Value.of("HR"), Value.of("IT"));
            }
        }

        @Test
        @DisplayName("a queued known-input update survives discovery of a pending attribute dependency")
        void whenAKnownInputChangesDuringDiscoveryThenTheQueuedRoundUsesAvailableInputs() throws Exception {
            val source    = new ManualSource(baseline());
            val extra     = envKey("ctrl.latest");
            val initial   = Set.of(department);
            val expanded  = Set.of(department, extra);
            val maps      = new CopyOnWriteArrayList<Map<AttributeFinderInvocation, AttributeBinding>>();
            val expanding = new CountDownLatch(1);
            val proceed   = new CountDownLatch(1);
            try (val scoped = new PolicyInformationPointAttributeBroker(source)) {
                scoped.load(new ControllablePip());
                try (val ignored = scoped.open("dynamic", initial, round -> {
                    maps.add(round);
                    if (Value.of("HR").equals(round.get(department).value())) {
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
                    val first      = new RepositoryState(1,
                            Map.of(departmentKey, new RepositoryState.RepositoryBinding(1, Value.of("IT"))), null);
                    val second     = new RepositoryState(2,
                            Map.of(departmentKey, new RepositoryState.RepositoryBinding(2, Value.of("legal"))), null);
                    val evaluating = CompletableFuture.runAsync(() -> source.deliver(first));
                    try {
                        assertThat(expanding.await(2, TimeUnit.SECONDS)).isTrue();
                        source.deliver(second);
                    } finally {
                        proceed.countDown();
                    }
                    evaluating.get(2, TimeUnit.SECONDS);
                    // The queued update can finish before the newly discovered hot listener enrolls.
                    Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !ControllablePip.STREAMS.isEmpty());
                    ControllablePip.emitToAll(Value.of("ready"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .until(() -> maps.stream().anyMatch(round -> round.containsKey(extra)));
                    assertThat(maps).extracting(Map::keySet).containsExactly(initial, initial, initial, expanded);
                    assertThat(maps.get(2)).containsOnlyKeys(department);
                    assertThat(maps.get(2).get(department).value()).isEqualTo(Value.of("legal"));
                    assertThat(maps.getLast().get(department).value()).isEqualTo(Value.of("legal"));
                } finally {
                    proceed.countDown();
                }
            }
        }

        @Test
        @DisplayName("late updates from a retired registration cannot affect a replacement for the same route")
        void whenRegistrationIsReplacedThenLateOldViewsAreIgnored() {
            val source                = new ManualSource(baseline());
            val attributeDependencies = Set.of(department);
            try (val scoped = new PolicyInformationPointAttributeBroker(source)) {
                val first   = scoped.open("first", attributeDependencies, round -> attributeDependencies);
                val retired = source.receiver;
                first.close();
                val recorder = new Recorder(attributeDependencies);
                try (val ignored = scoped.open("replacement", attributeDependencies, recorder.asCallback())) {
                    retired.accept(new RepositoryState(99,
                            Map.of(departmentKey, new RepositoryState.RepositoryBinding(99, Value.of("IT"))), null));
                    assertThat(recorder.snapshots).extracting(round -> round.get(department).value())
                            .containsExactly(Value.of("HR"));
                }
            }
        }
    }

    /** Lets the test choose the order of deliveries and replay from an old registration. */
    private static final class ManualSource implements AttributeRepository {

        private final RepositoryState     initial;
        private Consumer<RepositoryState> receiver;

        ManualSource(RepositoryState initial) {
            this.initial = initial;
        }

        @Override
        public StateRegistration observeState(String pdpId, Consumer<RepositoryState> onUpdate) {
            receiver = onUpdate;
            return new StateRegistration() {
                @Override
                public RepositoryState initialState() {
                    return initial;
                }

                @Override
                public void close() {
                    // The transport may already have an old delivery in flight.
                }
            };
        }

        void deliver(RepositoryState state) {
            receiver.accept(state);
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

            assertThatThrownBy(() -> broker.load(unloaded)).isInstanceOf(PipLoadException.class).hasMessage(
                    PolicyInformationPointAttributeBroker.ERROR_ANNOTATION_MISSING.formatted(Object.class.getName()));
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
        @DisplayName("blank subscriptionId throws")
        void whenBlankIdThenIllegalArgument() {
            val attributeDependencies = Set.of(envKey("static.greeting"));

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
        @DisplayName("subscriptionId collision while still open throws")
        void whenIdCollisionThenIllegalArgument() {
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envKey("constant.value"));
            broker.open("s1", attributeDependencies, s -> attributeDependencies);

            assertThatThrownBy(() -> broker.open("s1", attributeDependencies, s -> attributeDependencies))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("opening after the broker is closed fails closed instead of leaking a half-built subscription")
        void whenOpenAfterBrokerClosedThenIllegalState() {
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envKey("constant.value"));
            broker.close();

            assertThatThrownBy(() -> broker.open("s1", attributeDependencies, s -> attributeDependencies))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("a repository route that cannot be observed is an error value for its keys while other routes are served, and a later reader attaches anew")
        void whenARepositoryRouteCannotBeObservedThenItsKeysAreErrorsAndALaterReaderAttachesAnew() {
            val unavailable  = new AtomicBoolean(true);
            val failure      = new IllegalStateException("activation failed");
            val delegate     = new InMemoryAttributeRepository();
            val fallback     = new AttributeRepository() {
                                 @Override
                                 public void close() {
                                     delegate.close();
                                 }

                                 @Override
                                 public void publish(List<AttributeAssignment> assignments) {
                                     delegate.publish(assignments);
                                 }

                                 @Override
                                 public StateRegistration observeState(String pdpId,
                                         Consumer<RepositoryState> onUpdate) {
                                     if ("unavailable".equals(pdpId) && unavailable.get()) {
                                         throw failure;
                                     }
                                     return delegate.observeState(pdpId, onUpdate);
                                 }
                             };
            val scopedBroker = new PolicyInformationPointAttributeBroker(fallback);
            try {
                val ok        = envKey("fallback.ok");
                val requested = envInvocation("fallback.boom");
                val boom      = new AttributeFinderInvocation("unavailable", requested.attributeName().full(),
                        requested.arguments(), requested.options(), requested.ctx());
                val both      = new LinkedHashSet<>(List.of(ok, boom));
                val rounds    = new CopyOnWriteArrayList<List<Value>>();
                try (val reader = scopedBroker.open("s1", both, inputs -> {
                    rounds.add(List.of(inputs.get(ok).value(), inputs.get(boom).value()));
                    return both;
                })) {
                    assertThat(rounds).containsExactly(List.of(Value.UNDEFINED, Value.error(failure)));
                }
                unavailable.set(false);
                try (val later = scopedBroker.open("s2", both, inputs -> {
                    rounds.add(List.of(inputs.get(ok).value(), inputs.get(boom).value()));
                    return both;
                })) {
                    assertThat(rounds).containsExactly(List.of(Value.UNDEFINED, Value.error(failure)),
                            List.of(Value.UNDEFINED, Value.UNDEFINED));
                }
            } finally {
                scopedBroker.close();
                fallback.close();
            }
        }

        @Test
        @DisplayName("subscription id reusable after close")
        void whenReuseIdAfterCloseThenOk() {
            broker.load(new ConstantPip());
            val attributeDependencies = Set.of(envKey("constant.value"));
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
        @DisplayName("single-dep PIP with immediate value fires gate synchronously on open")
        void whenSingleDepReadyThenFiresImmediately() {
            broker.load(new ConstantPip());
            val key      = envKey("constant.value");
            val recorder = new Recorder(Set.of(key));

            try (val sub = broker.open("s1", Set.of(key), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(key, recorder, 0)).isEqualTo(Value.of("constant"));
            }
        }

        @Test
        @DisplayName("multi-dep gate stays closed until last dep fires")
        void whenMultiDepThenGateOpensWhenAllReady() {
            broker.load(new ConstantPip());
            broker.load(new ControllablePip());
            val constantKey = envKey("constant.value");
            val ctrlKey     = envKey("ctrl.latest");
            val recorder    = new Recorder(Set.of(constantKey, ctrlKey));

            try (val sub = broker.open("s1", Set.of(constantKey, ctrlKey), recorder.asCallback())) {
                Awaitility.await().pollDelay(Duration.ofMillis(150)).atMost(Duration.ofMillis(250))
                        .untilAsserted(() -> assertThat(recorder.snapshots).isEmpty());

                ControllablePip.emitToAll(Value.of("ctrl1"));

                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(constantKey, recorder, 0)).isEqualTo(Value.of("constant"));
                assertThat(valueFor(ctrlKey, recorder, 0)).isEqualTo(Value.of("ctrl1"));
            }
        }

        @Test
        @DisplayName("ErrorValue counts as a fulfilled value (gate opens with it in the snapshot)")
        void whenErrorValueThenGateOpens() {
            broker.load(new ErroringPip());
            val key      = envKey("erroring.always");
            val recorder = new Recorder(Set.of(key));

            try (val sub = broker.open("s1", Set.of(key), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(key, recorder, 0)).isInstanceOf(ErrorValue.class);
            }
        }

        @Test
        @DisplayName("bare-Value PIP returning Java null surfaces an ErrorValue (gate opens, no hang)")
        void whenBareValueReturnsJavaNullThenErrorValue() {
            broker.load(new NullReturningPip());
            val key      = envKey("nullpip.value");
            val recorder = new Recorder(Set.of(key));

            try (val sub = broker.open("s1", Set.of(key), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(key, recorder, 0)).isInstanceOfSatisfying(ErrorValue.class,
                        e -> assertThat(e.message())
                                .isEqualTo(StreamAttributeMethodSignatureProcessor.ERROR_ATTRIBUTE_RETURNED_NULL
                                        .formatted("nullpip.value")));
            }
        }
    }

    @Nested
    @DisplayName("Callback contract-violation backstop")
    class CallbackContractViolation {

        @Test
        @DisplayName("a callback that returns empty attribute dependencies on a fire is ignored without crashing the broker dispatch")
        void whenCallbackReturnsEmptyDepsOnFireThenBrokerSurvivesAndOtherConsumersStillFire() {
            broker.load(new ControllablePip());
            val key   = envKey("ctrl.latest", false);
            val fired = new CountDownLatch(1);
            broker.open("bad", Set.of(key), snapshot -> {
                fired.countDown();
                return Set.<AttributeFinderInvocation>of();
            });
            val good = new Recorder(Set.of(key));
            broker.open("good", Set.of(key), good.asCallback());

            ControllablePip.emitToAll(Value.of("v1"));

            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(fired.getCount()).isZero();
                assertThat(good.snapshots).hasSizeGreaterThanOrEqualTo(1);
            });
        }

        @Test
        @DisplayName("a callback that throws on a fire is ignored without crashing the broker dispatch")
        void whenCallbackThrowsOnFireThenBrokerSurvivesAndOtherConsumersStillFire() {
            broker.load(new ControllablePip());
            val key   = envKey("ctrl.latest", false);
            val fired = new CountDownLatch(1);
            broker.open("bad", Set.of(key), snapshot -> {
                fired.countDown();
                throw new IllegalStateException("callback boom");
            });
            val good = new Recorder(Set.of(key));
            broker.open("good", Set.of(key), good.asCallback());

            ControllablePip.emitToAll(Value.of("v1"));

            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(fired.getCount()).isZero();
                assertThat(good.snapshots).hasSizeGreaterThanOrEqualTo(1);
            });
        }
    }

    @Nested
    @DisplayName("Sharing and fresh")
    class SharingAndFresh {

        @Test
        @DisplayName("two consumers same invocation, fresh=false: share one backing")
        void whenSameInvocationFreshFalseThenShareBacking() {
            broker.load(new ControllablePip());
            val key = envKey("ctrl.latest", false);

            val r1   = new Recorder(Set.of(key));
            val r2   = new Recorder(Set.of(key));
            val sub1 = broker.open("s1", Set.of(key), r1.asCallback());
            val sub2 = broker.open("s2", Set.of(key), r2.asCallback());

            assertThat(ControllablePip.STREAMS).hasSize(1);

            ControllablePip.emitToAll(Value.of("shared"));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(r1.snapshots).hasSizeGreaterThanOrEqualTo(1);
                assertThat(r2.snapshots).hasSizeGreaterThanOrEqualTo(1);
            });
            assertThat(valueFor(key, r1, 0)).isEqualTo(Value.of("shared"));
            assertThat(valueFor(key, r2, 0)).isEqualTo(Value.of("shared"));

            sub1.close();
            sub2.close();
        }

        @Test
        @DisplayName("fresh=true creates a private backing not shared with fresh=false consumers")
        void whenFreshTrueThenPrivateBacking() {
            broker.load(new ControllablePip());
            val sharedKey = envKey("ctrl.latest", false);
            val freshKey  = envKey("ctrl.latest", true);

            val r1 = new Recorder(Set.of(sharedKey));
            val r2 = new Recorder(Set.of(freshKey));
            val s1 = broker.open("s1", Set.of(sharedKey), r1.asCallback());
            val s2 = broker.open("s2", Set.of(freshKey), r2.asCallback());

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

            try (val first = broker.open("alice", Set.of(alice), new Recorder(Set.of(alice)).asCallback());
                    val second = broker.open("alice again", Set.of(aliceAgain),
                            new Recorder(Set.of(aliceAgain)).asCallback())) {
                val openedForEqualSecrets = ControllablePip.STREAMS.size();
                try (val third = broker.open("bob", Set.of(bob), new Recorder(Set.of(bob)).asCallback())) {
                    val openedForAnotherSubscriptionSecret = ControllablePip.STREAMS.size();
                    try (val fourth = broker.open("other", Set.of(otherPdpSecret),
                            new Recorder(Set.of(otherPdpSecret)).asCallback())) {
                        assertThat(List.of(openedForEqualSecrets, openedForAnotherSubscriptionSecret,
                                ControllablePip.STREAMS.size())).containsExactly(1, 2, 3);
                    }
                }
            }
        }

        @Test
        @DisplayName("a fresh read keeps its own poll interval")
        void whenFreshReadThenPolledAtItsOwnInterval() {
            CountingPip.READS.set(0);
            broker.load(new CountingPip());
            val freshKey = envKey("counting.reads", true);
            val recorder = new Recorder(Set.of(freshKey));

            try (val sub = broker.open("s1", Set.of(freshKey), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(recorder.snapshots)
                        .anySatisfy(snapshot -> assertThat(snapshot.get(freshKey).value()).isEqualTo(Value.of(2))));
            }
        }
    }

    @Nested
    @DisplayName("Errors and missing PIPs")
    class ErrorsAndMissing {

        @Test
        @DisplayName("invocation with no loaded PIP yields UNDEFINED immediately")
        void whenNoLoadedPipThenUndefinedImmediately() {
            val key      = envKey("nothing.here");
            val recorder = new Recorder(Set.of(key));

            try (val sub = broker.open("s1", Set.of(key), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                assertThat(valueFor(key, recorder, 0)).isEqualTo(Value.UNDEFINED);
            }
        }
    }

    @Nested
    @DisplayName("Hot-unload during a live subscription")
    class HotUnload {

        @Test
        @DisplayName("PIP unload while consumer subscribed publishes UNDEFINED to mailbox")
        void whenUnloadDuringSubscriptionThenUndefinedDelivered() {
            val handle   = broker.load(new ControllablePip());
            val key      = envKey("ctrl.latest");
            val recorder = new Recorder(Set.of(key));
            val sub      = broker.open("s1", Set.of(key), recorder.asCallback());

            ControllablePip.emitToAll(Value.of("v1"));
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
            val before = recorder.snapshots.size();

            handle.unload();

            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.snapshots.size()).isGreaterThan(before));
            val last = recorder.snapshots.get(recorder.snapshots.size() - 1).get(key).value();
            assertThat(last).isEqualTo(Value.UNDEFINED);

            sub.close();
        }
    }

    @Nested
    @DisplayName("Hot-swap preserves mailbox")
    class HotSwap {

        @Test
        @DisplayName("swap with same attribute does NOT publish a transient ErrorValue to the mailbox")
        void whenSwappingSameShapeThenNoTransientError() {
            val v1       = broker.load(new ControllablePip());
            val key      = envKey("ctrl.latest");
            val recorder = new Recorder(Set.of(key));
            val sub      = broker.open("s1", Set.of(key), recorder.asCallback());

            ControllablePip.emitToAll(Value.of("v1"));
            Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));

            broker.swap(v1, new ControllablePip());

            ControllablePip.emitToAll(Value.of("v2"));
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(recorder.snapshots)
                    .anySatisfy(s -> assertThat(s.get(key).value()).isEqualTo(Value.of("v2"))));

            for (val snap : recorder.snapshots) {
                assertThat(snap.get(key).value()).isNotInstanceOf(ErrorValue.class);
            }

            sub.close();
        }
    }

    @Nested
    @DisplayName("Subscription and broker close")
    class CloseLifecycle {

        @Test
        @DisplayName("closing the only consumer of a backing tears it down (refcount=0)")
        void whenLastConsumerClosesThenBackingTornDown() {
            broker.load(new ControllablePip());
            val key      = envKey("ctrl.latest");
            val recorder = new Recorder(Set.of(key));

            val sub = broker.open("s1", Set.of(key), recorder.asCallback());
            assertThat(ControllablePip.STREAMS).hasSize(1);

            sub.close();

            val recorder2 = new Recorder(Set.of(key));
            val sub2      = broker.open("s2", Set.of(key), recorder2.asCallback());
            assertThat(ControllablePip.STREAMS).hasSizeGreaterThanOrEqualTo(2);
            sub2.close();
        }

        @Test
        @DisplayName("Subscription.close is idempotent")
        void whenSubscriptionClosedTwiceThenOk() {
            broker.load(new ConstantPip());
            val sub = broker.open("s1", Set.of(envKey("constant.value")), s -> Set.of(envKey("constant.value")));

            sub.close();
            sub.close();
        }

        @Test
        @DisplayName("Broker.close releases all subscriptions and backings")
        void whenStoreCloseThenEverythingReleased() {
            broker.load(new ControllablePip());
            val key      = envKey("ctrl.latest");
            val recorder = new Recorder(Set.of(key));
            broker.open("s1", Set.of(key), recorder.asCallback());

            broker.close();
            broker.close(); // idempotent
        }
    }

    @Nested
    @DisplayName("Stream completion")
    class StreamCompletion {

        @Test
        @DisplayName("PIP stream completes after first emission; mailbox value persists")
        void whenStreamCompletesThenLastValueRetained() {
            broker.load(new ConstantPip());
            val key      = envKey("constant.value");
            val recorder = new Recorder(Set.of(key));

            try (val sub = broker.open("s1", Set.of(key), recorder.asCallback())) {
                Awaitility.await().atMost(Duration.ofSeconds(2))
                        .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));
                Awaitility.await().pollDelay(Duration.ofMillis(100)).atMost(Duration.ofMillis(200))
                        .untilAsserted(() -> {
                            val last = recorder.snapshots.get(recorder.snapshots.size() - 1).get(key).value();
                            assertThat(last).isEqualTo(Value.of("constant"));
                        });
            }
        }
    }

    @Nested
    @DisplayName("Threading: per-consumer callback serialization")
    class Threading {

        @Test
        @DisplayName("rapid pushes to one backing fire the consumer's callback serially (never concurrently)")
        void whenRapidPushesThenCallbackNeverConcurrent() {
            broker.load(new ControllablePip());
            val key                 = envKey("ctrl.latest");
            val concurrentEntries   = new AtomicInteger();
            val maxConcurrent       = new AtomicInteger();
            val concurrencyDetected = new AtomicBoolean(false);

            try (val sub = broker.open("s1", Set.of(key), snapshot -> {
                val cur = concurrentEntries.incrementAndGet();
                if (cur > 1) {
                    concurrencyDetected.set(true);
                }
                maxConcurrent.accumulateAndGet(cur, Math::max);
                try {
                    simulateSlowCallback(5);
                } finally {
                    concurrentEntries.decrementAndGet();
                }
                return Set.of(key);
            })) {
                for (int i = 0; i < 50; i++) {
                    ControllablePip.emitToAll(Value.of(i));
                }
                // Wait until at least one callback has been observed AND the dispatcher
                // has quiesced. Without the "fired >= 1" gate, the await would return
                // immediately because concurrentEntries starts at 0. That would race the test
                // against the very first callback dispatch.
                Awaitility.await().atMost(Duration.ofSeconds(10))
                        .until(() -> maxConcurrent.get() >= 1 && concurrentEntries.get() == 0);
            }

            assertThat(concurrencyDetected).isFalse();
            assertThat(maxConcurrent.get()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Snapshot freshness")
    class SnapshotFreshness {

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
                + "not when the snapshot is read")
        void whenValuesArriveAtDifferentTimesThenEachStampedAtItsArrival() {
            val firstArrival  = Instant.parse("2026-01-01T00:00:00Z");
            val secondArrival = firstArrival.plusSeconds(300);
            val clock         = new SettableClock(firstArrival);

            try (val freshnessBroker = new PolicyInformationPointAttributeBroker(null, clock)) {
                freshnessBroker.load(new ControllablePip());
                val key      = envKey("ctrl.latest");
                val recorder = new Recorder(Set.of(key));

                try (val sub = freshnessBroker.open("freshness", Set.of(key), recorder.asCallback())) {
                    ControllablePip.emitToAll(Value.of("v1"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(1));

                    clock.set(secondArrival);
                    ControllablePip.emitToAll(Value.of("v2"));
                    Awaitility.await().atMost(Duration.ofSeconds(2))
                            .untilAsserted(() -> assertThat(recorder.snapshots).hasSizeGreaterThanOrEqualTo(2));

                    assertThat(recorder.snapshots.get(0).get(key).timestamp()).isEqualTo(firstArrival);
                    assertThat(recorder.snapshots.get(1).get(key).timestamp()).isEqualTo(secondArrival);
                }
            }
        }
    }

    @Nested
    @DisplayName("Catalog mutation racing broker close")
    class CatalogMutationRacingClose {

        @Test
        @DisplayName("a load that promotes a live invocation while the broker is concurrently closed "
                + "must not leak the promoted replacement's pump and PIP stream")
        void whenLoadPromotionRacesCloseThenReplacementNotLeaked() throws InterruptedException {
            PromoteRacePip.reset();
            val fallback     = new InMemoryAttributeRepository();
            val racingBroker = new PolicyInformationPointAttributeBroker(fallback);

            // The unmatched "promote.target" invocation becomes a live
            // repository-backed attribute subscription, eligible for promotion when
            // PromoteRacePip is loaded.
            val key      = envKey("promote.target");
            val recorder = new Recorder(Set.of(key));
            racingBroker.open("s1", Set.of(key), recorder.asCallback());

            // load() promotes the live invocation. Its synchronous first open
            // blocks so close() wins the race before migrate() runs.
            val loader = new Thread(() -> racingBroker.load(new PromoteRacePip()));
            loader.start();

            assertThat(PromoteRacePip.REACHED_OPEN.await(2, TimeUnit.SECONDS)).isTrue();
            racingBroker.close();
            PromoteRacePip.PROCEED_GATE.countDown();
            loader.join(2000);
            fallback.close();

            assertThat(loader.isAlive()).isFalse();
            Awaitility.await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(PromoteRacePip.replacement()).isNotNull();
                assertThat(PromoteRacePip.STREAM_CLOSED)
                        .as("promoted replacement's PIP stream must be closed, not leaked").isTrue();
            });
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
     * values to all currently open backing subscriptions.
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
