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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.attributes.broker.api.TestAttributeBroker;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.Vote;
import io.sapl.util.CoverageEvaluator;
import io.sapl.util.VoterEvaluator;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionHit;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for FirstApplicableCompiler covering short-circuit optimization,
 * pure evaluation, and streaming evaluation paths.
 */
@DisplayName("FirstApplicableCompiler")
class FirstVoteCompilerTests {

    // For-expression hit expectations. We only check type and value, not location.
    static final ForExpressionHit BLANK                = Coverage.NO_FOR_EXPRESSION;
    static final ForExpressionHit FOR_EXPRESSION_TRUE  = new Coverage.ForExpressionResult(Value.TRUE, null);
    static final ForExpressionHit FOR_EXPRESSION_FALSE = new Coverage.ForExpressionResult(Value.FALSE, null);
    static final ForExpressionHit FOR_EXPRESSION_ERROR = new Coverage.ForExpressionResult(Value.error(""), null);

    void assertVoteHasAllTheseContributing(Vote vote, List<String> expectedNames) {
        val actual = vote.contributingVotes().stream().map(d -> d.voter().name()).toList();
        assertThat(actual).containsExactlyInAnyOrder(expectedNames.toArray(new String[0]));
    }

    void assertForExpressionHitMatches(ForExpressionHit actual, ForExpressionHit expected) {
        assertThat(actual.getClass()).isEqualTo(expected.getClass());
        if (actual instanceof Coverage.ForExpressionResult actualResult
                && expected instanceof Coverage.ForExpressionResult expectedResult) {
            if (expectedResult.match() instanceof ErrorValue) {
                assertThat(actualResult.match()).isInstanceOf(ErrorValue.class);
            } else {
                assertThat(actualResult.match()).isEqualTo(expectedResult.match());
            }
        }
    }

    @Nested
    @DisplayName("Edge cases")
    class EdgeCases {

        @Test
        @DisplayName("empty policy set throws IllegalArgumentException")
        void emptyPolicySetThrows() {
            assertThatThrownBy(() -> compilePolicySet("""
                    set "empty"
                    first or abstain errors propagate
                    """)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("single policy permit")
        void whenSinglePolicyPermitsThenReturnsPermit() {
            val compiled = compilePolicySet("""
                    set "single"
                    first or abstain errors propagate

                    policy "only-one"
                    permit
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertVoteHasAllTheseContributing(r, List.of("only-one"));
            });
        }

        @Test
        @DisplayName("single policy NOT_APPLICABLE")
        void whenSinglePolicyNotApplicableThenReturnsNotApplicable() {
            val compiled = compilePolicySet("""
                    set "single"
                    first or abstain errors propagate

                    policy "never-matches"
                    permit
                      false;
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
                assertVoteHasAllTheseContributing(r, List.of("never-matches"));
            });
        }
    }

    @Nested
    @DisplayName("Pure evaluation")
    class PureEvaluation {

        record PureTestCase(
                String description,
                String policySet,
                String subscription,
                Decision expectedDecision,
                ForExpressionHit expectedForExpressionHit,
                List<String> contributingPolicies) {

            @Override
            public @NonNull String toString() {
                return description;
            }
        }

        static Stream<PureTestCase> pureTestCases() {
            return Stream.of(
                    // No policy set for-expression (NO_FOR_EXPRESSION)

                    new PureTestCase("short-circuit: first policy permits", """
                            set "guild-access"
                            first or abstain errors propagate

                            policy "always-permit"
                            permit

                            policy "fallback-deny"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, BLANK, List.of("always-permit")),

                    new PureTestCase("short-circuit: first policy body NOT_APPLICABLE, continues to next", """
                            set "test"
                            first or abstain errors propagate

                            policy "body-not-applicable"
                            permit
                              false;

                            policy "fallback-deny"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.DENY, BLANK, List.of("body-not-applicable", "fallback-deny")),

                    new PureTestCase("first policy for-expression false, second applies", """
                            set "guild-access"
                            first or abstain errors propagate

                            policy "never-matches"
                            permit
                              false;

                            policy "always-deny"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.DENY, BLANK, List.of("never-matches", "always-deny")),

                    new PureTestCase("runtime for-expression: first policy matches", """
                            set "watch-duties"
                            first or abstain errors propagate

                            policy "captain-only"
                            permit
                              subject == "Vimes";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Vimes",
                                "action": "patrol",
                                "resource": "city"
                            }
                            """, Decision.PERMIT, BLANK, List.of("captain-only")),

                    new PureTestCase("runtime for-expression: second policy matches", """
                            set "watch-duties"
                            first or abstain errors propagate

                            policy "captain-only"
                            permit
                              subject == "Vimes";

                            policy "sergeant-fallback"
                            permit
                              subject == "Colon";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Colon",
                                "action": "patrol",
                                "resource": "city"
                            }
                            """, Decision.PERMIT, BLANK, List.of("captain-only", "sergeant-fallback")),

                    new PureTestCase("runtime for-expression: no policy matches, falls through to default", """
                            set "watch-duties"
                            first or abstain errors propagate

                            policy "captain-only"
                            permit
                              subject == "Vimes";

                            policy "sergeant-fallback"
                            permit
                              subject == "Colon";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Nobby",
                                "action": "patrol",
                                "resource": "city"
                            }
                            """, Decision.DENY, BLANK, List.of("captain-only", "sergeant-fallback", "default-deny")),

                    new PureTestCase("body condition matches", """
                            set "library-access"
                            first or abstain errors propagate

