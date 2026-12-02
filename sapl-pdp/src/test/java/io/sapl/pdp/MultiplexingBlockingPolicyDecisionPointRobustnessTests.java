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
package io.sapl.pdp;

import static io.sapl.api.test.pdp.PdpTestHelper.configuration;
import static io.sapl.api.test.pdp.PdpTestHelper.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.ast.Outcome;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.compiler.document.PureVoter;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.compiler.pdp.PdpVoterMetadata;
import io.sapl.pdp.configuration.PdpUpdateEvent;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.plugins.PluginsBundle;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteResult;
import io.sapl.compiler.expressions.AttributeCompiler;
import io.sapl.util.ManualAttributeBroker;
import java.time.Duration;
import static org.awaitility.Awaitility.await;
import lombok.SneakyThrows;
import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("MultiplexingBlockingPolicyDecisionPoint robustness")
class MultiplexingBlockingPolicyDecisionPointRobustnessTests {

    private static final AuthorizationSubscription SUB = subscription("subject", "action", "resource");

    @Mock
    private FunctionBroker functionBroker;

    @Nested
    @DisplayName("listener isolation (L19)")
    class ListenerIsolationTests {

        @Test
        @DisplayName("a listener that throws a runtime exception is isolated and the rest still run")
        void whenListenerThrowsRuntimeExceptionThenIsolatedAndOthersStillRun() {
            val secondRan = new AtomicBoolean(false);
            val throwing  = (SubscriptionLifecycleListener) failingOnSubscribe(new IllegalStateException("boom"));
            val recording = recordingOnSubscribe(secondRan);

            MultiplexingBlockingPolicyDecisionPoint.notifyOnSubscribe(List.of(throwing, recording), "id", SUB, "pdp");

            assertThat(secondRan).isTrue();
        }

        @Test
        @DisplayName("a fatal VirtualMachineError from a listener is never swallowed")
        void whenListenerThrowsVirtualMachineErrorThenPropagates() {
            val fatal     = (SubscriptionLifecycleListener) failingOnSubscribe(new StackOverflowError());
            val listeners = List.of(fatal);

            assertThatThrownBy(
                    () -> MultiplexingBlockingPolicyDecisionPoint.notifyOnSubscribe(listeners, "id", SUB, "pdp"))
                    .isInstanceOf(StackOverflowError.class);
        }

        @Test
        @DisplayName("a fatal VirtualMachineError on unsubscribe is never swallowed")
        void whenUnsubscribeListenerThrowsVirtualMachineErrorThenPropagates() {
            val fatal     = new SubscriptionLifecycleListener() {
                              @Override
                              public void onSubscribe(String subscriptionId, AuthorizationSubscription sub,
                                      String pdpId) {
                                  // no-op
                              }

                              @Override
                              public void onUnsubscribe(String subscriptionId) {
                                  throw new OutOfMemoryError();
                              }
                          };
            val listeners = List.<SubscriptionLifecycleListener>of(fatal);

            assertThatThrownBy(() -> MultiplexingBlockingPolicyDecisionPoint.notifyOnUnsubscribe(listeners, "id"))
                    .isInstanceOf(OutOfMemoryError.class);
        }

        private SubscriptionLifecycleListener failingOnSubscribe(Throwable toThrow) {
            return new SubscriptionLifecycleListener() {
                @Override
                public void onSubscribe(String subscriptionId, AuthorizationSubscription sub, String pdpId) {
                    sneakyThrow(toThrow);
                }

                @Override
                public void onUnsubscribe(String subscriptionId) {
                    // no-op
                }
            };
        }

        private SubscriptionLifecycleListener recordingOnSubscribe(AtomicBoolean flag) {
            return new SubscriptionLifecycleListener() {
                @Override
                public void onSubscribe(String subscriptionId, AuthorizationSubscription sub, String pdpId) {
                    flag.set(true);
                }

                @Override
                public void onUnsubscribe(String subscriptionId) {
                    // no-op
                }
            };
        }

        @SuppressWarnings("unchecked")
        private <E extends Throwable> void sneakyThrow(Throwable t) throws E {
            throw (E) t;
        }
    }

    @Nested
    @DisplayName("multi-subscription lifecycle notification (L21)")
    class MultiSubscriptionLifecycleTests {

        private static final CombiningAlgorithm DENY_UNLESS_PERMIT = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT,
                DefaultDecision.DENY, ErrorHandling.PROPAGATE);

