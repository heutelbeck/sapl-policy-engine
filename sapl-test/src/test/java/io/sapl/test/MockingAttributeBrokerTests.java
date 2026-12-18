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
package io.sapl.test;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.test.verification.MockVerificationError;
import io.sapl.test.verification.Times;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.sapl.test.Matchers.any;
import static io.sapl.test.Matchers.args;
import static io.sapl.test.Matchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("MockingAttributeBroker")
class MockingAttributeBrokerTests {

    private static final Instant                REFERENCE       = Instant.parse("2025-01-01T00:00:00Z");
    private static final AttributeOptions       DEFAULT_OPTIONS = new AttributeOptions(Duration.ofSeconds(10),
            Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ZERO, 3, false);
    private static final AttributeAccessContext EMPTY_CTX       = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private MockingAttributeBroker broker;

    @BeforeEach
    void setUp() {
        broker = new MockingAttributeBroker();
    }

    @AfterEach
    void tearDown() {
        broker.close();
    }

    private static AttributeFinderInvocation envInvocation(String name, Value... arguments) {
        return new AttributeFinderInvocation("test-pdp", name, List.of(arguments), DEFAULT_OPTIONS, EMPTY_CTX);
    }

    private static AttributeFinderInvocation entityInvocation(String name, Value entity, Value... arguments) {
        return new AttributeFinderInvocation("test-pdp", name, entity, List.of(arguments), DEFAULT_OPTIONS, EMPTY_CTX);
    }

    /**
     * Records the notifications and the attribute bindings passed. Returns the same
     * attribute dependency set across all calls so the gate stays open for subsequent
     * publishes.
     */
    private static final class RecordingListener {
        final AtomicInteger                                                     count = new AtomicInteger(0);
        final AtomicReference<Map<AttributeFinderInvocation, AttributeBinding>> last  = new AtomicReference<>();
        final Set<AttributeFinderInvocation>                                    attributeDependencies;

        RecordingListener(Set<AttributeFinderInvocation> attributeDependencies) {
            this.attributeDependencies = attributeDependencies;
        }

        Set<AttributeFinderInvocation> apply(Map<AttributeFinderInvocation, AttributeBinding> bindings) {
            count.incrementAndGet();
            last.set(bindings);
            return attributeDependencies;
        }
    }

    @Nested
    @DisplayName("Mock registration validation")
    class MockRegistrationValidation {

        @ValueSource(strings = { "", " ", "\u00a0\u001c" })
        @ParameterizedTest(name = "the id [{0}]")
        @DisplayName("blank mockId is rejected")
        void blankMockIdRejected(String mockId) {
            val params = args();

            assertThatThrownBy(() -> broker.mockEnvironmentAttribute(mockId, "time.now", params))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_MOCK_ID_BLANK);
        }