                            policy "wizards-reading"
                            permit
                              subject == "Rincewind";
                              action == "read";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Rincewind",
                                "action": "read",
                                "resource": "book"
                            }
                            """, Decision.PERMIT, BLANK, List.of("wizards-reading")),

                    new PureTestCase("for-expression matches but body fails, continues to next policy", """
                            set "library-access"
                            first or abstain errors propagate

                            policy "wizards-reading"
                            permit
                              subject == "Rincewind";
                              action == "read";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Rincewind",
                                "action": "run",
                                "resource": "away"
                            }
                            """, Decision.DENY, BLANK, List.of("wizards-reading", "default-deny")),

                    // Policy set variable tests

                    new PureTestCase("set variable: constant folds to short-circuit", """
                            set "constant-var"
                            first or abstain errors propagate

                            var allowed = true;

                            policy "check-allowed"
                            permit
                              allowed;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, BLANK, List.of("check-allowed")),

                    new PureTestCase("set variable: subscription-dependent used in for-expression", """
                            set "employee-access"
                            first or abstain errors propagate

                            var isManager = subject.role == "manager";

                            policy "managers-permit"
                            permit
                              isManager;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": { "name": "alice", "role": "manager" },
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, BLANK, List.of("managers-permit")),

                    new PureTestCase("set variable: subscription-dependent, condition false", """
                            set "employee-access"
                            first or abstain errors propagate

                            var isManager = subject.role == "manager";

                            policy "managers-permit"
                            permit
                              isManager;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": { "name": "bob", "role": "employee" },
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.DENY, BLANK, List.of("managers-permit", "fallback")),

                    new PureTestCase("set variable: multiple vars used across policies", """
                            set "multi-var"
                            first or abstain errors propagate

                            var dept = subject.department;
                            var isAdmin = subject.role == "admin";

                            policy "admin-access"
                            permit
                              isAdmin;

                            policy "same-department"
                            permit
                              dept == resource.department;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": { "department": "engineering", "role": "user" },
                                "action": "read",
                                "resource": { "department": "engineering" }
                            }
                            """, Decision.PERMIT, BLANK, List.of("admin-access", "same-department")),

                    new PureTestCase("set variable: used in policy body condition", """
                            set "body-var"
                            first or abstain errors propagate

                            var requiredLevel = 5;

                            policy "level-check"
                            permit
                              subject.level >= requiredLevel;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": { "level": 7 },
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, BLANK, List.of("level-check")),

                    new PureTestCase("set variable: body condition fails, falls through", """
                            set "body-var"
                            first or abstain errors propagate

                            var requiredLevel = 5;

                            policy "level-check"
                            permit
                              subject.level >= requiredLevel;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": { "level": 3 },
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.DENY, BLANK, List.of("level-check", "fallback")),

                    // Error and edge case tests

                    new PureTestCase("all policies NOT_APPLICABLE returns NOT_APPLICABLE", """
                            set "no-match"
                            first or abstain errors propagate

                            policy "never-matches-1"
                            permit
                              subject == "nobody";

                            policy "never-matches-2"
                            permit
                              subject == "ghost";
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.NOT_APPLICABLE, BLANK, List.of("never-matches-1", "never-matches-2")),

                    new PureTestCase("errors in policy body propagates as INDETERMINATE", """
                            set "errors-for-expression"
                            first or abstain errors propagate

                            policy "errors-policy"
                            permit
                              subject.missing.deeply.nested;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "simple-string",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.INDETERMINATE, BLANK, List.of("errors-policy")),

                    new PureTestCase(
                            "short-circuit loop completion: all policies have for-expression=true but body=NOT_APPLICABLE",
                            """
                                    set "all-not-applicable-folded"
                                    first or abstain errors propagate

                                    policy "first"
                                    permit
                                      false;

                                    policy "second"
                                    permit
                                      false;
                                    """, """
                                    {
                                        "subject": "alice",
                                        "action": "read",
                                        "resource": "data"
                                    }
                                    """, Decision.NOT_APPLICABLE, BLANK, List.of("first", "second")),

                    // Policy set for-expression tests (ForExpressionResult)

                    new PureTestCase("set for-expression: static true, policies evaluated", """
                            set "static-for-expression-true"
                            first or abstain errors propagate
                            for true

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, FOR_EXPRESSION_TRUE, List.of("inner")),

                    new PureTestCase("set for-expression: static false, NOT_APPLICABLE without evaluating policies", """
                            set "static-for-expression-false"
                            first or abstain errors propagate
                            for false

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.NOT_APPLICABLE, FOR_EXPRESSION_FALSE, List.of()),

                    new PureTestCase("set for-expression: runtime true, policies evaluated", """
                            set "runtime-for-expression-true"
                            first or abstain errors propagate
                            for subject == "alice"

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.PERMIT, FOR_EXPRESSION_TRUE, List.of("inner")),

                    new PureTestCase("set for-expression: runtime false, NOT_APPLICABLE", """
                            set "runtime-for-expression-false"
                            first or abstain errors propagate
                            for subject == "bob"

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.NOT_APPLICABLE, FOR_EXPRESSION_FALSE, List.of()),

                    new PureTestCase("set for-expression: errors in for-expression, INDETERMINATE", """
                            set "errors-in-set-for-expression"
                            first or abstain errors propagate
                            for subject.missing.field

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": "simple-string",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.INDETERMINATE, FOR_EXPRESSION_ERROR, List.of()),

                    new PureTestCase("set for-expression: non-boolean result, INDETERMINATE", """
                            set "non-boolean-for-expression"
                            first or abstain errors propagate
                            for subject

                            policy "inner"
                            permit
                            """, """
                            {
                                "subject": 42,
                                "action": "read",
                                "resource": "data"
                            }
                            """, Decision.INDETERMINATE, FOR_EXPRESSION_ERROR, List.of()));
        }

        @MethodSource
        @DisplayName("pure test cases")
        @ParameterizedTest(name = "{0}")
        void pureTestCases(PureTestCase testCase) {
            val compiled           = compilePolicySet(testCase.policySet());
            val ctx                = subscriptionContext(testCase.subscription());
            val result             = evaluatePolicySet(compiled, ctx);
            val resultWithCoverage = evaluatePolicySetWithCoverage(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(testCase.expectedDecision());
            assertVoteHasAllTheseContributing(result, testCase.contributingPolicies());

            assertThat(resultWithCoverage.vote().authorizationDecision().decision())
                    .isEqualTo(testCase.expectedDecision());
            val psCoverage = (PolicySetCoverage) resultWithCoverage.coverage();
            assertThat(psCoverage.policyCoverages()).hasSize(testCase.contributingPolicies().size());
            assertForExpressionHitMatches(psCoverage.forExpressionHit(), testCase.expectedForExpressionHit());
        }
    }

    @Nested
    @DisplayName("Stream evaluation")
    class StreamEvaluation {

        @Test
        @DisplayName("streaming policies with constant permit fallback: first policy matches")
        void whenStreamingPoliciesWithConstantFallbackAndFirstMatchesThenFirstPolicyPermits()
                throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "time-based-access"
                    first or abstain errors propagate

                    policy "first-check"
                    permit
                      <test.attr1>;

                    policy "second-check"
                    permit
                      <test.attr2>;

                    policy "fallback-permit"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "doc" }
                    """));
            assertThat(compiled.applicabilityAndVote()).as("Expected stream stratum").isInstanceOf(StreamVoter.class);

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attr1", Value.TRUE);
                broker.register("test.attr2", Value.TRUE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("first-check"));
                }
            }
        }

        @Test
        @DisplayName("streaming policies with constant permit fallback: all streaming NOT_APPLICABLE falls through")
        void whenStreamingPoliciesWithConstantFallbackAndAllNotApplicableThenFallsThrough()
                throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "time-based-access"
                    first or abstain errors propagate

                    policy "first-check"
                    permit
                      <test.attr1>;

                    policy "second-check"
                    permit
                      <test.attr2>;

                    policy "fallback-permit"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "doc" }
                    """));
            assertThat(compiled.applicabilityAndVote()).as("Expected stream stratum").isInstanceOf(StreamVoter.class);

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attr1", Value.FALSE);
                broker.register("test.attr2", Value.FALSE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("first-check", "second-check", "fallback-permit"));
                }
            }
        }

        @Test
        @DisplayName("classified documents pattern: pure for-expression + streaming policies + constant fallback")
        void whenPureForExpressionWithStreamingPoliciesAndConstantFallbackThenAttributeIsEvaluated()
                throws InterruptedException {
            // Mirrors classified_documents.sapl structure:
            // - Pure policy set for-expression: action == "read"
            // - Streaming policies with conditions using attributes
            // - Constant permit fallback
            val compiled = compilePolicySet("""
                    set "classified-documents"
                    first or abstain errors propagate
                    for action == "read"

                    policy "first-window"
                    permit
                      <test.time> < 20;

                    policy "second-window"
                    permit
                      <test.time> < 40;

                    policy "fallback"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "doc" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.time", Value.of(10));
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("first-window"));
                }
            }
        }

        @Test
        @DisplayName("classified documents pattern: time beyond first window falls to second")
        void whenPureForExpressionWithStreamingPoliciesAndTimeBeyondFirstWindowThenSecondPolicyMatches()
                throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "classified-documents"
                    first or abstain errors propagate
                    for action == "read"

                    policy "first-window"
                    permit
                      <test.time> < 20;

                    policy "second-window"
                    permit
                      <test.time> < 40;

                    policy "fallback"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "doc" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.time", Value.of(25));
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("first-window", "second-window"));
                }
            }
        }

        @Test
        @DisplayName("classified documents pattern: time beyond all windows falls to constant")
        void whenPureForExpressionWithStreamingPoliciesAndTimeBeyondAllWindowsThenFallbackMatches()
                throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "classified-documents"
                    first or abstain errors propagate
                    for action == "read"

                    policy "first-window"
                    permit
                      <test.time> < 20;

                    policy "second-window"
                    permit
                      <test.time> < 40;

                    policy "fallback"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "doc" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.time", Value.of(45));
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("first-window", "second-window", "fallback"));
                }
            }
        }

        record StreamTestCase(
                String description,
                String policySet,
                String subscription,
                Map<String, Value[]> attributes,
                Decision expectedDecision,
                ForExpressionHit expectedForExpressionHit,
                List<String> contributingPolicies) {

            @Override
            public @NonNull String toString() {
                return description;
            }
        }

        static Stream<StreamTestCase> streamTestCases() {
            return Stream.of(
                    // No policy set for-expression (NO_FOR_EXPRESSION)

                    new StreamTestCase("attribute in body permits", """
                            set "time-based-access"
                            first or abstain errors propagate

                            policy "time-check"
                            permit
                              <test.attr>;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "doc"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.PERMIT, BLANK,
                            List.of("time-check")),

                    new StreamTestCase("for-expression matches but body fails, continues to next policy", """
                            set "library-access"
                            first or abstain errors propagate

                            policy "wizards-reading"
                            permit
                              subject == "Rincewind";
                              <test.action> == "read";

                            policy "default-deny"
                            deny
                            """, """
                            {
                                "subject": "Rincewind",
                                "action": "run",
                                "resource": "away"
                            }
                            """, Map.of("test.action", new Value[] { Value.of("run") }), Decision.DENY, BLANK,
                            List.of("wizards-reading", "default-deny")),

                    // Policy set variable with attribute (streaming)

                    new StreamTestCase("set variable: attribute in body makes set streaming", """
                            set "streaming-var"
                            first or abstain errors propagate

                            var currentTime = <test.time>;

                            policy "time-check"
                            permit
                              currentTime == "day";

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.time", new Value[] { Value.of("day") }), Decision.PERMIT, BLANK,
                            List.of("time-check")),

                    new StreamTestCase("set variable: streaming var body condition false", """
                            set "streaming-var"
                            first or abstain errors propagate

                            var currentTime = <test.time>;

                            policy "time-check"
                            permit
                              currentTime == "day";

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.time", new Value[] { Value.of("night") }), Decision.DENY, BLANK,
                            List.of("time-check", "fallback")),

                    new StreamTestCase("stream path: first policy for-expression false, falls through to second", """
                            set "stream-for-expression-false"
                            first or abstain errors propagate

                            policy "never-matches"
                            permit
                              false;

                            policy "fallback"
                            deny
                              <test.attr>;
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.DENY, BLANK,
                            List.of("never-matches", "fallback")),

                    new StreamTestCase("stream path: errors in body propagates as INDETERMINATE", """
                            set "errors-for-expression-stream"
                            first or abstain errors propagate

                            policy "errors-policy"
                            permit
                              subject.missing.deeply.nested;
                              <test.attr>;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": "simple-string",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.INDETERMINATE, BLANK,
                            List.of("errors-policy")),

                    new StreamTestCase("stream path: non-boolean in body propagates as INDETERMINATE", """
                            set "non-boolean-for-expression-stream"
                            first or abstain errors propagate

                            policy "number-for-expression"
                            permit
                              subject;
                              <test.attr>;

                            policy "fallback"
                            deny
                            """, """
                            {
                                "subject": 42,
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.INDETERMINATE, BLANK,
                            List.of("number-for-expression")),

                    // Policy set for-expression with streaming policies (ForExpressionResult)

                    new StreamTestCase("set for-expression: runtime true with streaming policy", """
                            set "for-expression-with-stream"
                            first or abstain errors propagate
                            for subject == "alice"

                            policy "stream-policy"
                            permit
                              <test.attr>;
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.PERMIT, FOR_EXPRESSION_TRUE,
                            List.of("stream-policy")),

                    new StreamTestCase("set for-expression: runtime false with streaming policy, NOT_APPLICABLE", """
                            set "for-expression-with-stream"
                            first or abstain errors propagate
                            for subject == "bob"

                            policy "stream-policy"
                            permit
                              <test.attr>;
                            """, """
                            {
                                "subject": "alice",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.NOT_APPLICABLE,
                            FOR_EXPRESSION_FALSE, List.of()),

                    new StreamTestCase("set for-expression: runtime errors with streaming policy, INDETERMINATE", """
                            set "for-expression-errors-stream"
                            first or abstain errors propagate
                            for subject.missing.field

                            policy "stream-policy"
                            permit
                              <test.attr>;
                            """, """
                            {
                                "subject": "simple-string",
                                "action": "read",
                                "resource": "data"
                            }
                            """, Map.of("test.attr", new Value[] { Value.TRUE }), Decision.INDETERMINATE,
                            FOR_EXPRESSION_ERROR, List.of()));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("stream test cases")
        void streamTestCases(StreamTestCase testCase) throws InterruptedException {
            val compiled = compilePolicySet(testCase.policySet());
            val ctx      = evaluationContext(parseSubscription(testCase.subscription()));
            assertThat(compiled.applicabilityAndVote()).as("Expected stream stratum").isInstanceOf(StreamVoter.class);

            try (val broker = new TestAttributeBroker()) {
                for (val entry : testCase.attributes().entrySet()) {
                    broker.register(entry.getKey(), entry.getValue()[0]);
                }
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker);
                        val cov = CoverageEvaluator.evaluate(compiled.coverageVoter(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(testCase.expectedDecision());
                    assertVoteHasAllTheseContributing(vote, testCase.contributingPolicies());

                    val coverageResult = cov.awaitNext();
                    assertThat(coverageResult.voteResult().vote().authorizationDecision().decision())
                            .isEqualTo(testCase.expectedDecision());
                    val psCoverage = (PolicySetCoverage) coverageResult.coverage();
                    assertThat(psCoverage.policyCoverages()).hasSize(testCase.contributingPolicies().size());
                    assertForExpressionHitMatches(psCoverage.forExpressionHit(), testCase.expectedForExpressionHit());
                }
            }
        }
    }

    @Nested
    @DisplayName("Default vote permutations")
    class DefaultDecisionPermutations {

        static Stream<Arguments> defaultDecisionCases() {
            return Stream.of(arguments("first or deny", "permit", Decision.DENY),
                    arguments("first or permit", "deny", Decision.PERMIT),
                    arguments("first or abstain", "permit", Decision.NOT_APPLICABLE),
                    arguments("first or suspend", "permit", Decision.SUSPEND),
                    arguments("first or deny errors propagate", "permit", Decision.DENY),
                    arguments("first or permit errors propagate", "deny", Decision.PERMIT),
                    arguments("first or suspend errors propagate", "permit", Decision.SUSPEND));
        }

        @MethodSource("defaultDecisionCases")
        @DisplayName("default decision when all NOT_APPLICABLE")
        @ParameterizedTest(name = "{0}: all NOT_APPLICABLE returns {2}")
        void whenAllNotApplicableThenReturnsDefaultDecision(String algorithm, String effect,
                Decision expectedDecision) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "never-matches"
                    %s
                      false;
                    """.formatted(algorithm, effect));
            val ctx      = subscriptionContext("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }
    }

    @Nested
    @DisplayName("Attribute aggregation")
    class AttributeAggregation {

        @Test
        @DisplayName("aggregates attributes from chain of NOT_APPLICABLE policies with final PERMIT")
        void aggregatesAttributesFromNotApplicableChainWithFinalPermit() throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "attribute-chain"
                    first or abstain errors propagate

                    policy "policy-a"
                    permit
                      <test.attrA>;

                    policy "policy-b"
                    permit
                      <test.attrB>;

                    policy "policy-c"
                    permit
                      <test.attrC>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attrA", Value.FALSE);
                broker.register("test.attrB", Value.FALSE);
                broker.register("test.attrC", Value.TRUE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("policy-a", "policy-b", "policy-c"));
                }
            }
        }

        @Test
        @DisplayName("aggregates attributes when first policy permits (short-circuit with attributes)")
        void aggregatesAttributesOnShortCircuit() throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "short-circuit"
                    first or abstain errors propagate

                    policy "permits-immediately"
                    permit
                      <test.attr1>;

                    policy "never-evaluated"
                    deny
                      <test.never>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attr1", Value.TRUE);
                broker.register("test.never", Value.TRUE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                    assertVoteHasAllTheseContributing(vote, List.of("permits-immediately"));
                }
            }
        }

        @Test
        @DisplayName("aggregates attributes from all NOT_APPLICABLE policies when none match")
        void aggregatesAttributesWhenAllNotApplicable() throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "all-not-applicable"
                    first or abstain errors propagate

                    policy "policy-x"
                    permit
                      <test.attrX>;

                    policy "policy-y"
                    permit
                      <test.attrY>;
                    """);
            val ctx      = evaluationContext(parseSubscription("""
                    { "subject": "alice", "action": "read", "resource": "data" }
                    """));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attrX", Value.FALSE);
                broker.register("test.attrY", Value.FALSE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
                    assertVoteHasAllTheseContributing(vote, List.of("policy-x", "policy-y"));
                }
            }
        }
    }

    @Nested
    @DisplayName("Error handling permutations")
    class ErrorHandlingPermutations {

        @Test
        @DisplayName("errors abstain: set abstains on errors, returns NOT_APPLICABLE")
        void whenErrorsAbstainThenSetAbstainsOnError() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors abstain

                    policy "errors-policy"
                    permit
                      subject.missing.field;

                    policy "fallback"
                    deny
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            // Error makes set INDETERMINATE, errors abstain -> NOT_APPLICABLE
            // Fallback policy is NOT evaluated (errors stops first)
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
                assertVoteHasAllTheseContributing(r, List.of("errors-policy"));
            });
        }

        @Test
        @DisplayName("errors propagate: INDETERMINATE stops evaluation and returns INDETERMINATE")
        void whenErrorsPropagateThenIndeterminateStopsEvaluation() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "errors-policy"
                    permit
                      subject.missing.field;

                    policy "fallback"
                    deny
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertVoteHasAllTheseContributing(r, List.of("errors-policy"));
            });
        }

        static Stream<Arguments> errorsAbstainOverridesDefaultCases() {
            return Stream.of(arguments("first or deny errors abstain", "permit"),
                    arguments("first or permit errors abstain", "deny"));
        }

        @MethodSource("errorsAbstainOverridesDefaultCases")
        @DisplayName("errors abstain overrides default decision")
        @ParameterizedTest(name = "{0}: errors causes abstain (NOT default)")
        void whenErrorsAbstainThenOverridesDefaultDecision(String algorithm, String effect) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "errors-policy"
                    %s
                      subject.missing.field;
                    """.formatted(algorithm, effect));
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            // Error handling (abstain) takes precedence over default vote
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        }

        static Stream<Arguments> errorsPropagateReturnsIndeterminateCases() {
            return Stream.of(arguments("first or deny errors propagate", "permit"),
                    arguments("first or permit errors propagate", "deny"));
        }

        @DisplayName("errors propagate returns INDETERMINATE")
        @MethodSource("errorsPropagateReturnsIndeterminateCases")
        @ParameterizedTest(name = "{0}: errors returns INDETERMINATE")
        void whenErrorsPropagateThenReturnsIndeterminate(String algorithm, String effect) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "errors-policy"
                    %s
                      subject.missing.field;

                    policy "fallback"
                    %s
                    """.formatted(algorithm, effect, "permit".equals(effect) ? "deny" : "permit"));
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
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
                    set "single"
                    first or abstain errors propagate

                    policy "only-one"
                    suspend
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                assertVoteHasAllTheseContributing(r, List.of("only-one"));
            });
        }

        @Test
        @DisplayName("single SUSPEND with matching body returns SUSPEND")
        void whenSinglePolicySuspendBodyMatchesThenReturnsSuspend() {
            val compiled = compilePolicySet("""
                    set "single"
                    first or abstain errors propagate

                    policy "matches"
                    suspend
                      subject == "alice";
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("single SUSPEND with non-matching body returns default")
        void whenSinglePolicySuspendBodyDoesNotMatchThenReturnsDefault() {
            val compiled = compilePolicySet("""
                    set "single"
                    first or abstain errors propagate

                    policy "never-matches"
                    suspend
                      false;
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        }

        static Stream<Arguments> firstEffectWinsCases() {
            return Stream.of(arguments("SUSPEND first beats PERMIT", "suspend", "permit", Decision.SUSPEND),
                    arguments("SUSPEND first beats DENY", "suspend", "deny", Decision.SUSPEND),
                    arguments("PERMIT first beats SUSPEND", "permit", "suspend", Decision.PERMIT),
                    arguments("DENY first beats SUSPEND", "deny", "suspend", Decision.DENY));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("firstEffectWinsCases")
        @DisplayName("first applicable effect wins regardless of which it is")
        void whenTwoConcreteEffectsThenFirstWins(String description, String firstEffect, String secondEffect,
                Decision expected) {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "first-policy"
                    %s

                    policy "second-policy"
                    %s
                    """.formatted(firstEffect, secondEffect));
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(expected);
                assertVoteHasAllTheseContributing(r, List.of("first-policy"));
            });
        }

        @Test
        @DisplayName("NOT_APPLICABLE then SUSPEND: SUSPEND wins")
        void whenNotApplicableThenSuspendThenReturnsSuspend() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "skipped"
                    permit
                      false;

                    policy "suspending"
                    suspend
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                assertVoteHasAllTheseContributing(r, List.of("skipped", "suspending"));
            });
        }

        @Test
        @DisplayName("multiple NOT_APPLICABLE then SUSPEND: all skipped, SUSPEND wins")
        void whenMultipleNotApplicableThenSuspendThenReturnsSuspend() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "skip-1"
                    permit
                      false;

                    policy "skip-2"
                    deny
                      false;

                    policy "suspending"
                    suspend

                    policy "trailing-permit"
                    permit
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                assertVoteHasAllTheseContributing(r, List.of("skip-1", "skip-2", "suspending"));
            });
        }

        @Test
        @DisplayName("SUSPEND with obligation: constraint preserved")
        void whenSuspendWithObligationThenObligationPreserved() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "suspending"
                    suspend
                    obligation
                        { "type": "logSuspend" }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND),
                    r -> assertThat(r.authorizationDecision().obligations()).isNotEmpty());
        }

        @Test
        @DisplayName("SUSPEND with advice: constraint preserved")
        void whenSuspendWithAdviceThenAdvicePreserved() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "suspending"
                    suspend
                    advice
                        { "type": "notifySuspend" }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND),
                    r -> assertThat(r.authorizationDecision().advice()).isNotEmpty());
        }

        @Test
        @DisplayName("SUSPEND with transform: resource transformed")
        void whenSuspendWithTransformThenResourceTransformed() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "suspending"
                    suspend
                    transform
                        { "redacted": true }
                    """);
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND),
                    r -> assertThat(r.authorizationDecision().resource()).isNotEqualTo(Value.UNDEFINED));
        }

        @Test
        @DisplayName("INDETERMINATE first, SUSPEND second, errors propagate -> INDETERMINATE")
        void whenIndeterminateFirstSuspendSecondErrorsPropagateThenReturnsIndeterminate() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "errors-policy"
                    permit
                      subject.missing.field;

                    policy "suspending"
                    suspend
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
            assertVoteHasAllTheseContributing(result, List.of("errors-policy"));
        }

        @Test
        @DisplayName("INDETERMINATE first, SUSPEND second, errors abstain -> NOT_APPLICABLE")
        void whenIndeterminateFirstSuspendSecondErrorsAbstainThenReturnsNotApplicable() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors abstain

                    policy "errors-policy"
                    permit
                      subject.missing.field;

                    policy "suspending"
                    suspend
                    """);
            val ctx      = subscriptionContext("""
                    { "subject": "simple-string", "action": "read", "resource": "data" }
                    """);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
            assertVoteHasAllTheseContributing(result, List.of("errors-policy"));
        }

        @Test
        @DisplayName("static SUSPEND first beats subsequent streaming policies (compile-time short-circuit)")
        void whenStaticSuspendFirstWithStreamingFallbackThenSuspendWins() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "static-suspend"
                    suspend

                    policy "stream-permit"
                    permit
                      <test.attr>;
                    """);

            val voter = compiled.applicabilityAndVote();
            assertThat(voter).as("Expected static short-circuit to a Vote").isInstanceOf(Vote.class);

            val vote = (Vote) voter;
            assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertVoteHasAllTheseContributing(vote, List.of("static-suspend"));
        }

        @Test
        @DisplayName("streaming policy emits SUSPEND: returns SUSPEND")
        void whenStreamingPolicyEmitsSuspendThenReturnsSuspend() throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "test"
                    first or abstain errors propagate

                    policy "stream-suspend"
                    suspend
                      <test.attr>;

                    policy "fallback-permit"
                    permit
                    """);
            val ctx      = evaluationContext(parseSubscription(DEFAULT_SUBSCRIPTION));
            assertThat(compiled.applicabilityAndVote()).as("Expected stream stratum").isInstanceOf(StreamVoter.class);

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attr", Value.TRUE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                    assertVoteHasAllTheseContributing(vote, List.of("stream-suspend"));
                }
            }
        }

        static Stream<Arguments> errorHandlingDoesNotAffectSuspendCases() {
            return Stream.of(arguments("errors abstain", "first or abstain"),
                    arguments("errors propagate", "first or abstain errors propagate"));
        }

        @MethodSource("errorHandlingDoesNotAffectSuspendCases")
        @DisplayName("error handling does not affect a SUSPEND vote")
        @ParameterizedTest(name = "{0} passes SUSPEND through unchanged")
        void whenSuspendVoteUnderAnyErrorHandlingThenReturnsSuspend(String description, String algorithm) {
            val compiled = compilePolicySet("""
                    set "test"
                    %s

                    policy "suspending"
                    suspend
                    """.formatted(algorithm));
            val ctx      = subscriptionContext(DEFAULT_SUBSCRIPTION);
            val result   = evaluatePolicySet(compiled, ctx);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("attribute aggregation: NOT_APPLICABLE chain ending in SUSPEND aggregates attributes")
        void whenChainOfNotApplicableEndingInSuspendThenAttributesAggregated() throws InterruptedException {
            val compiled = compilePolicySet("""
                    set "attribute-chain"
                    first or abstain errors propagate

                    policy "policy-a"
                    permit
                      <test.attrA>;

                    policy "policy-b"
                    permit
                      <test.attrB>;

                    policy "policy-c"
                    suspend
                      <test.attrC>;
                    """);
            val ctx      = evaluationContext(parseSubscription(DEFAULT_SUBSCRIPTION));

            try (val broker = new TestAttributeBroker()) {
                broker.register("test.attrA", Value.FALSE);
                broker.register("test.attrB", Value.FALSE);
                broker.register("test.attrC", Value.TRUE);
                try (val stream = VoterEvaluator.evaluate(compiled.applicabilityAndVote(), ctx, broker)) {
                    val vote = stream.awaitNext();
                    assertThat(vote.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                    assertVoteHasAllTheseContributing(vote, List.of("policy-a", "policy-b", "policy-c"));
                }
            }
        }
    }

    @Nested
    @DisplayName("Erroring first-applicable includes the tail potential in the outcome")
    class ErroringFirstApplicableOutcome {

        private static final String ERRORING_SUBSCRIPTION = """
                { "subject": "alice", "action": "read", "resource": "data" }
                """;

        @Test
        @DisplayName("erroring permit then deny yields INDETERMINATE with PERMIT_OR_DENY potential")
        void whenErroringPermitThenDenyThenOutcomeIncludesTailDeny() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or permit errors propagate

                    policy "errors"
                    permit
                        subject.missing.field;

                    policy "tail-deny"
                    deny
                    """);
            val result   = evaluatePolicySet(compiled, subscriptionContext(ERRORING_SUBSCRIPTION));

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
            });
        }

        @Test
        @DisplayName("erroring permit then suspend yields INDETERMINATE with PERMIT_OR_SUSPEND potential")
        void whenErroringPermitThenSuspendThenOutcomeIncludesTailSuspend() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or permit errors propagate

                    policy "errors"
                    permit
                        subject.missing.field;

                    policy "tail-suspend"
                    suspend
                    """);
            val result   = evaluatePolicySet(compiled, subscriptionContext(ERRORING_SUBSCRIPTION));

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("a concrete (non-erroring) first-applicable carries only its own outcome, tail excluded")
        void whenConcreteFirstApplicableThenTailExcluded() {
            val compiled = compilePolicySet("""
                    set "test"
                    first or permit errors propagate

                    policy "applies"
                    permit

                    policy "tail-deny"
                    deny
                    """);
            val result   = evaluatePolicySet(compiled, subscriptionContext(ERRORING_SUBSCRIPTION));

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT);
            });
        }
    }
}