        @Test
        @DisplayName("decideAll fires one onSubscribe and one onUnsubscribe per contained subscription")
        void whenDecideAllThenListenerNotifiedPerContainedSubscription() throws Exception {
            val recording      = new RecordingListener(2);
            val components     = PolicyDecisionPointBuilder.withoutDefaults()
                    .withSubscriptionLifecycleListener(recording).build();
            val pdpVoterSource = components.pdpVoterSource();
            val pdp            = new MultiplexingBlockingPolicyDecisionPoint(pdpVoterSource,
                    components.attributeBroker(), new ThreadLocalRandomIdFactory());
            pdpVoterSource.loadConfiguration(configuration(DENY_UNLESS_PERMIT, """
                    policy "permit cultists" permit subject == "cultist";
                    """));

            val multi = new MultiAuthorizationSubscription();
            multi.addSubscription("first", subscription("cultist", "summon", "deep_one"));
            multi.addSubscription("second", subscription("investigator", "summon", "deep_one"));

            try (val stream = pdp.decideAll(multi)) {
                assertThat(stream.awaitNext()).isNotNull();
                assertThat(recording.subscribed).hasSize(2);
            }

            assertThat(recording.unsubscribed.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Nested
    @DisplayName("fail-closed boundary (L20)")
    class FailClosedBoundaryTests {

        @Test
        @DisplayName("decideOnce degrades to INDETERMINATE when configuration lookup throws")
        void whenConfigurationLookupThrowsThenDecideOnceReturnsIndeterminate() {
            val source = mock(PdpVoterSource.class);
            when(source.getPlugins()).thenReturn(new PluginsBundle(functionBroker));
            when(source.getCurrentConfiguration(anyString())).thenThrow(new RuntimeException("boom"));
            val pdp = new MultiplexingBlockingPolicyDecisionPoint(source, mock(AttributeBroker.class),
                    new ThreadLocalRandomIdFactory());

            val decision = pdp.decideOnce(subscription("subject", "action", "resource"));

            assertThat(decision.decision()).isEqualTo(Decision.INDETERMINATE);
        }

        static Stream<Arguments> failingVoters() {
            return Stream.of(new IllegalStateException("exception"), new StackOverflowError("overflow"))
                    .flatMap(failure -> Stream.of(arguments(failure, (PureVoter) ctx -> sneakyThrow(failure)),
                            arguments(failure, (StreamVoter) ctx -> sneakyThrow(failure))));
        }

        @SneakyThrows
        private static <T> T sneakyThrow(Throwable failure) {
            throw failure;
        }

        @Timeout(10)
        @MethodSource("failingVoters")
        @ParameterizedTest(name = "{0}")
        @DisplayName("decisions degrade to INDETERMINATE and do not hang when a voter throws")
        void whenVoterThrowsThenDecisionsAreIndeterminateWithoutHanging(Throwable failure, Voter voter)
                throws Exception {
            val pdpId    = "test-pdp";
            val metadata = new PdpVoterMetadata("t", pdpId, "cfg", null, Outcome.PERMIT_OR_DENY, false);
            val compiled = new CompiledPdp(metadata, voter, null, new PluginsBundle(mock(FunctionBroker.class)));
            val source   = mock(PdpVoterSource.class);
            when(source.getPlugins()).thenReturn(new PluginsBundle(functionBroker));
            when(source.getCurrentConfiguration(pdpId)).thenReturn(Optional.of(compiled));
            doAnswer(invocation -> {
                Consumer<PdpUpdateEvent> listener = invocation.getArgument(1);
                listener.accept(new PdpUpdateEvent.Voter(pdpId, compiled));
                return null;
            }).when(source).subscribeToUpdates(eq(pdpId), any());
            val pdp   = new MultiplexingBlockingPolicyDecisionPoint(source, mock(AttributeBroker.class),
                    new ThreadLocalRandomIdFactory());
            val multi = new MultiAuthorizationSubscription();
            multi.addSubscription("id", SUB);

            assertThat(pdp.decideOnce(SUB, pdpId).decision()).isEqualTo(Decision.INDETERMINATE);
            try (val single = pdp.decide(SUB, pdpId);
                    val all = pdp.decideAll(multi, pdpId);
                    val traced = pdp.gatherVotes(SUB, pdpId)) {
                assertThat(single.awaitNext().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(all.awaitNext().getDecision("id").decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(traced.awaitNext()).isNotNull();
            }
        }
    }

    @Nested
    @Timeout(10)
    @DisplayName("recovery after an evaluation that throws")
    class RecoveryAfterAFailingEvaluation {

        private static final String                    PDP_ID     = "test-pdp";
        private static final Value                     POISON     = Value.of("poison");
        private static final AttributeFinderInvocation DEPENDENCY = new AttributeFinderInvocation(PDP_ID, "test.value",
                List.of(), AttributeCompiler.DEFAULT_OPTIONS,
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));

        private final ManualAttributeBroker broker = new ManualAttributeBroker();

        /** Permits for every value of its attribute but one, for which it throws. */
        private MultiplexingBlockingPolicyDecisionPoint pdpThatThrowsOnPoison() {
            val         metadata = new PdpVoterMetadata("t", PDP_ID, "cfg", null, Outcome.PERMIT_OR_DENY, false);
            StreamVoter voter    = ctx -> {
                                     val attributeDependencies = new AttributeDependencies();
                                     attributeDependencies.add(DEPENDENCY,
                                             new Occurrence(new SourceLocation("test.sapl", null, 0, 0, 1, 1)));
                                     val binding = ctx.attributeBindings().get(DEPENDENCY);
                                     if (binding == null) {
                                         return new VoteResult(null, attributeDependencies);
                                     }
                                     if (POISON.equals(binding.value())) {
                                         throw new IllegalStateException("poison");
                                     }
                                     return new VoteResult(Vote.combinedVote(AuthorizationDecision.PERMIT, metadata,
                                             List.of(), Outcome.PERMIT), attributeDependencies);
                                 };
            val         compiled = new CompiledPdp(metadata, voter, null,
                    new PluginsBundle(mock(FunctionBroker.class)));
            val         source   = mock(PdpVoterSource.class);
            when(source.getPlugins()).thenReturn(new PluginsBundle(functionBroker));
            doAnswer(invocation -> {
                Consumer<PdpUpdateEvent> listener = invocation.getArgument(1);
                listener.accept(new PdpUpdateEvent.Voter(PDP_ID, compiled));
                return null;
            }).when(source).subscribeToUpdates(eq(PDP_ID), any());
            return new MultiplexingBlockingPolicyDecisionPoint(source, broker, new ThreadLocalRandomIdFactory());
        }

        @Test
        @DisplayName("a decision is INDETERMINATE for the value that makes the evaluation throw and follows the next value again")
        void whenAnEvaluationThrowsThenTheDecisionFollowsTheNextValueAgain() throws Exception {
            try (val decisions = pdpThatThrowsOnPoison().decide(SUB, PDP_ID)) {
                await().atMost(Duration.ofSeconds(5)).until(() -> broker.opened.get() == 1);
                broker.deliver(DEPENDENCY, Value.TRUE);
                val first = decisions.awaitNext().decision();
                broker.deliver(DEPENDENCY, POISON);
                val failed = decisions.awaitNext().decision();
                broker.deliver(DEPENDENCY, Value.FALSE);
                val recovered = decisions.awaitNext().decision();

                assertThat(List.of(first, failed, recovered)).containsExactly(Decision.PERMIT, Decision.INDETERMINATE,
                        Decision.PERMIT);
            }
        }

        @Test
        @DisplayName("a multi-subscription is INDETERMINATE for the value that makes an evaluation throw and follows the next value again")
        void whenAnEvaluationOfAMultiSubscriptionThrowsThenItsDecisionsFollowTheNextValueAgain() throws Exception {
            val multi = new MultiAuthorizationSubscription();
            multi.addSubscription("id", SUB);
            try (val decisions = pdpThatThrowsOnPoison().decideAll(multi, PDP_ID)) {
                await().atMost(Duration.ofSeconds(5)).until(() -> broker.opened.get() == 1);
                broker.deliver(DEPENDENCY, Value.TRUE);
                val first = decisions.awaitNext().getDecision("id").decision();
                broker.deliver(DEPENDENCY, POISON);
                val failed = decisions.awaitNext().getDecision("id").decision();
                broker.deliver(DEPENDENCY, Value.FALSE);
                val recovered = decisions.awaitNext().getDecision("id").decision();

                assertThat(List.of(first, failed, recovered)).containsExactly(Decision.PERMIT, Decision.INDETERMINATE,
                        Decision.PERMIT);
            }
        }
    }

    private static final class RecordingListener implements SubscriptionLifecycleListener {

        private final List<String>   subscribed = new CopyOnWriteArrayList<>();
        private final CountDownLatch unsubscribed;

        private RecordingListener(int expectedUnsubscribes) {
            this.unsubscribed = new CountDownLatch(expectedUnsubscribes);
        }

        @Override
        public void onSubscribe(String subscriptionId, AuthorizationSubscription sub, String pdpId) {
            subscribed.add(subscriptionId);
        }

        @Override
        public void onUnsubscribe(String subscriptionId) {
            unsubscribed.countDown();
        }
    }

    @Nested
    @DisplayName("configuration-swap generation guard (run2-069/070)")
    class GenerationGuardTests {

        @SuppressWarnings("unchecked")
        private static void latchIfCurrent(ReentrantLock lock, AtomicLong generation, long myGen, Consumer<Object> sink,
                Object value) throws Exception {
            final Method method = MultiplexingBlockingPolicyDecisionPoint.class.getDeclaredMethod("latchIfCurrent",
                    ReentrantLock.class, AtomicLong.class, long.class, Consumer.class, Object.class);
            method.setAccessible(true);
            method.invoke(null, lock, generation, myGen, (Consumer<Object>) sink, value);
        }

        @Test
        @DisplayName("a value from the current configuration generation is latched")
        void whenGenerationIsCurrentThenValueLatched() throws Exception {
            var received = new ArrayList<>();

            latchIfCurrent(new ReentrantLock(), new AtomicLong(3), 3L, received::add, "decision");

            assertThat(received).containsExactly("decision");
        }

        @Test
        @DisplayName("a value from a superseded generation is dropped, so a stale decision never latches")
        void whenGenerationSupersededThenValueDropped() throws Exception {
            var received = new ArrayList<>();

            latchIfCurrent(new ReentrantLock(), new AtomicLong(5), 4L, received::add, "stale-decision");

            assertThat(received).isEmpty();
        }
    }
}
