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
import static io.sapl.pdp.interceptors.ReportBuilderUtil.extractReport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.IdentifiableAuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.TracedDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.ast.Outcome;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.compiler.document.PureVoter;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.TracedVote;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteResult;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.expressions.AttributeCompiler;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.compiler.pdp.PdpVoterMetadata;
import io.sapl.pdp.configuration.PdpUpdateEvent;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.interceptors.VoteReport;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.util.ManualAttributeBroker;
import lombok.SneakyThrows;
import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("MultiplexingBlockingPolicyDecisionPoint robustness")
class MultiplexingBlockingPolicyDecisionPointRobustnessTests {

    private static final AuthorizationSubscription SUB = subscription("subject", "action", "resource");

    @Mock
    private FunctionBroker functionBroker;

    @Nested
    @Timeout(10)
    @DisplayName("Decisions before the first plugins bundle")
    class AwaitingPluginsTests {

        private final MutablePluginsSource                    plugins = new MutablePluginsSource();
        private final PdpVoterSource                          source  = new PdpVoterSource(plugins, Clock.systemUTC(),
                null);
        private final MultiplexingBlockingPolicyDecisionPoint pdp     = new MultiplexingBlockingPolicyDecisionPoint(
                source, new ManualAttributeBroker(), new ThreadLocalRandomIdFactory());

        @AfterEach
        void closeSources() {
            source.close();
            plugins.close();
        }

        @Test
        @DisplayName("A one-time decision is indeterminate")
        void whenPluginsArePendingThenDecideOnceIsIndeterminate() {
            assertThat(pdp.decideOnce(SUB)).isEqualTo(AuthorizationDecision.INDETERMINATE);
        }

        @Test
        @DisplayName("An open stream follows the retained policy when the first plugins arrive")
        void whenFirstPluginsArriveThenOpenStreamFollowsThePolicy() throws InterruptedException {
            try (val decisions = pdp.decide(SUB)) {
                assertThat(decisions.awaitNext()).isEqualTo(AuthorizationDecision.INDETERMINATE);
                source.loadConfiguration(configuration("policy \"allow\" permit"));
                val recording = new RecordingListener();
                plugins.publish(new PluginsBundle(functionBroker, List.of(recording), List.of()));

                assertThat(decisions.awaitNext()).isEqualTo(AuthorizationDecision.PERMIT);
                assertThat(recording.reports).extracting(VoteReport::decision).containsExactly(Decision.PERMIT);
            }
        }

        @Test
        @DisplayName("A stream opened before the first plugins arrive begins and ends for their listeners")
        void whenFirstPluginsArriveThenTheirListenersSeeBeginAndEndOfTheOpenStream() throws InterruptedException {
            val recording = new RecordingListener();
            try (val decisions = pdp.decide(SUB)) {
                assertThat(decisions.awaitNext()).isEqualTo(AuthorizationDecision.INDETERMINATE);
                source.loadConfiguration(configuration("policy \"allow\" permit"));
                plugins.publish(new PluginsBundle(functionBroker, List.of(), List.of(recording)));

                assertThat(decisions.awaitNext()).isEqualTo(AuthorizationDecision.PERMIT);
                assertThat(recording.subscribed).extracting(IdentifiableAuthorizationSubscription::subscription)
                        .containsExactly(SUB);
            }
            val ids = recording.subscribed.stream().map(IdentifiableAuthorizationSubscription::subscriptionId).toList();
            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(recording.unsubscribed).containsExactlyElementsOf(ids));
        }