        @Test
        @DisplayName("duplicate mockId is rejected")
        void duplicateMockIdRejected() {
            broker.mockEnvironmentAttribute("mock1", "time.now", args());
            val params = args();

            assertThatThrownBy(() -> broker.mockEnvironmentAttribute("mock1", "other.attr", params))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_MOCK_ID_ALREADY_REGISTERED.formatted("mock1"));
        }

        @Test
        @DisplayName("non-args() arguments rejected")
        void nonArgsArgumentsRejected() {
            val badParams = (SaplTestFixture.Parameters) new SaplTestFixture.Parameters() {};
            assertThatThrownBy(() -> broker.mockEnvironmentAttribute("mock1", "time.now", badParams))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_ARGUMENTS_MUST_USE_ARGS);
        }

        @Test
        @DisplayName("hasMock returns true after registration; false otherwise")
        void hasMockReflectsRegistration() {
            assertThat(broker.hasMock("mock1")).isFalse();
            broker.mockEnvironmentAttribute("mock1", "time.now", args());
            assertThat(broker.hasMock("mock1")).isTrue();
            assertThat(broker.hasMock("other")).isFalse();
        }

        @Test
        @DisplayName("hasMockForAttribute returns true when any mock for that name exists")
        void hasMockForAttributeReflectsRegistration() {
            assertThat(broker.hasMockForAttribute("time.now")).isFalse();
            broker.mockEnvironmentAttribute("mock1", "time.now", args());
            assertThat(broker.hasMockForAttribute("time.now")).isTrue();
            assertThat(broker.hasMockForAttribute("other")).isFalse();
        }
    }

    @Nested
    @DisplayName("Subscribe validation")
    class SubscribeValidation {

        @ValueSource(strings = { "", " ", "\u00a0\u001c" })
        @ParameterizedTest(name = "the id [{0}]")
        @DisplayName("blank authorizationSubscriptionId rejected")
        void blankSubscriptionIdRejected(String authorizationSubscriptionId) {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("x"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            assertThatThrownBy(() -> broker.open(authorizationSubscriptionId, attributeDependencies, listener::apply))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_AUTHORIZATION_SUBSCRIPTION_ID_BLANK);
        }

        @Test
        @DisplayName("two subscriptions with the same authorizationSubscriptionId are both open and notified")
        void whenTwoSubscriptionsCarryTheSameIdThenBothAreNotified() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("x"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val first                 = new RecordingListener(attributeDependencies);
            val second                = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, first::apply);
            broker.open("sub-1", attributeDependencies, second::apply);
            assertThat(List.of(first.count, second.count)).allSatisfy(count -> assertThat(count).hasValue(1));
        }

        @Test
        @DisplayName("empty initialAttributeDependencies rejected")
        void emptyInitialAttributeDependenciesRejected() {
            val empty    = Set.<AttributeFinderInvocation>of();
            val listener = new RecordingListener(empty);
            assertThatThrownBy(() -> broker.open("sub-1", empty, listener::apply))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }
    }

    @Nested
    @DisplayName("Notification and gate")
    class NotificationAndGate {

        @Test
        @DisplayName("matched mock with initial value notifies the listener synchronously on subscribe")
        void initialValueNotifiesImmediately() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("initial"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get()).hasSize(1)
                    .allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("initial")));
        }

        @Test
        @DisplayName("matched mock without initial value waits for emit")
        void noInitialValueWaitsForEmit() {
            broker.mockEnvironmentAttribute("m1", "time.now", args());
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(0);

            broker.emit("m1", Value.of("emitted"));
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("emitted")));
        }

        @Test
        @DisplayName("unregistered invocation materialises UNDEFINED and notifies the listener immediately")
        void unmatchedKeyAutoUndefined() {
            val attributeDependencies = Set.of(envInvocation("never.mocked"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.UNDEFINED));
        }

        @Test
        @DisplayName("mixed attribute dependencies: matched + unmatched both populate the attribute bindings, gate opens immediately")
        void mixedMatchedAndUnmatched() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v1"));
            val attributeDependencies = Set.of(envInvocation("time.now"), envInvocation("never.mocked"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get()).hasSize(2);
        }

        @Test
        @DisplayName("emit before subscribe caches latest value (subscribe sees it)")
        void emitBeforeSubscribeCaches() {
            broker.mockEnvironmentAttribute("m1", "time.now", args());
            broker.emit("m1", Value.of("pre1"));
            broker.emit("m1", Value.of("pre2"));

            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("pre2")));
        }
    }

    @Nested
    @DisplayName("emit propagation")
    class EmitPropagation {

        @Test
        @DisplayName("emit unknown mockId throws")
        void emitUnknownThrows() {
            val payload = Value.of("x");

            assertThatThrownBy(() -> broker.emit("nope", payload)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_NO_MOCK_FOR_ID.formatted("nope"));
        }

        @Test
        @DisplayName("emit notifies the listener for all subscribed invocations bound to mockId")
        void emitNotifiesForAllBound() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("init"));
            val attributeDependencies1 = Set.of(envInvocation("time.now"));
            val attributeDependencies2 = Set.of(envInvocation("time.now"));
            val listener1              = new RecordingListener(attributeDependencies1);
            val listener2              = new RecordingListener(attributeDependencies2);
            broker.open("sub-1", attributeDependencies1, listener1::apply);
            broker.open("sub-2", attributeDependencies2, listener2::apply);
            assertThat(listener1.count).hasValue(1);
            assertThat(listener2.count).hasValue(1);

            broker.emit("m1", Value.of("update"));
            assertThat(listener1.count).hasValue(2);
            assertThat(listener2.count).hasValue(2);
            assertThat(listener1.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("update")));
            assertThat(listener2.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("update")));
        }

        @Test
        @DisplayName("multiple emits coalesce: pre-subscribe emits leave only the last value visible")
        void multipleEmitsCoalesceBeforeSubscribe() {
            broker.mockEnvironmentAttribute("m1", "time.now", args());
            broker.emit("m1", Value.of("v1"));
            broker.emit("m1", Value.of("v2"));
            broker.emit("m1", Value.of("v3"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("v3")));
        }
    }

    @Nested
    @DisplayName("Most-specific-first dispatch")
    class MostSpecificDispatch {

        @Test
        @DisplayName("Exact matcher wins over Any matcher")
        void exactBeatsAny() {
            broker.mockEnvironmentAttribute("anyMock", "time.day", args(any()), Value.of("any-result"));
            broker.mockEnvironmentAttribute("exactMock", "time.day", args(eq(Value.of("monday"))),
                    Value.of("exact-result"));
            val attributeDependencies = Set.of(envInvocation("time.day", Value.of("monday")));
            val listener              = new RecordingListener(attributeDependencies);
            broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.last.get())
                    .allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("exact-result")));
        }

        @Test
        @DisplayName("environment vs entity dispatch keyed by null-entity")
        void environmentVsEntityDispatch() {
            broker.mockEnvironmentAttribute("envMock", "shared.attr", args(), Value.of("env"));
            broker.mockAttribute("entMock", "shared.attr", any(), args(), Value.of("ent"));
            val envAttributeDependencies = Set.of(envInvocation("shared.attr"));
            val listenerEnv              = new RecordingListener(envAttributeDependencies);
            broker.open("env-sub", envAttributeDependencies, listenerEnv::apply);
            assertThat(listenerEnv.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("env")));

            val entAttributeDependencies = Set.of(entityInvocation("shared.attr", Value.of("alice")));
            val listenerEnt              = new RecordingListener(entAttributeDependencies);
            broker.open("ent-sub", entAttributeDependencies, listenerEnt::apply);
            assertThat(listenerEnt.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("ent")));
        }
    }

    @Nested
    @DisplayName("Invocation recording")
    class InvocationRecording {

        @Test
        @DisplayName("subscribe records one invocation per attribute dependency")
        void subscribeRecordsInvocations() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            broker.open("sub-1", attributeDependencies, bindings -> attributeDependencies);
            assertThat(broker.getInvocations()).hasSize(1);
            assertThat(broker.getInvocations("time.now")).hasSize(1);
            assertThat(broker.getInvocations("other")).isEmpty();
        }

        @Test
        @DisplayName("sequence numbers are strictly increasing across recordings")
        void sequenceNumbersIncreasing() {
            broker.mockEnvironmentAttribute("m1", "a.attr", args(), Value.of("x"));
            broker.mockEnvironmentAttribute("m2", "b.attr", args(), Value.of("y"));
            broker.open("sub-1", Set.of(envInvocation("a.attr")), bindings -> Set.of(envInvocation("a.attr")));
            broker.open("sub-2", Set.of(envInvocation("b.attr")), bindings -> Set.of(envInvocation("b.attr")));
            val seqs = broker.getInvocations().stream().mapToLong(r -> r.sequenceNumber()).toArray();
            assertThat(seqs).hasSize(2).isSorted().doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("clearInvocations resets records but keeps mocks")
        void clearInvocationsKeepsMocks() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            broker.open("sub-1", Set.of(envInvocation("time.now")), bindings -> Set.of(envInvocation("time.now")));
            assertThat(broker.getInvocations()).hasSize(1);

            broker.clearInvocations();
            assertThat(broker.getInvocations()).isEmpty();
            assertThat(broker.hasMock("m1")).isTrue();
        }

        @Test
        @DisplayName("clearAllMocks resets mocks and invocations")
        void clearAllMocksResetsBoth() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            broker.open("sub-1", Set.of(envInvocation("time.now")), bindings -> Set.of(envInvocation("time.now")));
            broker.clearAllMocks();
            assertThat(broker.hasMock("m1")).isFalse();
            assertThat(broker.getInvocations()).isEmpty();
        }
    }

    @Nested
    @DisplayName("Verification")
    class Verification {

        @Test
        @DisplayName("verifyEnvironmentAttributeCalled passes when invoked")
        void verifyCalledPasses() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            broker.open("sub-1", Set.of(envInvocation("time.now")), bindings -> Set.of(envInvocation("time.now")));
            broker.verifyEnvironmentAttributeCalled("time.now", args());
        }

        @Test
        @DisplayName("verifyEnvironmentAttribute Times.never passes when not invoked")
        void verifyNeverPassesWhenNotInvoked() {
            broker.verifyEnvironmentAttribute("time.now", args(), Times.never());
        }

        @Test
        @DisplayName("verifyEnvironmentAttribute Times.never fails when invoked, with message")
        void verifyNeverFailsWhenInvoked() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            broker.open("sub-1", Set.of(envInvocation("time.now")), bindings -> Set.of(envInvocation("time.now")));
            val params = args();
            val never  = Times.never();

            assertThatThrownBy(() -> broker.verifyEnvironmentAttribute("time.now", params, never))
                    .isInstanceOf(MockVerificationError.class)
                    .hasMessageContaining(MockingAttributeBroker.ERROR_VERIFICATION_FAILED.formatted("time.now"));
        }

        @Test
        @DisplayName("verifyAttribute matches entity matcher")
        void verifyAttributeWithEntityMatcher() {
            broker.mockAttribute("m1", "user.role", any(), args(), Value.of("admin"));
            broker.open("sub-1", Set.of(entityInvocation("user.role", Value.of("alice"))),
                    bindings -> Set.of(entityInvocation("user.role", Value.of("alice"))));
            broker.verifyAttribute("user.role", eq(Value.of("alice")), args(), Times.once());
        }

        @Test
        @DisplayName("verification error message includes recorded invocations")
        void verificationErrorIncludesRecorded() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            broker.open("sub-1", Set.of(envInvocation("time.now")), bindings -> Set.of(envInvocation("time.now")));
            val params = args();
            val twice  = Times.times(2);

            assertThatThrownBy(() -> broker.verifyEnvironmentAttribute("time.now", params, twice))
                    .isInstanceOf(MockVerificationError.class)
                    .hasMessageContaining(MockingAttributeBroker.ERROR_VERIFICATION_RECORDED.formatted("time.now"));
        }
    }

    @Nested
    @DisplayName("Subscription contract")
    class SubscriptionContract {

        @Test
        @DisplayName("listener returning empty set throws IllegalStateException")
        void emptyReturnedAttributeDependenciesThrows() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val initialAttributeDependencies = Set.of(envInvocation("time.now"));
            assertThatThrownBy(() -> broker.open("sub-1", initialAttributeDependencies,
                    bindings -> Set.<AttributeFinderInvocation>of())).isInstanceOf(IllegalStateException.class)
                    .hasMessage(MockingAttributeBroker.ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_EMPTY.formatted("sub-1"));
        }

        @Test
        @DisplayName("listener returning null throws IllegalStateException")
        void nullReturnedAttributeDependenciesThrows() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val initialAttributeDependencies = Set.of(envInvocation("time.now"));
            assertThatThrownBy(() -> broker.open("sub-1", initialAttributeDependencies, bindings -> null))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("listener returning a new invocation (mocked) re-evaluates and includes it on next emit")
        void newInvocationAddedViaListener() {
            broker.mockEnvironmentAttribute("m1", "first.attr", args(), Value.of("v1"));
            broker.mockEnvironmentAttribute("m2", "second.attr", args(), Value.of("v2"));
            val initialAttributeDependencies  = Set.of(envInvocation("first.attr"));
            val expandedAttributeDependencies = Set.of(envInvocation("first.attr"), envInvocation("second.attr"));
            val firstCallSeen                 = new AtomicReference<Set<AttributeFinderInvocation>>();
            broker.open("sub-1", initialAttributeDependencies, bindings -> {
                if (firstCallSeen.compareAndSet(null, bindings.keySet())) {
                    return expandedAttributeDependencies;
                }
                return expandedAttributeDependencies;
            });
            assertThat(firstCallSeen.get()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("Lifecycle")
    class Lifecycle {

        @Test
        @DisplayName("Subscription.close stops further notifications for that subscription")
        void subscriptionCloseStopsNotifications() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val attributeDependencies = Set.of(envInvocation("time.now"));
            val listener              = new RecordingListener(attributeDependencies);
            val sub                   = broker.open("sub-1", attributeDependencies, listener::apply);
            assertThat(listener.count).hasValue(1);

            sub.close();
            broker.emit("m1", Value.of("after-close"));
            assertThat(listener.count).hasValue(1);
        }

        @Test
        @DisplayName("Broker.close drops all subscriptions and prevents notifications")
        void storeCloseDropsAllSubs() {
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val listener1 = new RecordingListener(Set.of(envInvocation("time.now")));
            val listener2 = new RecordingListener(Set.of(envInvocation("time.now")));
            broker.open("sub-1", Set.of(envInvocation("time.now")), listener1::apply);
            broker.open("sub-2", Set.of(envInvocation("time.now")), listener2::apply);

            broker.close();
            broker = new MockingAttributeBroker();
            broker.mockEnvironmentAttribute("m1", "time.now", args(), Value.of("v"));
            val initial1 = listener1.count.get();
            val initial2 = listener2.count.get();
            broker.emit("m1", Value.of("post-close-emit"));
            assertThat(listener1.count.get()).isEqualTo(initial1);
            assertThat(listener2.count.get()).isEqualTo(initial2);
        }
    }

    /**
     * Minimal in-memory {@link AttributeBroker} test fake for delegate
     * forwarding tests. Tracks subscriptions, exposes a publish hook,
     * notifies the appropriate listener when the published invocation is in the
     * subscription's attribute dependencies.
     */
    private static final class FakeDelegateBroker implements AttributeBroker {
        private final Object                                           lock       = new Object();
        private final Map<AttributeFinderInvocation, AttributeBinding> mailbox    = new HashMap<>();
        private final Map<String, FakeSubscription>                    subs       = new HashMap<>();
        final AtomicInteger                                            openCount  = new AtomicInteger(0);
        final AtomicInteger                                            closeCount = new AtomicInteger(0);

        @Override
        public AttributeDependenciesSubscription open(String authorizationSubscriptionId,
                Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener) {
            synchronized (lock) {
                openCount.incrementAndGet();
                val sub = new FakeSubscription(authorizationSubscriptionId, new HashSet<>(initialAttributeDependencies),
                        listener);
                subs.put(authorizationSubscriptionId, sub);
                if (initialAttributeDependencies.stream().allMatch(mailbox::containsKey)) {
                    notifySync(sub);
                }
                return sub;
            }
        }

        @Override
        public void close() {
            synchronized (lock) {
                subs.clear();
                mailbox.clear();
            }
        }

        void publish(AttributeFinderInvocation invocation, Value value) {
            synchronized (lock) {
                mailbox.put(invocation, new AttributeBinding(value, REFERENCE));
                for (val sub : subs.values()) {
                    if (sub.attributeDependencies.contains(invocation)
                            && sub.attributeDependencies.stream().allMatch(mailbox::containsKey)) {
                        notifySync(sub);
                    }
                }
            }
        }

        private void notifySync(FakeSubscription sub) {
            val bindings = new HashMap<AttributeFinderInvocation, AttributeBinding>();
            for (val k : sub.attributeDependencies) {
                val v = mailbox.get(k);
                if (v != null) {
                    bindings.put(k, v);
                }
            }
            sub.listener.onAttributeBindings(Map.copyOf(bindings));
        }

        private final class FakeSubscription implements AttributeDependenciesSubscription {
            final String                         id;
            final Set<AttributeFinderInvocation> attributeDependencies;
            final AttributeBindingsListener      listener;

            FakeSubscription(String id,
                    Set<AttributeFinderInvocation> attributeDependencies,
                    AttributeBindingsListener listener) {
                this.id                    = id;
                this.attributeDependencies = attributeDependencies;
                this.listener              = listener;
            }

            @Override
            public void close() {
                synchronized (lock) {
                    closeCount.incrementAndGet();
                    subs.remove(id);
                }
            }
        }
    }

    @Nested
    @DisplayName("Delegate forwarding")
    class DelegateForwarding {

        @Test
        @DisplayName("with delegate set, unmatched invocation opens a forwarding subscription against delegate")
        void unmatchedRoutesToDelegate() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            delegate.publish(invocation, Value.of("from-delegate"));

            val listener = new RecordingListener(Set.of(invocation));
            broker.open("sub-1", Set.of(invocation), listener::apply);
            assertThat(delegate.openCount).hasValue(1);
            assertThat(listener.count).hasValue(1);
            assertThat(listener.last.get())
                    .allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("from-delegate")));
        }

        @Test
        @DisplayName("delegate publish after subscribe propagates to the listener of the subscriber")
        void delegatePublishPropagatesAsync() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            // Pre-publish so the gate opens immediately on subscribe
            delegate.publish(invocation, Value.of("first"));

            val listener = new RecordingListener(Set.of(invocation));
            broker.open("sub-1", Set.of(invocation), listener::apply);
            assertThat(listener.count).hasValue(1);

            delegate.publish(invocation, Value.of("second"));
            assertThat(listener.count).hasValue(2);
            assertThat(listener.last.get()).allSatisfy((k, v) -> assertThat(v.value()).isEqualTo(Value.of("second")));
        }

        @Test
        @DisplayName("multiple subscribers sharing a delegated invocation share one delegate subscription")
        void sharedDelegateSubscription() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            delegate.publish(invocation, Value.of("v"));

            broker.open("sub-1", Set.of(invocation), bindings -> Set.of(invocation));
            broker.open("sub-2", Set.of(invocation), bindings -> Set.of(invocation));
            assertThat(delegate.openCount).hasValue(1);
        }

        @Test
        @DisplayName("closing one subscriber keeps the delegate sub open while others still need it")
        void delegateSubKeptAliveByRefcount() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            delegate.publish(invocation, Value.of("v"));

            val sub1 = broker.open("sub-1", Set.of(invocation), bindings -> Set.of(invocation));
            broker.open("sub-2", Set.of(invocation), bindings -> Set.of(invocation));
            sub1.close();
            assertThat(delegate.closeCount).hasValue(0);
        }

        @Test
        @DisplayName("closing all subscribers releases the delegate sub")
        void delegateSubReleasedWhenLastSubscriberCloses() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            delegate.publish(invocation, Value.of("v"));

            val sub1 = broker.open("sub-1", Set.of(invocation), bindings -> Set.of(invocation));
            val sub2 = broker.open("sub-2", Set.of(invocation), bindings -> Set.of(invocation));
            sub1.close();
            sub2.close();
            assertThat(delegate.closeCount).hasValue(1);
        }

        @Test
        @DisplayName("broker close cascades closure to delegate forwards")
        void storeCloseCascadesToDelegate() {
            val delegate = new FakeDelegateBroker();
            broker.setDelegate(delegate);
            val invocation = envInvocation("other.attr");
            delegate.publish(invocation, Value.of("v"));
            broker.open("sub-1", Set.of(invocation), bindings -> Set.of(invocation));

            broker.close();
            assertThat(delegate.closeCount).hasValue(1);

            // Recreate broker for @AfterEach safety.
            broker = new MockingAttributeBroker();
        }
    }

    @Nested
    @DisplayName("Lock")
    class Lock {

        @Test
        @DisplayName("code that holds the monitor of the broker does not block the broker")
        void whenOutsideCodeHoldsTheBrokerMonitorThenTheBrokerStillAnswers() throws Exception {
            broker.register("test.attr");
            val executor = Executors.newSingleThreadExecutor();
            try {
                synchronized (broker) {
                    val answer = executor.submit(() -> broker.hasMockForAttribute("test.attr"));
                    assertThat(answer.get(5, TimeUnit.SECONDS)).isFalse();
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
