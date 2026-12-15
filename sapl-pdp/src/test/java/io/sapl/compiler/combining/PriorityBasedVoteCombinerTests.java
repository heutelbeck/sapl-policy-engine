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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.ast.Outcome;
import io.sapl.compiler.document.Vote;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static io.sapl.compiler.combining.VoteTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PriorityBasedVoteCombiner")
class PriorityBasedVoteCombinerTests {

    static Vote permitWithResource(String name, Value resource) {
        return Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, resource,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote permitWithObligations(String name, Value... obligations) {
        val obligationsArray = ArrayValue.builder();
        for (var o : obligations) {
            obligationsArray.add(o);
        }
        return Vote.of(Decision.PERMIT, obligationsArray.build(), Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote suspendWithObligations(String name, Value... obligations) {
        val obligationsArray = ArrayValue.builder();
        for (var o : obligations) {
            obligationsArray.add(o);
        }
        return Vote.of(Decision.SUSPEND, obligationsArray.build(), Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.SUSPEND));
    }

    static Vote permitWithAdvice(String name, Value... advice) {
        val adviceArray = ArrayValue.builder();
        for (var a : advice) {
            adviceArray.add(a);
        }
        return Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, adviceArray.build(), Value.UNDEFINED,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote voteWithNullOutcome(Decision decision, String name) {
        return new Vote(new AuthorizationDecision(decision, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED),
                List.of(), List.of(), testMetadata(name, null), null);
    }

    static Vote indeterminateWithNullOutcome(String name) {
        return new Vote(AuthorizationDecision.INDETERMINATE, List.of(Value.error("test error")), List.of(),
                testMetadata(name, null), null);
    }

    @Nested
    @DisplayName("combineMultipleVotes")
    class CombineMultipleVotesTests {

        @Test
        @DisplayName("empty list returns abstain")
        void whenEmptyListThenReturnsAbstain() {
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(new ArrayList<>(), Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        }

        @Test
        @DisplayName("a NOT_APPLICABLE accumulator replaced by an INDETERMINATE vote preserves that vote's errors")
        void whenNotApplicableReplacedByIndeterminateThenErrorsPreserved() {
            val indeterminate = indeterminateVote("policy-1", Outcome.PERMIT);
            val votes         = new ArrayList<>(List.of(indeterminate));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
            assertThat(result.errors()).isNotEmpty();
        }

        @Test
        @DisplayName("single vote is wrapped with itself as contributing vote")
        void whenSingleVoteThenWrappedWithContributingVote() {
            val vote   = permitVote("policy-1");
            val votes  = new ArrayList<>(List.of(vote));
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
            assertThat(result.contributingVotes()).hasSize(1).first()
                    .satisfies(v -> assertThat(v.voter().name()).isEqualTo("policy-1"));
        }

        @Test
        @DisplayName("multiple votes are combined and all contributing")
        void whenMultipleVotesThenAllContributing() {
            val votes  = new ArrayList<>(List.of(denyVote("policy-1"), denyVote("policy-2"), permitVote("policy-3")));
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }

        @Test
        @DisplayName("a blocked result still folds every vote")
        void whenFailedVoteBlocksThenEveryVoteIsFolded() {
            // The failed vote could have been the PERMIT that wins over both DENY votes.
            val votes  = new ArrayList<>(
                    List.of(denyVote("policy-1"), indeterminateVote("policy-2", Outcome.PERMIT), denyVote("policy-3")));
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                        .containsExactly("policy-1", "policy-2", "policy-3");
            });
        }

        @Test
        @DisplayName("a failed vote that cannot change the result does not block")
        void whenFailedVoteCannotChangeTheResultThenItDoesNotBlock() {
            // A failed DENY stands below PERMIT under priority permit, so PERMIT wins.
            val votes  = new ArrayList<>(
                    List.of(denyVote("policy-1"), indeterminateVote("policy-2", Outcome.DENY), permitVote("policy-3")));
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }

        @Test
        @DisplayName("an accumulated failed vote that cannot change the result does not block")
        void whenAccumulatedFailedVoteCannotChangeTheResultThenItDoesNotBlock() {
            // A failed PERMIT stands below DENY under priority deny, so DENY wins.
            val votes  = new ArrayList<>(List.of(indeterminateVote("policy-1", Outcome.PERMIT), denyVote("policy-2")));
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.DENY, TEST_METADATA);

            // DENY priority wins, all votes considered
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.DENY);
                assertThat(r.contributingVotes()).hasSize(2);
            });
        }

        @Test
        @DisplayName("folds every vote after the priority decision: collects constraints")
        void whenPriorityThenContinuesToCollectConstraints() {
            val obligation1 = Value.of("obligation-1");
            val obligation2 = Value.of("obligation-2");
            val votes       = new ArrayList<>(List.of(permitWithObligations("policy-1", obligation1),
                    denyVote("policy-2"), permitWithObligations("policy-3", obligation2)));
            val result      = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat((List<Value>) r.authorizationDecision().obligations()).containsExactly(obligation1,
                        obligation2);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }
    }

    @Nested
    @DisplayName("combineVotes basic decision logic")
    class CombineVotesBasicDecisionTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource("basicDecisionCases")
        @DisplayName("basic decision combining")
        void basicDecisionCases(String description, Vote accVote, Vote newVote, Decision priority,
                Decision expectedDecision) {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(accVote, TEST_METADATA);
            val result      = PriorityBasedVoteCombiner.combineVotes(accumulator, newVote, priority, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }

        static Stream<Arguments> basicDecisionCases() {
            return Stream.of(
                    // Same decisions merge
                    arguments("both PERMIT merges to PERMIT", permitVote("a"), permitVote("b"), Decision.PERMIT,
                            Decision.PERMIT),
                    arguments("both DENY merges to DENY", denyVote("a"), denyVote("b"), Decision.DENY, Decision.DENY),

                    // Priority wins in PERMIT vs DENY
                    arguments("DENY vs PERMIT with permit-overrides returns PERMIT", denyVote("a"), permitVote("b"),
                            Decision.PERMIT, Decision.PERMIT),
                    arguments("DENY vs PERMIT with deny-overrides returns DENY", denyVote("a"), permitVote("b"),
                            Decision.DENY, Decision.DENY));
        }
    }

    @Nested
    @DisplayName("combineVotes extended indeterminate logic")
    class CombineVotesExtendedIndeterminateTests {

        @ParameterizedTest(name = "priority {0}")
        @EnumSource(value = Decision.class, names = { "PERMIT", "DENY", "SUSPEND" })
        @DisplayName("an abstaining policy preserves the other policy's error and possible effects in either order")
        void whenAPolicyAbstainsThenTheErrorAndItsPossibleEffectsSurvive(Decision priority) {
            val error      = indeterminateVote("alarm", Outcome.DENY);
            val abstention = Vote.abstain(testMetadata("exception", Outcome.PERMIT));

            for (val votes : List.of(List.of(error, abstention), List.of(abstention, error))) {
                val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(votes.getFirst(), TEST_METADATA);
                val result      = PriorityBasedVoteCombiner.combineVotes(accumulator, votes.getLast(), priority,
                        TEST_METADATA);

                assertThat(result).isEqualTo(
                        new Vote(error.authorizationDecision(), error.errors(), votes, TEST_METADATA, error.outcome()));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("extendedIndeterminateCases")
        @DisplayName("extended indeterminate handling")
        void extendedIndeterminateCases(String description, Vote accVote, Vote newVote, Decision priority,
                Decision expectedDecision, Outcome expectedOutcome) {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(accVote, TEST_METADATA);
            val result      = PriorityBasedVoteCombiner.combineVotes(accumulator, newVote, priority, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).as("decision").isEqualTo(expectedDecision);
                assertThat(r.outcome()).as("outcome").isEqualTo(expectedOutcome);
            });
        }

        static Stream<Arguments> extendedIndeterminateCases() {
            return Stream.of(
                    // A failed vote that could have been the priority decision blocks (priority permit)
                    arguments("DENY + INDET(PERMIT) blocks under priority permit", denyVote("a"),
                            indeterminateVote("b", Outcome.PERMIT), Decision.PERMIT, Decision.INDETERMINATE,
                            Outcome.PERMIT_OR_DENY),
                    arguments("DENY + INDET(PERMIT_OR_DENY) blocks under priority permit", denyVote("a"),
                            indeterminateVote("b", Outcome.PERMIT_OR_DENY), Decision.PERMIT, Decision.INDETERMINATE,
                            Outcome.PERMIT_OR_DENY),

                    // A failed vote that could only have agreed with the result does not count
                    arguments("DENY + INDET(DENY) under priority permit: DENY wins", denyVote("a"),
                            indeterminateVote("b", Outcome.DENY), Decision.PERMIT, Decision.DENY, Outcome.DENY),

                    // The priority decision wins over an accumulated failed vote of a weaker effect
                    arguments("INDET(DENY) + PERMIT: priority wins over the failed weaker vote",
                            indeterminateVote("a", Outcome.DENY), permitVote("b"), Decision.PERMIT, Decision.PERMIT,
                            Outcome.PERMIT),

                    // The accumulated priority decision wins over a new failed vote of a weaker effect
                    arguments("PERMIT + INDET(DENY): priority wins over the failed weaker vote", permitVote("a"),
                            indeterminateVote("b", Outcome.DENY), Decision.PERMIT, Decision.PERMIT, Outcome.PERMIT),

                    // A failed vote that could only have been equal to the winner blocks
                    // only if its voter has constraints
                    arguments("INDET(PERMIT) + PERMIT: failed vote without constraints changes nothing",
                            indeterminateVote("a", Outcome.PERMIT), permitVote("b"), Decision.PERMIT, Decision.PERMIT,
                            Outcome.PERMIT),
                    arguments("INDET(PERMIT_OR_DENY) + PERMIT: failed vote without constraints changes nothing",
                            indeterminateVote("a", Outcome.PERMIT_OR_DENY), permitVote("b"), Decision.PERMIT,
                            Decision.PERMIT, Outcome.PERMIT),
                    arguments("INDET(PERMIT) with constraints + PERMIT: possible constraints block",
                            indeterminateVoteWithConstraints("a", Outcome.PERMIT), permitVote("b"), Decision.PERMIT,
                            Decision.INDETERMINATE, Outcome.PERMIT),
                    arguments("PERMIT + INDET(PERMIT) with constraints: possible constraints block (deny-overrides)",
                            permitVote("a"), indeterminateVoteWithConstraints("b", Outcome.PERMIT), Decision.DENY,
                            Decision.INDETERMINATE, Outcome.PERMIT),
                    arguments("INDET(PERMIT_OR_DENY_OR_SUSPEND) + DENY: nothing stronger possible (deny-overrides)",
                            indeterminateVote("a", Outcome.PERMIT_OR_DENY_OR_SUSPEND), denyVote("b"), Decision.DENY,
                            Decision.DENY, Outcome.DENY),

                    // A failed vote that could have been stronger than the winner blocks
                    arguments("PERMIT + INDET(SUSPEND): suspend is stronger than permit under priority deny",
                            permitVote("a"), indeterminateVote("b", Outcome.SUSPEND), Decision.DENY,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_SUSPEND),
                    arguments("SUSPEND + INDET(PERMIT): permit is weaker than suspend under priority deny",
                            suspendVote("a"), indeterminateVote("b", Outcome.PERMIT), Decision.DENY, Decision.SUSPEND,
                            Outcome.SUSPEND),
                    arguments("DENY + INDET(SUSPEND): suspend is stronger than deny under priority permit",
                            denyVote("a"), indeterminateVote("b", Outcome.SUSPEND), Decision.PERMIT,
                            Decision.INDETERMINATE, Outcome.DENY_OR_SUSPEND),
                    arguments("PERMIT + INDET(DENY): deny is stronger than permit under priority suspend",
                            permitVote("a"), indeterminateVote("b", Outcome.DENY), Decision.SUSPEND,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),

                    // An abstention never hides a failed vote
                    arguments("INDET(PERMIT) + NOT_APPLICABLE: the failed vote stands",
                            indeterminateVote("a", Outcome.PERMIT), notApplicableVote("b"), Decision.DENY,
                            Decision.INDETERMINATE, Outcome.PERMIT),

                    // Non-priority vs accumulated INDETERMINATE
                    arguments("INDET(DENY) + DENY: the failed vote does not count beside the same decision",
                            indeterminateVote("a", Outcome.DENY), denyVote("b"), Decision.PERMIT, Decision.DENY,
                            Outcome.DENY),
                    arguments("INDET(PERMIT) + DENY: the failed priority vote blocks",
                            indeterminateVote("a", Outcome.PERMIT), denyVote("b"), Decision.PERMIT,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),

                    // Two INDETERMINATEs combine outcomes
                    arguments("INDET(PERMIT) + INDET(DENY) combines to INDET(PERMIT_OR_DENY)",
                            indeterminateVote("a", Outcome.PERMIT), indeterminateVote("b", Outcome.DENY),
                            Decision.PERMIT, Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),
                    arguments("INDET(DENY) + INDET(DENY) stays INDET(DENY)", indeterminateVote("a", Outcome.DENY),
                            indeterminateVote("b", Outcome.DENY), Decision.PERMIT, Decision.INDETERMINATE,
                            Outcome.DENY),

                    // Priority deny (a failed PERMIT stands below DENY)
                    arguments("PERMIT + INDET(PERMIT) under priority deny: PERMIT wins", permitVote("a"),
                            indeterminateVote("b", Outcome.PERMIT), Decision.DENY, Decision.PERMIT, Outcome.PERMIT),
                    arguments("PERMIT + INDET(DENY) blocks under priority deny", permitVote("a"),
                            indeterminateVote("b", Outcome.DENY), Decision.DENY, Decision.INDETERMINATE,
                            Outcome.PERMIT_OR_DENY),
                    arguments("INDET(PERMIT) + DENY: priority wins over the failed weaker vote (priority deny)",
                            indeterminateVote("a", Outcome.PERMIT), denyVote("b"), Decision.DENY, Decision.DENY,
                            Outcome.DENY));
        }
    }

    @Nested
    @DisplayName("transformation uncertainty")
    class TransformationUncertaintyTests {

        record TransformationCase(
                String description,
                Value vote1Resource,
                Value vote2Resource,
                Decision expectedDecision,
                Value expectedResource) {

            @Override
            public @NonNull String toString() {
                return description;
            }
        }

        static Stream<Arguments> transformationCases() {
            return Stream.of(
                    arguments(new TransformationCase("both have resource transformation returns INDETERMINATE",
                            Value.of("resource-1"), Value.of("resource-2"), Decision.INDETERMINATE, Value.UNDEFINED)),
                    arguments(new TransformationCase("identical resource transformations merge", Value.of("resource-1"),
                            Value.of("resource-1"), Decision.PERMIT, Value.of("resource-1"))),
                    arguments(new TransformationCase("only accumulator has resource, merges with that resource",
                            Value.of("resource-1"), Value.UNDEFINED, Decision.PERMIT, Value.of("resource-1"))),
                    arguments(new TransformationCase("only new vote has resource, merges with that resource",
                            Value.UNDEFINED, Value.of("resource-2"), Decision.PERMIT, Value.of("resource-2"))),
                    arguments(new TransformationCase("neither has resource, merges with UNDEFINED", Value.UNDEFINED,
                            Value.UNDEFINED, Decision.PERMIT, Value.UNDEFINED)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("transformationCases")
        void transformationCases(TransformationCase testCase) {
            val vote1       = permitWithResource("policy-1", testCase.vote1Resource());
            val vote2       = permitWithResource("policy-2", testCase.vote2Resource());
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision()).satisfies(authz -> {
                assertThat(authz.decision()).isEqualTo(testCase.expectedDecision());
                assertThat(authz.resource()).isEqualTo(testCase.expectedResource());
            });
        }

        @Test
        @DisplayName("transformation uncertainty creates error message")
        void whenTransformationUncertaintyThenCreatesErrorMessage() {
            val vote1       = permitWithResource("policy-1", Value.of("resource-1"));
            val vote2       = permitWithResource("policy-2", Value.of("resource-2"));
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).contains("Transformation uncertainty"));
        }
    }

    @Nested
    @DisplayName("constraint merging")
    class ConstraintMergingTests {

        @Test
        @DisplayName("obligations are appended from both votes")
        void whenBothHaveObligationsThenAppended() {
            val obligation1 = Value.of("obligation-1");
            val obligation2 = Value.of("obligation-2");
            val vote1       = permitWithObligations("policy-1", obligation1);
            val vote2       = permitWithObligations("policy-2", obligation2);
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat((List<Value>) result.authorizationDecision().obligations()).containsExactly(obligation1,
                    obligation2);
        }

        @Test
        @DisplayName("advice are appended from both votes")
        void whenBothHaveAdviceThenAppended() {
            val advice1     = Value.of("advice-1");
            val advice2     = Value.of("advice-2");
            val vote1       = permitWithAdvice("policy-1", advice1);
            val vote2       = permitWithAdvice("policy-2", advice2);
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat((List<Value>) result.authorizationDecision().advice()).containsExactly(advice1, advice2);
        }

        @Test
        @DisplayName("empty obligations remain empty when no obligations present")
        void whenNoObligationsThenEmpty() {
            val vote1       = permitVote("policy-1");
            val vote2       = permitVote("policy-2");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat((List<Value>) result.authorizationDecision().obligations()).isEmpty();
        }
    }

    @Nested
    @DisplayName("error propagation")
    class ErrorPropagationTests {

        @Test
        @DisplayName("a failed vote that blocks passes its errors to the result")
        void whenFailedVoteBlocksThenErrorsPropagated() {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("a"), TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, indeterminateVote("b", Outcome.PERMIT),
                    Decision.PERMIT, TEST_METADATA);

            assertThat(result.errors()).isNotEmpty();
        }

        @Test
        @DisplayName("a failed vote that does not count leaves no errors in the result")
        void whenFailedVoteDoesNotCountThenErrorsCleared() {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("a"), TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, indeterminateVote("b", Outcome.DENY),
                    Decision.PERMIT, TEST_METADATA);

            assertThat(result.errors()).isEmpty();
        }

        @Test
        @DisplayName("accumulated failed vote with constraints preserves errors when the same decision arrives")
        void whenAccumulatedFailedVoteWithConstraintsBlocksThenErrorsPreserved() {
            val accumulator = PriorityBasedVoteCombiner
                    .accumulatorVoteFrom(indeterminateVoteWithConstraints("a", Outcome.PERMIT), TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, permitVote("b"), Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.errors()).isNotEmpty();
        }

        @Test
        @DisplayName("an accumulated failed vote that does not count leaves no errors when priority arrives")
        void whenAccumulatedFailedVoteDoesNotCountThenErrorsCleared() {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(indeterminateVote("a", Outcome.DENY),
                    TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, permitVote("b"), Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.errors()).isEmpty();
        }
    }

    @Nested
    @DisplayName("accumulatorVoteFrom")
    class AccumulatorVoteFromTests {

        @Test
        @DisplayName("preserves authorization decision from original vote")
        void whenCalledThenPreservesAuthorizationDecision() {
            val vote   = permitVote("original");
            val result = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(result.authorizationDecision()).isEqualTo(vote.authorizationDecision());
        }

        @Test
        @DisplayName("preserves errors from original vote")
        void whenCalledThenPreservesErrors() {
            val vote   = indeterminateVote("original", Outcome.PERMIT);
            val result = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(result.errors()).isEqualTo(vote.errors());
        }

        @Test
        @DisplayName("sets contributing votes to contain the original vote")
        void whenCalledThenSetsContributingVotes() {
            val vote   = permitVote("original");
            val result = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(result.contributingVotes()).containsExactly(vote);
        }

        @Test
        @DisplayName("uses provided voter metadata")
        void whenCalledThenUsesProvidedMetadata() {
            val vote     = permitVote("original");
            val metadata = testMetadata("new-metadata", Outcome.PERMIT);
            val result   = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote, metadata);

            assertThat(result.voter().name()).isEqualTo("new-metadata");
        }

        @Test
        @DisplayName("preserves outcome from original vote")
        void whenCalledThenPreservesOutcome() {
            val vote   = indeterminateVote("original", Outcome.DENY);
            val result = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(result.outcome()).isEqualTo(Outcome.DENY);
        }
    }

    @Nested
    @DisplayName("Conflicting transformations on the winning effect")
    class ConflictingTransformations {

        static Vote permitConflict() {
            return PriorityBasedVoteCombiner
                    .combineMultipleVotes(List.of(permitWithResource("onsite", Value.of("floor")),
                            permitWithResource("remote", Value.of("zone"))), Decision.DENY, TEST_METADATA);
        }

        @ParameterizedTest(name = "order {0}, {1}, {2}")
        @CsvSource({ "0,1,2", "0,2,1", "1,0,2", "1,2,0", "2,0,1", "2,1,0" })
        @DisplayName("an additional permit leaves both distinct transformed resources ambiguous")
        void whenWinningTransformationsDisagreeThenEveryOrderIsIndeterminate(int first, int second, int third) {
            val votes   = List.of(permitWithResource("onsite", Value.of("floor")),
                    permitWithResource("remote", Value.of("zone")), permitWithObligations("audit", Value.of("log")));
            val ordered = List.of(votes.get(first), votes.get(second), votes.get(third));
            val result  = PriorityBasedVoteCombiner.combineMultipleVotes(ordered, Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision()).isEqualTo(AuthorizationDecision.INDETERMINATE);
            assertThat(result.errors()).hasSize(1);
            assertThat(result.contributingVotes()).containsExactlyElementsOf(ordered);
        }

        @Test
        @DisplayName("suspend outranks the conflicting permits under deny priority")
        void whenAHigherConcreteEffectAppliesThenItsConstraintsWin() {
            val suspend = suspendWithObligations("inspection", Value.of("review"));
            val result  = PriorityBasedVoteCombiner.combineMultipleVotes(permitConflict(), List.of(suspend),
                    Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision()).isEqualTo(suspend.authorizationDecision());
            assertThat(result.outcome()).isEqualTo(Outcome.SUSPEND);
        }

        @Test
        @DisplayName("a conflict within a finalized child contributes its ordinary indeterminate outcome")
        void whenAFinalizedSetConflictIsNoncriticalThenTheParentCanPermit() {
            val child   = permitConflict().finalizeVote(DefaultDecision.DENY, ErrorHandling.PROPAGATE);
            val sibling = permitWithObligations("supervisor", Value.of("log"));
            val result  = PriorityBasedVoteCombiner.combineMultipleVotes(List.of(child, sibling), Decision.DENY,
                    TEST_METADATA);

            assertThat(result.authorizationDecision()).isEqualTo(sibling.authorizationDecision());
        }
    }

    @Nested
    @DisplayName("null outcome edge cases")
    class NullOutcomeEdgeCasesTests {

        @Test
        @DisplayName("new INDETERMINATE vote without an outcome blocks")
        void whenNewIndeterminateHasNullOutcomeThenItBlocks() {
            val vote1       = denyVote("policy-1");
            val vote2       = indeterminateWithNullOutcome("policy-2");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("null outcome in accumulated vote combined with non-null")
        void whenAccumulatorHasNullOutcomeThenCombinesWithNewOutcome() {
            val vote1       = voteWithNullOutcome(Decision.DENY, "policy-1");
            val vote2       = denyVote("policy-2");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.outcome()).isEqualTo(Outcome.DENY);
        }

        @Test
        @DisplayName("non-null outcome combined with null returns non-null")
        void whenNewVoteHasNullOutcomeThenReturnsAccumulatorOutcome() {
            val vote1       = denyVote("policy-1");
            val vote2       = voteWithNullOutcome(Decision.DENY, "policy-2");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.outcome()).isEqualTo(Outcome.DENY);
        }
    }

    @Nested
    @DisplayName("empty contributing votes edge case")
    class EmptyContributingVotesTests {

        @Test
        @DisplayName("accumulator with empty contributing votes list")
        void whenAccumulatorHasEmptyContributingVotesThenAppendWorks() {
            val accVote = new Vote(
                    new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED),
                    List.of(), List.of(), testMetadata("acc", Outcome.PERMIT), Outcome.PERMIT);
            val newVote = permitVote("policy-2");

            val result = PriorityBasedVoteCombiner.combineVotes(accVote, newVote, Decision.PERMIT, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("contributing votes tracking")
    class ContributingVotesTrackingTests {

        @Test
        @DisplayName("combined vote contains all contributing votes")
        void whenCombinedThenContainsAllContributingVotes() {
            val vote1       = permitVote("policy-1");
            val vote2       = permitVote("policy-2");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineVotes(accumulator, vote2, Decision.PERMIT, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name())
                    .containsExactly("policy-1", "policy-2");
        }

        @Test
        @DisplayName("contributing votes accumulate through multiple combines")
        void whenMultipleCombinesThenVotesAccumulate() {
            val votes = new ArrayList<>(
                    List.of(permitVote("policy-1"), permitVote("policy-2"), permitVote("policy-3")));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.PERMIT, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                    .containsExactly("policy-1", "policy-2", "policy-3");
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes with accumulator")
    class CombineMultipleVotesWithAccumulatorTests {

        @Test
        @DisplayName("empty list returns accumulator unchanged")
        void whenEmptyListThenReturnsAccumulatorUnchanged() {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, List.of(), Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(1).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing");
            });
        }

        @Test
        @DisplayName("accumulator contributing votes are preserved")
        void whenAccumulatorHasContributingVotesThenPreserved() {
            val preExisting = permitVote("pre-existing");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(denyVote("policy-1"), permitVote("policy-2"));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "policy-1", "policy-2");
        }

        @Test
        @DisplayName("accumulator itself is not added as contribution")
        void whenAccumulatorUsedThenNotAddedAsContribution() {
            val preExisting = permitVote("pre-existing");
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "policy-1");
        }

        @Test
        @DisplayName("priority decision is correctly determined with accumulator")
        void whenPriorityInNewVotesThenWins() {
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(denyVote("policy-1"), permitVote("policy-2"));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("a blocked accumulator still folds every vote")
        void whenAccumulatorIsBlockedThenEveryVoteIsFolded() {
            val errorVote   = indeterminateVoteWithConstraints("pre-existing", Outcome.PERMIT);
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(errorVote, TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"), permitVote("policy-2"));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing", "policy-1", "policy-2");
            });
        }

        @Test
        @DisplayName("INDETERMINATE in accumulator that cannot change the result does not block")
        void whenAccumulatorHasIndeterminateThatCannotChangeTheResultThenItDoesNotBlock() {
            val errorVote   = indeterminateVote("pre-existing", Outcome.DENY);
            val accumulator = PriorityBasedVoteCombiner.accumulatorVoteFrom(errorVote, TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(2);
            });
        }

        @Test
        @DisplayName("constraints from accumulator and new votes are merged")
        void whenBothHaveConstraintsThenMerged() {
            val obligation1 = Value.of("obligation-1");
            val obligation2 = Value.of("obligation-2");
            val accumulator = PriorityBasedVoteCombiner
                    .accumulatorVoteFrom(permitWithObligations("pre-existing", obligation1), TEST_METADATA);
            val newVotes    = List.of(permitWithObligations("policy-1", obligation2));

            val result = PriorityBasedVoteCombiner.combineMultipleVotes(accumulator, newVotes, Decision.PERMIT,
                    TEST_METADATA);

            assertThat((List<Value>) result.authorizationDecision().obligations()).containsExactly(obligation1,
                    obligation2);
        }
    }

    @Nested
    @DisplayName("SUSPEND support")
    class SuspendSupport {

        @Test
        @DisplayName("priority deny: single SUSPEND vote returns SUSPEND")
        void whenPriorityDenySingleSuspendThenReturnsSuspend() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineMultipleVotes(List.of(suspendVote("p1")), Decision.DENY,
                    TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(acc.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("priority suspend: SUSPEND vote wins as priority")
        void whenPrioritySuspendAndSuspendVoteThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.SUSPEND,
                    TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("priority suspend: SUSPEND vs DENY - SUSPEND wins as priority")
        void whenPrioritySuspendAndSuspendVsDenyThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.SUSPEND,
                    TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("priority deny: PERMIT vs SUSPEND non-priority disagreement -> SUSPEND wins (chain DENY > SUSPEND > PERMIT)")
        void whenPriorityDenyAndPermitVsSuspendThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.outcome()).isEqualTo(Outcome.SUSPEND);
            assertThat(result.contributingVotes()).hasSize(2);
        }

        @Test
        @DisplayName("priority deny: SUSPEND first then PERMIT -> SUSPEND wins (chain order-independent)")
        void whenPriorityDenyAndSuspendFirstThenPermitThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, permitVote("p2"), Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.outcome()).isEqualTo(Outcome.SUSPEND);
        }

        @Test
        @DisplayName("priority permit: DENY vs SUSPEND non-priority disagreement -> SUSPEND wins (chain PERMIT > SUSPEND > DENY)")
        void whenPriorityPermitAndDenyVsSuspendThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.outcome()).isEqualTo(Outcome.SUSPEND);
        }

        @Test
        @DisplayName("priority permit: SUSPEND first then DENY -> SUSPEND wins (chain order-independent)")
        void whenPriorityPermitAndSuspendFirstThenDenyThenSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, denyVote("p2"), Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat(result.outcome()).isEqualTo(Outcome.SUSPEND);
        }

        @Test
        @DisplayName("priority suspend: PERMIT vs DENY non-priority disagreement -> DENY wins (chain SUSPEND > DENY > PERMIT)")
        void whenPrioritySuspendAndPermitVsDenyThenDenyWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, denyVote("p2"), Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
            assertThat(result.outcome()).isEqualTo(Outcome.DENY);
        }

        @Test
        @DisplayName("priority suspend: DENY first then PERMIT -> DENY wins (chain order-independent)")
        void whenPrioritySuspendAndDenyFirstThenPermitThenDenyWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, permitVote("p2"), Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
            assertThat(result.outcome()).isEqualTo(Outcome.DENY);
        }

        @Test
        @DisplayName("priority deny: priority via accumulator beats SUSPEND non-priority - winner-only")
        void whenPriorityDenyArrivesViaAccVsSuspendThenAccDenyWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(denyVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("priority suspend: priority via accumulator beats DENY non-priority - winner-only")
        void whenPrioritySuspendArrivesViaAccVsDenyThenAccSuspendWins() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, denyVote("p2"), Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
        }

        @Test
        @DisplayName("priority suspend: SUSPEND agreement merges constraints from all SUSPEND votes")
        void whenPrioritySuspendAndAllSuspendThenMergesConstraints() {
            val obligation1 = Value.of("obligation-1");
            val obligation2 = Value.of("obligation-2");
            val votes       = List.of(suspendWithObligations("p1", obligation1),
                    suspendWithObligations("p2", obligation2));
            val result      = PriorityBasedVoteCombiner.combineMultipleVotes(votes, Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
            assertThat((List<Value>) result.authorizationDecision().obligations()).containsExactly(obligation1,
                    obligation2);
        }

        @Test
        @DisplayName("non-priority chain winner contributes both votes (loser still in trace)")
        void whenChainResolvesThenBothVotesContribute() {
            val acc    = PriorityBasedVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = PriorityBasedVoteCombiner.combineVotes(acc, suspendVote("p2"), Decision.DENY, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name()).containsExactly("p1",
                    "p2");
        }
    }

    @Nested
    @DisplayName("failed votes with SUSPEND-bearing outcomes")
    class FailedVotesWithSuspendOutcomes {

        @Test
        @DisplayName("INDETERMINATE(SUSPEND) blocks PERMIT under priority suspend")
        void whenIndetSuspendUnderPrioritySuspendThenBlocks() {
            val acc       = PriorityBasedVoteCombiner.accumulatorVoteFrom(indeterminateVote("err", Outcome.SUSPEND),
                    TEST_METADATA);
            val newPermit = permitVote("p2");
            val result    = PriorityBasedVoteCombiner.combineVotes(acc, newPermit, Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("INDETERMINATE(SUSPEND) does not block DENY under priority deny")
        void whenIndetSuspendUnderPriorityDenyThenDoesNotBlock() {
            val acc     = PriorityBasedVoteCombiner.accumulatorVoteFrom(indeterminateVote("err", Outcome.SUSPEND),
                    TEST_METADATA);
            val newDeny = denyVote("p2");
            val result  = PriorityBasedVoteCombiner.combineVotes(acc, newDeny, Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("INDETERMINATE(PERMIT_OR_SUSPEND) blocks DENY under priority permit")
        void whenIndetPermitOrSuspendUnderPriorityPermitThenBlocks() {
            val acc     = PriorityBasedVoteCombiner
                    .accumulatorVoteFrom(indeterminateVote("err", Outcome.PERMIT_OR_SUSPEND), TEST_METADATA);
            val newDeny = denyVote("p2");
            val result  = PriorityBasedVoteCombiner.combineVotes(acc, newDeny, Decision.PERMIT, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("INDETERMINATE(PERMIT_OR_SUSPEND) blocks DENY under priority suspend")
        void whenIndetPermitOrSuspendUnderPrioritySuspendThenBlocks() {
            val acc     = PriorityBasedVoteCombiner
                    .accumulatorVoteFrom(indeterminateVote("err", Outcome.PERMIT_OR_SUSPEND), TEST_METADATA);
            val newDeny = denyVote("p2");
            val result  = PriorityBasedVoteCombiner.combineVotes(acc, newDeny, Decision.SUSPEND, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("INDETERMINATE(PERMIT_OR_SUSPEND) does not block DENY under priority deny")
        void whenIndetPermitOrSuspendUnderPriorityDenyThenDoesNotBlock() {
            val acc     = PriorityBasedVoteCombiner
                    .accumulatorVoteFrom(indeterminateVote("err", Outcome.PERMIT_OR_SUSPEND), TEST_METADATA);
            val newDeny = denyVote("p2");
            val result  = PriorityBasedVoteCombiner.combineVotes(acc, newDeny, Decision.DENY, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }

        @Test
        @DisplayName("INDETERMINATE(PERMIT_OR_DENY_OR_SUSPEND) with constraints blocks under any priority")
        void whenIndetAllThreeWithConstraintsThenBlocksUnderAnyPriority() {
            val acc = PriorityBasedVoteCombiner.accumulatorVoteFrom(
                    indeterminateVoteWithConstraints("err", Outcome.PERMIT_OR_DENY_OR_SUSPEND), TEST_METADATA);

            for (val priority : List.of(Decision.PERMIT, Decision.DENY, Decision.SUSPEND)) {
                val result = PriorityBasedVoteCombiner.combineVotes(acc, denyVote("p2"), priority, TEST_METADATA);
                assertThat(result.authorizationDecision().decision()).as("priority %s", priority)
                        .isEqualTo(Decision.INDETERMINATE);
            }
        }
    }

    @Nested
    @DisplayName("order of the votes")
    class OrderOfTheVotesTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("the decision is the same in every order")
        void whenVotesArriveInAnyOrderThenDecisionIsTheSame(String description, List<Vote> votes, Decision priority,
                Decision expectedDecision) {
            assertThat(orders(votes)).isNotEmpty().allSatisfy(order -> {
                val result = PriorityBasedVoteCombiner.combineMultipleVotes(order, priority, TEST_METADATA);
                assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
            });
        }

        static Stream<Arguments> whenVotesArriveInAnyOrderThenDecisionIsTheSame() {
            return Stream.of(
                    arguments("a stronger concrete vote overrides a blocked result",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.SUSPEND), denyVote("c")),
                            Decision.DENY, Decision.DENY),
                    arguments("a failed vote without constraints changes nothing beside an abstention",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT), notApplicableVote("c")),
                            Decision.DENY, Decision.PERMIT),
                    arguments("a failed vote with constraints blocks beside an abstention",
                            List.of(permitVote("a"), indeterminateVoteWithConstraints("b", Outcome.PERMIT),
                                    notApplicableVote("c")),
                            Decision.DENY, Decision.INDETERMINATE),
                    arguments("a failed vote that could have won blocks two weaker votes",
                            List.of(denyVote("a"), indeterminateVote("b", Outcome.PERMIT), denyVote("c")),
                            Decision.PERMIT, Decision.INDETERMINATE),
                    arguments("the priority vote wins over a failed vote that could have been the same",
                            List.of(denyVote("a"), indeterminateVote("b", Outcome.PERMIT), permitVote("c"),
                                    notApplicableVote("d")),
                            Decision.PERMIT, Decision.PERMIT));
        }
    }
}