        @Test
        @DisplayName("A stream closed before the first plugins arrive stays unknown to their listeners")
        void whenStreamClosesBeforeFirstPluginsThenTheirListenersNeverSeeIt() throws InterruptedException {
            val recording = new RecordingListener();
            try (val decisions = pdp.decide(SUB)) {
                assertThat(decisions.awaitNext()).isEqualTo(AuthorizationDecision.INDETERMINATE);
            }
            source.loadConfiguration(configuration("policy \"allow\" permit"));
            plugins.publish(new PluginsBundle(functionBroker, List.of(), List.of(recording)));

            assertThat(pdp.decideOnce(SUB)).isEqualTo(AuthorizationDecision.PERMIT);
            assertThat(recording.subscribed).hasSize(1);
            assertThat(recording.unsubscribed).containsExactly(recording.subscribed.getFirst().subscriptionId());
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "Combined decisions: {0}")
        @DisplayName("Multi-subscriptions receive an indeterminate decision for each subscription id")
        void whenPluginsArePendingThenEachSubscriptionIsIndeterminate(boolean combined) throws InterruptedException {
            val                                               multi = new MultiAuthorizationSubscription()
                    .addSubscription("a", SUB).addSubscription("b", SUB);
            final Iterable<IdentifiableAuthorizationDecision> initial;
            if (combined) {
                try (val decisions = pdp.decideAll(multi)) {
                    initial = decisions.awaitNext();
                }
            } else {
                try (val decisions = pdp.decide(multi)) {
                    initial = List.of(decisions.awaitNext(), decisions.awaitNext());
                }
            }

            assertThat(initial).containsExactlyInAnyOrder(
                    new IdentifiableAuthorizationDecision("a", AuthorizationDecision.INDETERMINATE),
                    new IdentifiableAuthorizationDecision("b", AuthorizationDecision.INDETERMINATE));
        }
    }

    @Nested
    @DisplayName("listener isolation")
    class ListenerIsolationTests {

        static Stream<Throwable> containedListenerFailures() {
            return Stream.of(new IllegalStateException("boom"), new StackOverflowError());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("containedListenerFailures")
        @DisplayName("a listener that throws a runtime exception or overflows the stack is isolated and the rest still run")
        void whenListenerFailsThenIsolatedAndOthersStillRun(Throwable failure) {
            val secondRan = new AtomicBoolean(false);
            val throwing  = (SubscriptionLifecycleListener) failingOnSubscribe(failure);
            val recording = recordingOnSubscribe(secondRan);

            MultiplexingBlockingPolicyDecisionPoint.notifyOnSubscribe(List.of(throwing, recording), "id", SUB, "pdp");

            assertThat(secondRan).isTrue();
        }

        @Test
        @DisplayName("a fatal VirtualMachineError other than a stack overflow from a listener is never swallowed")
        void whenListenerThrowsVirtualMachineErrorThenPropagates() {
            val fatal     = (SubscriptionLifecycleListener) failingOnSubscribe(new OutOfMemoryError());
            val listeners = List.of(fatal);

            assertThatThrownBy(
                    () -> MultiplexingBlockingPolicyDecisionPoint.notifyOnSubscribe(listeners, "id", SUB, "pdp"))
                    .isInstanceOf(OutOfMemoryError.class);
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
    }

    @Nested
    @Timeout(10)
    @DisplayName("multi-subscription lifecycle notification")
    class MultiSubscriptionLifecycleTests {

        private static final CombiningAlgorithm DENY_UNLESS_PERMIT = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT,
                DefaultDecision.DENY, ErrorHandling.PROPAGATE);

        @Test
        @DisplayName("decideAll correlates decisions with each element's lifecycle and returns the caller's ids")
        void whenDecidingAllThenEachElementKeepsItsOwnIdThroughoutItsLifecycle() throws Exception {
            val recording    = new RecordingListener();
            val cultist      = subscription("cultist", "summon", "deep_one");
            val investigator = subscription("investigator", "summon", "deep_one");
            val multi        = new MultiAuthorizationSubscription().addSubscription("first", cultist)
                    .addSubscription("second", investigator);
            try (val components = recording.buildPdp()) {
                components.pdpVoterSource().loadConfiguration(configuration(DENY_UNLESS_PERMIT, """
                        policy "permit cultists" permit subject == "cultist";
                        """));
                try (val stream = components.pdp().decideAll(multi)) {
                    assertThat(stream.awaitNext()).containsExactlyInAnyOrder(
                            new IdentifiableAuthorizationDecision("first", AuthorizationDecision.PERMIT),
                            new IdentifiableAuthorizationDecision("second", AuthorizationDecision.DENY));
                }
                assertThat(recording.subscribed).extracting(IdentifiableAuthorizationSubscription::subscription)
                        .containsExactlyInAnyOrder(cultist, investigator);
                val ids = recording.subscribed.stream().map(IdentifiableAuthorizationSubscription::subscriptionId)
                        .toList();
                assertThat(ids).doesNotHaveDuplicates().doesNotContain("first", "second");
                await().atMost(Duration.ofSeconds(5)).untilAsserted(
                        () -> assertThat(recording.unsubscribed).containsExactlyInAnyOrderElementsOf(ids));
                assertThat(recording.reports)
                        .extracting(report -> new IdentifiableAuthorizationSubscription(report.subscriptionId(),
                                report.authorizationSubscription()))
                        .containsExactlyInAnyOrderElementsOf(recording.subscribed);
            }
        }

        @Test
        @DisplayName("An incomparable decision keeps the caller's id and the lifecycle id when it fails closed")
        void whenDecisionsCannotBeComparedThenTheIndeterminateKeepsBothIds() throws Exception {
            val recording = new RecordingListener();
            val multi     = new MultiAuthorizationSubscription().addSubscription("a",
                    AuthorizationSubscription.of("alice", "read", 20_000));
            try (val components = PolicyDecisionPointBuilder.withoutDefaults()
                    .withFunctionLibrary(new DeeplyNestedValueContainmentTests.DeepLibrary())
                    .withSubscriptionLifecycleListener(recording).withDecisionInterceptor(recording)
                    .withPolicy("policy \"first\" permit obligation deep.object(resource)").build();
                    val stream = components.pdp().decideAll(multi)) {
                assertThat(stream.awaitNext().getDecisionType("a")).isEqualTo(Decision.PERMIT);
                components.pdpVoterSource().loadConfiguration(
                        configuration("policy \"second\" permit obligation deep.object(resource + 1)"));

                assertThat(stream.awaitNext()).containsExactly(
                        new IdentifiableAuthorizationDecision("a", AuthorizationDecision.INDETERMINATE));
                recording.assertDecisionsForOneSubscription(Decision.PERMIT, Decision.PERMIT, Decision.INDETERMINATE);
            }
        }

        @Test
        @DisplayName("Grouped decisions keep the same subscription id before and after a configuration arrives")
        void whenConfigurationArrivesThenTheInitialIndeterminateAndThePermitShareTheLifecycleId() throws Exception {
            val recording = new RecordingListener();
            val multi     = new MultiAuthorizationSubscription().addSubscription("a", SUB);
            try (val components = recording.buildPdp(); val stream = components.pdp().decide(multi)) {
                val initial = stream.awaitNext();
                components.pdpVoterSource().loadConfiguration(configuration("policy \"allow\" permit"));

                assertThat(List.of(initial, stream.awaitNext())).containsExactly(
                        new IdentifiableAuthorizationDecision("a", AuthorizationDecision.INDETERMINATE),
                        new IdentifiableAuthorizationDecision("a", AuthorizationDecision.PERMIT));
                recording.assertDecisionsForOneSubscription(Decision.INDETERMINATE, Decision.PERMIT);
            }
        }
    }

    @Nested
    @DisplayName("fail-closed boundary")
    class FailClosedBoundaryTests {

        @Test
        @DisplayName("decideOnce degrades to INDETERMINATE when configuration lookup throws")
        void whenConfigurationLookupThrowsThenDecideOnceReturnsIndeterminate(@Mock PdpVoterSource source,
                @Mock AttributeBroker attributeBroker) {
            when(source.getPlugins()).thenReturn(new PluginsBundle(functionBroker));
            when(source.getCurrentConfiguration(anyString())).thenThrow(new RuntimeException("boom"));
            val pdp = new MultiplexingBlockingPolicyDecisionPoint(source, attributeBroker,
                    new ThreadLocalRandomIdFactory());

            val decision = pdp.decideOnce(subscription("subject", "action", "resource"));

            assertThat(decision.decision()).isEqualTo(Decision.INDETERMINATE);
        }

        static Stream<Arguments> failingVoters() {
            return Stream.of(new IllegalStateException("exception"), new StackOverflowError("overflow"))
                    .flatMap(failure -> Stream.of(arguments(failure, (PureVoter) ctx -> sneakyThrow(failure)),
                            arguments(failure, (StreamVoter) ctx -> sneakyThrow(failure))));
        }

        @Timeout(10)
        @MethodSource("failingVoters")
        @ParameterizedTest(name = "{0}")
        @DisplayName("decisions degrade to INDETERMINATE and do not hang when a voter throws")
        void whenVoterThrowsThenDecisionsAreIndeterminateWithoutHanging(Throwable failure, Voter voter,
                @Mock PdpVoterSource source, @Mock AttributeBroker attributeBroker) throws Exception {
            val pdpId    = "test-pdp";
            val metadata = new PdpVoterMetadata("t", pdpId, "cfg", null, Outcome.PERMIT_OR_DENY, false);
            val compiled = new CompiledPdp(metadata, voter, null, new PluginsBundle(functionBroker));
            when(source.getCurrentConfiguration(pdpId)).thenReturn(Optional.of(compiled));
            doAnswer(invocation -> {
                Consumer<PdpUpdateEvent> listener = invocation.getArgument(1);
                listener.accept(new PdpUpdateEvent.Voter(pdpId, compiled));
                return null;
            }).when(source).subscribeToUpdates(eq(pdpId), any());
            val pdp   = new MultiplexingBlockingPolicyDecisionPoint(source, attributeBroker,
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

        @Mock
        private PdpVoterSource source;

        /** Permits for every value of its attribute but one, for which it throws. */
        private MultiplexingBlockingPolicyDecisionPoint pdpThatThrowsOnPoison(PluginsBundle plugins) {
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
            val         compiled = new CompiledPdp(metadata, voter, null, plugins);
            when(source.getPlugins()).thenReturn(plugins);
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
            try (val decisions = pdpThatThrowsOnPoison(new PluginsBundle(functionBroker)).decide(SUB, PDP_ID)) {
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
            val recording = new RecordingListener();
            val plugins   = new PluginsBundle(functionBroker, List.of(recording), List.of(recording));
            val multi     = new MultiAuthorizationSubscription().addSubscription("id", SUB);
            try (val decisions = pdpThatThrowsOnPoison(plugins).decideAll(multi, PDP_ID)) {
                await().atMost(Duration.ofSeconds(5)).until(() -> broker.opened.get() == 1);
                broker.deliver(DEPENDENCY, Value.TRUE);
                val first = decisions.awaitNext().getDecision("id").decision();
                broker.deliver(DEPENDENCY, POISON);
                val failed = decisions.awaitNext().getDecision("id").decision();
                broker.deliver(DEPENDENCY, Value.FALSE);
                val recovered = decisions.awaitNext().getDecision("id").decision();

                assertThat(List.of(first, failed, recovered)).containsExactly(Decision.PERMIT, Decision.INDETERMINATE,
                        Decision.PERMIT);
                recording.assertDecisionsForOneSubscription(Decision.PERMIT, Decision.INDETERMINATE, Decision.PERMIT);
            }
        }
    }

    private static final class RecordingListener implements SubscriptionLifecycleListener, DecisionInterceptor {

        private final List<IdentifiableAuthorizationSubscription> subscribed   = new CopyOnWriteArrayList<>();
        private final List<VoteReport>                            reports      = new CopyOnWriteArrayList<>();
        private final List<String>                                unsubscribed = new CopyOnWriteArrayList<>();

        private PDPComponents buildPdp() {
            return PolicyDecisionPointBuilder.withoutDefaults().withSubscriptionLifecycleListener(this)
                    .withDecisionInterceptor(this).build();
        }

        private void assertDecisionsForOneSubscription(Decision... decisions) {
            assertThat(subscribed).hasSize(1);
            assertThat(reports)
                    .satisfies(all -> assertThat(all).extracting(VoteReport::decision).containsExactly(decisions))
                    .extracting(VoteReport::subscriptionId).containsOnly(subscribed.getFirst().subscriptionId());
        }

        @Override
        public void onSubscribe(String subscriptionId, AuthorizationSubscription sub, String pdpId) {
            subscribed.add(new IdentifiableAuthorizationSubscription(subscriptionId, sub));
        }

        @Override
        public void onDecision(TracedDecision decision, Instant timestamp, String subscriptionId,
                AuthorizationSubscription sub) {
            if (decision instanceof TracedVote vote) {
                reports.add(extractReport(vote, subscriptionId, sub));
            }
        }

        @Override
        public void onUnsubscribe(String subscriptionId) {
            unsubscribed.add(subscriptionId);
        }
    }

    @Nested
    @DisplayName("configuration-swap generation guard")
    class GenerationGuardTests {

        private static void latchIfCurrent(ReentrantLock lock, AtomicLong generation, long myGen, Consumer<Object> sink,
                Object value) throws Exception {
            val method = MultiplexingBlockingPolicyDecisionPoint.class.getDeclaredMethod("latchIfCurrent",
                    ReentrantLock.class, AtomicLong.class, long.class, Consumer.class, Object.class);
            method.setAccessible(true);
            method.invoke(null, lock, generation, myGen, sink, value);
        }

        @Test
        @DisplayName("a value from the current configuration generation is latched")
        void whenGenerationIsCurrentThenValueLatched() throws Exception {
            val received = new ArrayList<>();

            latchIfCurrent(new ReentrantLock(), new AtomicLong(3), 3L, received::add, "decision");

            assertThat(received).containsExactly("decision");
        }

        @Test
        @DisplayName("a value from a superseded generation is dropped, so a stale decision never latches")
        void whenGenerationSupersededThenValueDropped() throws Exception {
            val received = new ArrayList<>();

            latchIfCurrent(new ReentrantLock(), new AtomicLong(5), 4L, received::add, "stale-decision");

            assertThat(received).isEmpty();
        }
    }

    @SneakyThrows
    private static <T> T sneakyThrow(Throwable failure) {
        throw failure;
    }
}
