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
package io.sapl.compiler.combining;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.compiler.document.PureVoter;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.Vote;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("UniqueVoteCompiler")
class UniqueVoteCompilerTests {

    @Nested
    @DisplayName("Static voter case - all foldable policies")
    class StaticVoterCase {

        @Test
        @DisplayName("all foldable policies return constant Vote")
        void whenAllFoldableThenReturnsVote() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" permit
                    """);
            assertThat(compiled.applicabilityAndVote()).isInstanceOf(Vote.class);
        }

        static Stream<Arguments> singlePolicyCases() {
            return Stream.of(arguments("permit", Decision.PERMIT), arguments("deny", Decision.DENY));
        }

        @ParameterizedTest(name = "single {0} policy returns {1}")
        @MethodSource("singlePolicyCases")
        @DisplayName("single policy returns its decision")
        void whenSinglePolicyThenReturnsItsDecision(String effect, Decision expectedDecision) {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" %s
                    """.formatted(effect));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }

        static Stream<Arguments> collisionCases() {
            return Stream.of(arguments("permit", "deny", "permit + deny"),
                    arguments("permit", "permit", "permit + permit"), arguments("deny", "deny", "deny + deny"));
        }

        @ParameterizedTest(name = "collision ({2}) returns INDETERMINATE")
        @MethodSource("collisionCases")
        @DisplayName("two applicable policies return INDETERMINATE (collision)")
        void whenTwoApplicablePoliciesThenReturnsIndeterminate(String p1, String p2, String description) {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "p1" %s
                    policy "p2" %s
                    """.formatted(p1, p2));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("constant FALSE applicability skips policy")
        void whenConstantFalseApplicabilityThenSkipsPolicy() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "skipped" permit false;
                    policy "active" deny
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            // Only "active" deny policy is applicable
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("all NOT_APPLICABLE returns NOT_APPLICABLE with default abstain")
        void whenAllNotApplicableAndDefaultAbstainThenReturnsNotApplicable() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "never" permit false;
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        }

        @Test
        @DisplayName("constant ERROR applicability treated as applicable (INDETERMINATE)")
        void whenConstantErrorApplicabilityThenReturnsIndeterminate() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "error-applicable" permit (1/0) > 0;
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }
    }

    @Nested
    @DisplayName("PureUniqueVoter evaluation branches")
    class PureUniqueVoterBranches {

        @Test
        @DisplayName("pure policies with runtime applicability return PureUniqueVoter")
        void purePoliciesReturnPureVoter() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" permit subject == "alice";
                    """);
            assertThat(compiled.applicabilityAndVote()).isInstanceOf(PureVoter.class);
        }

        @Test
        @DisplayName("runtime TRUE applicability with constant vote")
        void runtimeTrueWithConstantVote() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" permit subject == "alice";
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("runtime FALSE applicability skips policy")
        void runtimeFalseApplicabilitySkipsPolicy() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" permit subject == "bob";
                    policy "p2" deny
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("runtime ERROR applicability produces error vote")
        void runtimeErrorApplicabilityProducesErrorVote() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "p1" permit subject.missing.field;
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("voter is PureVoter requiring evaluation (runtime obligation)")
        void voterIsPureVoterRequiringEvaluation() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1"
                    permit subject == "alice";
                    obligation subject
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision()).satisfies(authz -> {
                assertThat(authz.decision()).isEqualTo(Decision.PERMIT);
                assertThat(authz.obligations()).isNotEmpty();
            });
        }

        @Test
        @DisplayName("collision detection with runtime applicability")
        void collisionWithRuntimeApplicability() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "p1" permit subject == "alice";
                    policy "p2" deny subject == "alice";
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("mixed foldable and pure policies")
        void mixedFoldableAndPurePolicies() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "foldable" permit false;
                    policy "pure" deny subject == "alice";
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("all pure policies NOT_APPLICABLE returns default")
        void allPureNotApplicableReturnsDefault() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or deny

                    policy "p1" permit subject == "bob";
                    policy "p2" permit subject == "charlie";
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

    }

    @Nested
    @DisplayName("StreamUniqueVoter evaluation branches")
    class StreamUniqueVoterBranches {

        @Test
        @DisplayName("stream policies return StreamUniqueVoter")
        void streamPoliciesReturnStreamVoter() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "p1" permit <test.attr>;
                    """);
            assertThat(compiled.applicabilityAndVote()).isInstanceOf(StreamVoter.class);
        }

        @Test
        @DisplayName("stream voter with constant TRUE applicability")
        void streamVoterWithConstantTrueApplicability() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "stream" permit <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.PERMIT);
        }

        @Test
        @DisplayName("stream voter with runtime applicability")
        void streamVoterWithRuntimeApplicability() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "stream" permit subject == "alice" && <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.PERMIT);
        }

        @Test
        @DisplayName("stream voter with error in applicability")
        void streamVoterWithErrorInApplicability() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "stream" permit subject.missing.field && <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("stream voter with FALSE applicability skips stream")
        void streamVoterWithFalseApplicabilitySkipsStream() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "skipped" permit subject == "bob" && <test.attr>;
                    policy "active" deny
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.DENY);
        }

        @Test
        @DisplayName("mixed pure and stream policies")
        void mixedPureAndStreamPolicies() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "pure" deny subject == "bob";
                    policy "stream" permit <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.PERMIT);
        }

        @Test
        @DisplayName("collision detection with stream policies")
        void collisionWithStreamPolicies() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "stream1" permit <test.attr1>;
                    policy "stream2" deny <test.attr2>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr1", Value.TRUE, "test.attr2", Value.TRUE), ctx,
                    Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("stream voter with foldable accumulator collision")
        void streamVoterWithFoldableAccumulatorCollision() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "foldable" deny
                    policy "stream" permit <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("single stream policy returns its decision")
        void singleStreamPolicyReturnsDecision() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "only" deny <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.DENY);
        }

        @Test
        @DisplayName("pure collision stays INDETERMINATE beside a stream policy")
        void pureCollisionStaysIndeterminateBesideStreamPolicy() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "pure1" permit subject == "alice";
                    policy "pure2" deny subject == "alice";
                    policy "stream" permit <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("error in stream applicability gives INDETERMINATE")
        void errorInStreamApplicabilityGivesIndeterminate() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "error" permit subject.missing && <test.attr1>;
                    policy "stream" deny <test.attr2>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """));
            assertStreamPathEquivalence(compiled, Map.of("test.attr1", Value.TRUE, "test.attr2", Value.TRUE), ctx,
                    Decision.INDETERMINATE);
        }
    }

    @Nested
    @DisplayName("Default decision permutations")
    class DefaultDecisionPermutations {

        static Stream<Arguments> defaultDecisionCases() {
            return Stream.of(arguments("unique or deny", Decision.DENY), arguments("unique or permit", Decision.PERMIT),
                    arguments("unique or abstain", Decision.NOT_APPLICABLE),
                    arguments("unique or suspend", Decision.SUSPEND));
        }

        @ParameterizedTest(name = "{0}: all NOT_APPLICABLE returns {1}")
        @MethodSource("defaultDecisionCases")
        @DisplayName("default decision when all NOT_APPLICABLE")
        void whenAllNotApplicableThenReturnsDefaultDecision(String algorithm, Decision expectedDecision) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "never" permit false;
                    """.formatted(algorithm));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }
    }

    @Nested
    @DisplayName("Error handling permutations")
    class ErrorHandlingPermutations {

        static Stream<Arguments> errorHandlingOnCollisionCases() {
            return Stream.of(arguments("unique or abstain errors abstain", Decision.NOT_APPLICABLE, "errors abstain"),
                    arguments("unique or abstain errors propagate", Decision.INDETERMINATE, "errors propagate"));
        }

        @ParameterizedTest(name = "{2}: collision returns {1}")
        @MethodSource("errorHandlingOnCollisionCases")
        @DisplayName("error handling affects collision result")
        void whenCollisionThenErrorHandlingDeterminesResult(String algorithm, Decision expected, String description) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "p1" permit
                    policy "p2" deny
                    """.formatted(algorithm));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.authorizationDecision().decision()).isEqualTo(expected);
        }

        static Stream<Arguments> errorHandlingWithDefaultDecisionCases() {
            return Stream.of(arguments("unique or deny errors abstain", Decision.NOT_APPLICABLE),
                    arguments("unique or permit errors abstain", Decision.NOT_APPLICABLE));
        }

        @ParameterizedTest(name = "{0}: errors abstain overrides default")
        @MethodSource("errorHandlingWithDefaultDecisionCases")
        @DisplayName("errors abstain overrides default decision on collision")
        void whenErrorsAbstainThenOverridesDefaultOnCollision(String algorithm, Decision expectedDecision) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "p1" permit
                    policy "p2" permit
                    """.formatted(algorithm));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            // Collision -> INDETERMINATE, errors abstain -> NOT_APPLICABLE
            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }
    }

    @Nested
    @DisplayName("Contributing votes tracking")
    class ContributingVotesTracking {

        @Test
        @DisplayName("single applicable policy is tracked as contributing")
        void whenSingleApplicableThenTrackedAsContributing() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "the-one" permit
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.contributingVotes()).hasSize(1).extracting(v -> v.voter().name())
                    .containsExactly("the-one");
        }

        @Test
        @DisplayName("collision tracks both applicable policies")
        void whenCollisionThenTracksBothPolicies() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "p1" permit
                    policy "p2" deny
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);
            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name()).containsExactly("p1",
                    "p2");
        }
    }

    @Nested
    @DisplayName("SUSPEND support")
    class SuspendSupport {

        private static final String DEFAULT_SUBSCRIPTION = """
                { "subject": "alice", "action": "read", "resource": "data" }
                """;

        @Test
        @DisplayName("single SUSPEND policy returns SUSPEND")
        void whenSinglePolicySuspendsThenReturnsSuspend() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "only-one" suspend
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("SUSPEND with NOT_APPLICABLE policies remains the unique applicable")
        void whenSuspendAmongNotApplicableThenSuspendIsUnique() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "skip-1" permit false;
                    policy "suspending" suspend
                    policy "skip-2" deny false;
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        static Stream<Arguments> suspendCollisionCases() {
            return Stream.of(arguments("suspend + permit", "suspend", "permit"),
                    arguments("suspend + deny", "suspend", "deny"),
                    arguments("suspend + suspend", "suspend", "suspend"),
                    arguments("permit + suspend", "permit", "suspend"), arguments("deny + suspend", "deny", "suspend"));
        }

        @ParameterizedTest(name = "collision {0} returns INDETERMINATE")
        @MethodSource("suspendCollisionCases")
        @DisplayName("two applicable SUSPEND-bearing policies collide to INDETERMINATE")
        void whenTwoSuspendBearingApplicablesThenReturnsIndeterminate(String description, String p1Effect,
                String p2Effect) {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "p1" %s
                    policy "p2" %s
                    """.formatted(p1Effect, p2Effect));
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("SUSPEND with obligation - constraint preserved")
        void whenSuspendWithObligationThenObligationPreserved() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "suspending"
                    suspend
                    obligation
                        { "type": "logSuspend" }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.authorizationDecision().obligations()).isNotEmpty();
        }

        @Test
        @DisplayName("SUSPEND with advice - constraint preserved")
        void whenSuspendWithAdviceThenAdvicePreserved() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "suspending"
                    suspend
                    advice
                        { "type": "notifySuspend" }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.authorizationDecision().advice()).isNotEmpty();
        }

        @Test
        @DisplayName("SUSPEND with transform - resource transformed")
        void whenSuspendWithTransformThenResourceTransformed() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "suspending"
                    suspend
                    transform
                        { "redacted": true }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.authorizationDecision().resource()).isNotEqualTo(Value.UNDEFINED);
        }

        @Test
        @DisplayName("static SUSPEND policy compiles to constant Vote")
        void whenStaticSuspendPolicyThenCompilesToVote() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain

                    policy "static-suspend" suspend
                    """);

            assertThat(compiled.applicabilityAndVote()).isInstanceOf(Vote.class);
            assertThat(((Vote) compiled.applicabilityAndVote()).authorizationDecision().decision())
                    .isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("streaming SUSPEND policy emits SUSPEND when applicable")
        void whenStreamingSuspendApplicableThenReturnsSuspend() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or abstain errors propagate

                    policy "stream-suspend"
                    suspend
                      <test.attr>;
                    """);
            val ctx      = evaluationContext(parseSubscription(DEFAULT_SUBSCRIPTION));

            assertThat(compiled.applicabilityAndVote()).isInstanceOf(StreamVoter.class);
            assertStreamPathEquivalence(compiled, Map.of("test.attr", Value.TRUE), ctx, Decision.SUSPEND);
        }

        static Stream<Arguments> errorHandlingCases() {
            return Stream.of(arguments("errors abstain", "unique or abstain"),
                    arguments("errors propagate", "unique or abstain errors propagate"));
        }

        @ParameterizedTest(name = "{0} passes SUSPEND through unchanged")
        @MethodSource("errorHandlingCases")
        @DisplayName("error handling does not affect a SUSPEND vote")
        void whenSuspendVoteUnderAnyErrorHandlingThenReturnsSuspend(String description, String algorithm) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "suspending" suspend
                    """.formatted(algorithm));
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }
    }

    @Nested
    @DisplayName("INDETERMINATE set outcome names the effects of all policies")
    class IndeterminateOutcomeCompletion {

        private static final String SUBSCRIPTION = """
                { "subject": "alice", "action": "read", "resource": "data" }
                """;

        @Test
        @DisplayName("constant multiple-applicable (static fold) carries the full set potential")
        void whenConstantMultipleApplicableThenOutcomeIncludesAllEffects() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or deny errors propagate

                    policy "p1" permit
                    policy "p2" deny
                    policy "p3" suspend
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, subscriptionContext(SUBSCRIPTION));

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("runtime multiple-applicable carries the full set potential")
        void whenRuntimeMultipleApplicableThenOutcomeIncludesAllEffects() {
            val compiled = compilePolicySet("""
                    set "test"
                    unique or deny errors propagate

                    policy "p1" permit subject == "alice";
                    policy "p2" deny subject == "alice";
                    policy "p3" suspend subject == "alice";
                    """);
            val result   = evaluatePolicySetWithPathEquivalenceCheck(compiled, subscriptionContext(SUBSCRIPTION));

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY_OR_SUSPEND);
            });
        }
    }
}
