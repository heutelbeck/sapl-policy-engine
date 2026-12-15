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
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.compiler.document.Vote;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static io.sapl.compiler.combining.VoteTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("UnanimousVoteCombiner")
class UnanimousVoteCombinerTests {

    static Vote permitVoteWithObligations(String name, Value... obligations) {
        val obligationsArray = ArrayValue.builder();
        for (val o : obligations) {
            obligationsArray.add(o);
        }
        return Vote.of(Decision.PERMIT, obligationsArray.build(), Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote permitVoteWithAdvice(String name, Value... advice) {
        val adviceArray = ArrayValue.builder();
        for (val a : advice) {
            adviceArray.add(a);
        }
        return Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, adviceArray.build(), Value.UNDEFINED,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote permitVoteWithResource(String name, Value resource) {
        return Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, resource,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote denyVoteWithObligations(String name, Value... obligations) {
        val obligationsArray = ArrayValue.builder();
        for (val o : obligations) {
            obligationsArray.add(o);
        }
        return Vote.of(Decision.DENY, obligationsArray.build(), Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.DENY));
    }

    static Vote suspendVoteWithObligations(String name, Value... obligations) {
        val obligationsArray = ArrayValue.builder();
        for (val o : obligations) {
            obligationsArray.add(o);
        }
        return Vote.of(Decision.SUSPEND, obligationsArray.build(), Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.SUSPEND));
    }

    @Nested
    @DisplayName("accumulatorVoteFrom")
    class AccumulatorVoteFromTests {

        @Test
        @DisplayName("preserves decision, outcome, and wraps as contributing vote")
        void preservesStateAndWrapsAsContributingVote() {
            val vote        = permitVote("policy-1");
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);
            assertThat(accumulator).satisfies(
                    a -> assertThat(a.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    a -> assertThat(a.outcome()).isEqualTo(Outcome.PERMIT),
                    a -> assertThat(a.contributingVotes()).hasSize(1).first().isSameAs(vote));
        }

        @Test
        @DisplayName("preserves errors from indeterminate vote")
        void preservesErrors() {
            val vote        = indeterminateVote("policy-1", Outcome.PERMIT);
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);
            assertThat(accumulator.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).isEqualTo("test error"));
        }
    }

    @Nested
    @DisplayName("combineVotes pairwise: normal mode")
    class CombineVotesPairwiseNormalModeTests {

        static Stream<Arguments> pairwiseCombinationDecisionTable() {
            return Stream.of(arguments(Decision.NOT_APPLICABLE, Decision.NOT_APPLICABLE, Decision.NOT_APPLICABLE),
                    arguments(Decision.NOT_APPLICABLE, Decision.PERMIT, Decision.PERMIT),
                    arguments(Decision.NOT_APPLICABLE, Decision.DENY, Decision.DENY),
                    arguments(Decision.NOT_APPLICABLE, Decision.SUSPEND, Decision.SUSPEND),
                    arguments(Decision.NOT_APPLICABLE, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.NOT_APPLICABLE, Decision.PERMIT),
                    arguments(Decision.PERMIT, Decision.PERMIT, Decision.PERMIT),
                    arguments(Decision.PERMIT, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.INDETERMINATE, Decision.PERMIT),
                    arguments(Decision.DENY, Decision.NOT_APPLICABLE, Decision.DENY),
                    arguments(Decision.DENY, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.DENY, Decision.DENY),
                    arguments(Decision.DENY, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.NOT_APPLICABLE, Decision.SUSPEND),
                    arguments(Decision.SUSPEND, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.SUSPEND, Decision.SUSPEND),
                    arguments(Decision.SUSPEND, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.NOT_APPLICABLE, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.PERMIT, Decision.PERMIT),
                    arguments(Decision.INDETERMINATE, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.INDETERMINATE, Decision.INDETERMINATE));
        }

        static Vote voteFor(Decision decision) {
            return switch (decision) {
            case PERMIT         -> permitVote("p");
            case DENY           -> denyVote("p");
            case SUSPEND        -> suspendVote("p");
            case NOT_APPLICABLE -> notApplicableVote("p");
            // A failed vote that could only have been a PERMIT without constraints.
            case INDETERMINATE -> indeterminateVote("p", Outcome.PERMIT);
            };
        }

        @DisplayName("pairwise combination")
        @ParameterizedTest(name = "{0} + {1} = {2}")
        @MethodSource("pairwiseCombinationDecisionTable")
        void pairwiseCombination(Decision accDecision, Decision newDecision, Decision expectedDecision) {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(voteFor(accDecision), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, voteFor(newDecision), TEST_METADATA, false);
            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }

        @Test
        @DisplayName("disagreement creates error with message")
        void disagreementCreatesErrorWithMessage() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, denyVote("p2"), TEST_METADATA, false);
            assertThat(result.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).isEqualTo(UnanimousVoteCombiner.ERROR_EFFECT_DISAGREEMENT));
        }

        @Test
        @DisplayName("disagreement has PERMIT_OR_DENY outcome")
        void disagreementHasPermitOrDenyOutcome() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, denyVote("p2"), TEST_METADATA, false);
            assertThat(result.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
        }

        @Test
        @DisplayName("appends to contributing votes")
        void appendsToContributingVotes() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, notApplicableVote("p2"), TEST_METADATA, false);
            assertThat(result.contributingVotes()).hasSize(2);
        }
    }

    @Nested
    @DisplayName("combineVotes: constraint merging (normal mode)")
    class CombineVotesConstraintMergingTests {

        @Test
        @DisplayName("merges obligations from both votes")
        void mergesObligations() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val ob2    = Value.of("{\"action\":\"notify\"}");
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithObligations("p1", ob1), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithObligations("p2", ob2), TEST_METADATA,
                    false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    r -> assertThat(r.authorizationDecision().obligations().size()).isEqualTo(2));
        }

        @Test
        @DisplayName("merges advice from both votes")
        void mergesAdvice() {
            val adv1   = Value.of("{\"info\":\"a\"}");
            val adv2   = Value.of("{\"info\":\"b\"}");
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithAdvice("p1", adv1), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithAdvice("p2", adv2), TEST_METADATA,
                    false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    r -> assertThat(r.authorizationDecision().advice().size()).isEqualTo(2));
        }

        @Test
        @DisplayName("takes resource from first vote when second is undefined")
        void takesResourceFromFirstWhenSecondUndefined() {
            val resource = Value.of("{\"transformed\":true}");
            val acc      = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithResource("p1", resource),
                    TEST_METADATA);
            val result   = UnanimousVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA, false);
            assertThat(result.authorizationDecision().resource()).isEqualTo(resource);
        }

        @Test
        @DisplayName("takes resource from second vote when first is undefined")
        void takesResourceFromSecondWhenFirstUndefined() {
            val resource = Value.of("{\"transformed\":true}");
            val acc      = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result   = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithResource("p2", resource),
                    TEST_METADATA, false);
            assertThat(result.authorizationDecision().resource()).isEqualTo(resource);
        }

        @Test
        @DisplayName("transformation uncertainty when both define different resources")
        void transformationUncertaintyWhenBothDefineDifferentResources() {
            val resource1 = Value.of("{\"version\":1}");
            val resource2 = Value.of("{\"version\":2}");
            val acc       = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithResource("p1", resource1),
                    TEST_METADATA);
            val result    = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithResource("p2", resource2),
                    TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.errors()).hasSize(1).first().satisfies(e -> assertThat(e.message())
                            .isEqualTo(UnanimousVoteCombiner.ERROR_TRANSFORMATION_UNCERTAINTY)));
        }

        @Test
        @DisplayName("transformation uncertainty preserves outcome based on agreed decision")
        void transformationUncertaintyPreservesOutcome() {
            val resource1 = Value.of("{\"version\":1}");
            val resource2 = Value.of("{\"version\":2}");
            val acc       = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithResource("p1", resource1),
                    TEST_METADATA);
            val result    = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithResource("p2", resource2),
                    TEST_METADATA, false);
            assertThat(result.outcome()).isEqualTo(Outcome.PERMIT);
        }

        @Test
        @DisplayName("identical resources are allowed")
        void identicalResourcesAllowed() {
            val resource = Value.of("{\"version\":1}");
            val acc      = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithResource("p1", resource),
                    TEST_METADATA);
            val result   = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithResource("p2", resource),
                    TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    r -> assertThat(r.authorizationDecision().resource()).isEqualTo(resource));
        }
    }

    @Nested
    @DisplayName("combineVotes: strict mode")
    class CombineVotesStrictModeTests {

        @Test
        @DisplayName("identical votes return that vote")
        void identicalVotesReturnThatVote() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA, true);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("different decisions return INDETERMINATE")
        void differentDecisionsReturnIndeterminate() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, denyVote("p2"), TEST_METADATA, true);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY));
        }

        @Test
        @DisplayName("different obligations return INDETERMINATE")
        void differentObligationsReturnIndeterminate() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val ob2    = Value.of("{\"action\":\"notify\"}");
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithObligations("p1", ob1), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithObligations("p2", ob2), TEST_METADATA,
                    true);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.outcome()).isEqualTo(Outcome.PERMIT));
        }

        @Test
        @DisplayName("different advice return INDETERMINATE")
        void differentAdviceReturnIndeterminate() {
            val adv1   = Value.of("{\"info\":\"a\"}");
            val adv2   = Value.of("{\"info\":\"b\"}");
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithAdvice("p1", adv1), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithAdvice("p2", adv2), TEST_METADATA, true);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("different resources return INDETERMINATE")
        void differentResourcesReturnIndeterminate() {
            val resource1 = Value.of("{\"version\":1}");
            val resource2 = Value.of("{\"version\":2}");
            val acc       = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithResource("p1", resource1),
                    TEST_METADATA);
            val result    = UnanimousVoteCombiner.combineVotes(acc, permitVoteWithResource("p2", resource2),
                    TEST_METADATA, true);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("strict mode error message indicates not identical")
        void strictModeErrorMessageIndicatesNotIdentical() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithObligations("p1", ob1), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA, true);
            assertThat(result.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).isEqualTo(UnanimousVoteCombiner.ERROR_NOT_IDENTICAL));
        }

        @Test
        @DisplayName("identical votes with same constraints return that vote")
        void identicalVotesWithSameConstraintsReturnThatVote() {
            val ob       = ArrayValue.builder().add(Value.of("{\"action\":\"log\"}")).build();
            val adv      = ArrayValue.builder().add(Value.of("{\"info\":\"a\"}")).build();
            val resource = Value.of("{\"data\":true}");
            val vote1    = Vote.of(Decision.PERMIT, ob, adv, resource, testMetadata("p1", Outcome.PERMIT));
            val vote2    = Vote.of(Decision.PERMIT, ob, adv, resource, testMetadata("p2", Outcome.PERMIT));
            val acc      = UnanimousVoteCombiner.accumulatorVoteFrom(vote1, TEST_METADATA);
            val result   = UnanimousVoteCombiner.combineVotes(acc, vote2, TEST_METADATA, true);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    r -> assertThat(r.authorizationDecision().obligations()).isEqualTo(ob));
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: basic scenarios")
    class CombineMultipleBasicTests {

        @Test
        @DisplayName("empty list returns NOT_APPLICABLE")
        void whenEmptyListThenReturnsNotApplicable() {
            val result = UnanimousVoteCombiner.combineMultipleVotes(List.of(), TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE),
                    r -> assertThat(r.contributingVotes()).isEmpty());
        }

        @Test
        @DisplayName("single vote returns that vote")
        void whenSingleVoteThenReturnsThatVote() {
            val result = UnanimousVoteCombiner.combineMultipleVotes(List.of(permitVote("p1")), TEST_METADATA, false);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("all NOT_APPLICABLE returns NOT_APPLICABLE")
        void whenAllNotApplicableThenReturnsNotApplicable() {
            val votes  = List.of(notApplicableVote("p1"), notApplicableVote("p2"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: agreement scenarios (normal mode)")
    class CombineMultipleAgreementTests {

        @Test
        @DisplayName("all PERMIT returns PERMIT with merged constraints")
        void whenAllPermitThenReturnsPermitWithMergedConstraints() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val ob2    = Value.of("{\"action\":\"notify\"}");
            val votes  = List.of(permitVoteWithObligations("p1", ob1), permitVoteWithObligations("p2", ob2));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    r -> assertThat(r.authorizationDecision().obligations().size()).isEqualTo(2));
        }

        @Test
        @DisplayName("all DENY returns DENY with merged constraints")
        void whenAllDenyThenReturnsDenyWithMergedConstraints() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val ob2    = Value.of("{\"action\":\"notify\"}");
            val votes  = List.of(denyVoteWithObligations("p1", ob1), denyVoteWithObligations("p2", ob2));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result).satisfies(r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.DENY),
                    r -> assertThat(r.authorizationDecision().obligations().size()).isEqualTo(2));
        }

        @Test
        @DisplayName("PERMIT among NOT_APPLICABLE returns PERMIT")
        void whenPermitAmongNotApplicableThenReturnsPermit() {
            val votes  = List.of(notApplicableVote("p1"), permitVote("p2"), notApplicableVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: disagreement scenarios")
    class CombineMultipleDisagreementTests {

        @Test
        @DisplayName("PERMIT and DENY returns INDETERMINATE")
        void whenPermitAndDenyThenReturnsIndeterminate() {
            val votes  = List.of(permitVote("p1"), denyVote("p2"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY));
        }

        @Test
        @DisplayName("disagreement among NOT_APPLICABLE returns INDETERMINATE")
        void whenDisagreementAmongNotApplicableThenReturnsIndeterminate() {
            val votes  = List.of(notApplicableVote("p1"), permitVote("p2"), denyVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("folds every vote after a disagreement in normal mode")
        void whenDisagreementThenEveryVoteIsFoldedInNormalMode() {
            val votes  = List.of(permitVote("p1"), denyVote("p2"), permitVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.contributingVotes()).hasSize(3));
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: strict mode")
    class CombineMultipleStrictModeTests {

        @Test
        @DisplayName("identical votes return that vote")
        void whenIdenticalVotesThenReturnsThatVote() {
            val votes  = List.of(permitVote("p1"), permitVote("p2"), permitVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, true);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("different constraints return INDETERMINATE")
        void whenDifferentConstraintsThenReturnsIndeterminate() {
            val ob1    = Value.of("{\"action\":\"log\"}");
            val ob2    = Value.of("{\"action\":\"notify\"}");
            val votes  = List.of(permitVoteWithObligations("p1", ob1), permitVoteWithObligations("p2", ob2));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, true);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("folds every vote after a difference in strict mode")
        void whenAnyDifferenceThenEveryVoteIsFoldedInStrictMode() {
            val ob     = Value.of("{\"action\":\"log\"}");
            val votes  = List.of(permitVote("p1"), permitVoteWithObligations("p2", ob), permitVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, true);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    r -> assertThat(r.contributingVotes()).hasSize(3));
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: INDETERMINATE handling")
    class CombineMultipleIndeterminateTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("a failed vote counts only if it could have changed the result")
        void whenVoteFailedThenItCountsOnlyIfItCouldHaveChangedTheResult(String description, List<Vote> votes,
                boolean strictMode, Decision expectedDecision, Outcome expectedOutcome) {
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, strictMode);
            assertThat(result).satisfies(
                    r -> assertThat(r.authorizationDecision().decision()).isEqualTo(expectedDecision),
                    r -> assertThat(r.outcome()).isEqualTo(expectedOutcome));
        }

        static Stream<Arguments> whenVoteFailedThenItCountsOnlyIfItCouldHaveChangedTheResult() {
            val obligation = Value.of("log");
            return Stream.of(
                    arguments("PERMIT, failed PERMIT without constraints changes nothing",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT)), false, Decision.PERMIT,
                            Outcome.PERMIT),
                    arguments("failed PERMIT without constraints, PERMIT changes nothing",
                            List.of(indeterminateVote("a", Outcome.PERMIT), permitVote("b")), false, Decision.PERMIT,
                            Outcome.PERMIT),
                    arguments("PERMIT, failed PERMIT with constraints: possible constraints block",
                            List.of(permitVote("a"), indeterminateVoteWithConstraints("b", Outcome.PERMIT)), false,
                            Decision.INDETERMINATE, Outcome.PERMIT),
                    arguments("PERMIT, failed DENY: the failed vote could have disagreed",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.DENY)), false,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),
                    arguments("PERMIT, failed PERMIT or DENY: the failed vote could have disagreed",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT_OR_DENY)), false,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),
                    arguments("failed PERMIT, NOT_APPLICABLE: the failed vote stands",
                            List.of(indeterminateVote("a", Outcome.PERMIT), notApplicableVote("b")), false,
                            Decision.INDETERMINATE, Outcome.PERMIT),
                    arguments("PERMIT, DENY, failed SUSPEND: the outcome names every possible effect",
                            List.of(permitVote("a"), denyVote("b"), indeterminateVote("c", Outcome.SUSPEND)), false,
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY_OR_SUSPEND),
                    arguments("strict: PERMIT, failed PERMIT without constraints changes nothing",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT)), true, Decision.PERMIT,
                            Outcome.PERMIT),
                    arguments("strict: PERMIT with obligation, failed PERMIT without constraints is not identical",
                            List.of(permitVoteWithObligations("a", obligation), indeterminateVote("b", Outcome.PERMIT)),
                            true, Decision.INDETERMINATE, Outcome.PERMIT));
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: contributing votes")
    class CombineMultipleContributingVotesTests {

        @Test
        @DisplayName("all input votes become contributing votes in order")
        void whenMultipleVotesThenAllBecomeContributingVotesInOrder() {
            val votes  = List.of(notApplicableVote("p1"), permitVote("p2"), notApplicableVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);
            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name()).containsExactly("p1",
                    "p2", "p3");
        }

        @Test
        @DisplayName("uses provided voter metadata")
        void whenProvidedMetadataThenUsesIt() {
            val metadata = testMetadata("combined-result", Outcome.PERMIT);
            val result   = UnanimousVoteCombiner.combineMultipleVotes(List.of(permitVote("p1")), metadata, false);
            assertThat(result.voter().name()).isEqualTo("combined-result");
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes with accumulator")
    class CombineMultipleVotesWithAccumulatorTests {

        @Test
        @DisplayName("empty list returns accumulator unchanged")
        void whenEmptyListThenReturnsAccumulatorUnchanged() {
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, List.of(), TEST_METADATA, false);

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
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(permitVote("p1"), permitVote("p2"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "p1", "p2");
        }

        @Test
        @DisplayName("accumulator itself is not added as contribution")
        void whenAccumulatorUsedThenNotAddedAsContribution() {
            val preExisting = permitVote("pre-existing");
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(permitVote("p1"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "p1");
        }

        @Test
        @DisplayName("agreement with accumulator decision continues")
        void whenNewVotesAgreeWithAccumulatorThenContinues() {
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(permitVote("p1"), permitVote("p2"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("disagreement with accumulator returns INDETERMINATE")
        void whenNewVotesDisagreeWithAccumulatorThenIndeterminate() {
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(denyVote("p1"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
            });
        }

        @Test
        @DisplayName("folds every vote after a disagreement")
        void whenDisagreementThenEveryVoteIsFolded() {
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(denyVote("p1"), permitVote("p2"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing", "p1", "p2");
            });
        }

        @Test
        @DisplayName("constraints from accumulator and new votes are merged")
        void whenBothHaveConstraintsThenMerged() {
            val ob1         = Value.of("{\"action\":\"log\"}");
            val ob2         = Value.of("{\"action\":\"notify\"}");
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithObligations("pre-existing", ob1),
                    TEST_METADATA);
            val newVotes    = List.of(permitVoteWithObligations("p1", ob2));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, false);

            assertThat(result.authorizationDecision().obligations().size()).isEqualTo(2);
        }

        @Test
        @DisplayName("strict mode works with accumulator")
        void whenStrictModeAndDifferentConstraintsThenIndeterminate() {
            val ob1         = Value.of("{\"action\":\"log\"}");
            val ob2         = Value.of("{\"action\":\"notify\"}");
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(permitVoteWithObligations("pre-existing", ob1),
                    TEST_METADATA);
            val newVotes    = List.of(permitVoteWithObligations("p1", ob2));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, true);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("failed vote with constraints in accumulator blocks in strict mode")
        void whenAccumulatorHoldsFailedVoteWithConstraintsInStrictModeThenBlocked() {
            val errorVote   = indeterminateVoteWithConstraints("pre-existing", Outcome.PERMIT);
            val accumulator = UnanimousVoteCombiner.accumulatorVoteFrom(errorVote, TEST_METADATA);
            val newVotes    = List.of(permitVote("p1"));

            val result = UnanimousVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA, true);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(2);
            });
        }
    }

    @Nested
    @DisplayName("SUSPEND support")
    class SuspendSupport {

        @Test
        @DisplayName("normal mode: three SUSPEND policies all agree -> SUSPEND with merged constraints")
        void whenAllAgreeOnSuspendThenReturnsSuspendMerged() {
            val ob1   = Value.of("{\"action\":\"log-1\"}");
            val ob2   = Value.of("{\"action\":\"log-2\"}");
            val ob3   = Value.of("{\"action\":\"log-3\"}");
            val votes = List.of(suspendVoteWithObligations("p1", ob1), suspendVoteWithObligations("p2", ob2),
                    suspendVoteWithObligations("p3", ob3));

            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);

            assertThat(result).satisfies(
                    actual -> assertThat(actual.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND),
                    actual -> assertThat(actual.outcome()).isEqualTo(Outcome.SUSPEND),
                    actual -> assertThat(actual.authorizationDecision().obligations().size()).isEqualTo(3));
        }

        @Test
        @DisplayName("normal mode: SUSPEND vs PERMIT -> INDETERMINATE with PERMIT_OR_SUSPEND outcome")
        void whenSuspendDisagreesWithPermitNormalModeThenOutcomeIsPermitOrSuspend() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("normal mode: SUSPEND vs DENY -> INDETERMINATE with DENY_OR_SUSPEND outcome")
        void whenSuspendDisagreesWithDenyNormalModeThenOutcomeIsDenyOrSuspend() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, denyVote("p2"), TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.DENY_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("strict mode: identical SUSPEND policies -> SUSPEND with merged constraints")
        void whenIdenticalSuspendStrictModeThenReturnsSuspend() {
            val ob1   = Value.of("{\"action\":\"log\"}");
            val acc   = UnanimousVoteCombiner.accumulatorVoteFrom(suspendVoteWithObligations("p1", ob1), TEST_METADATA);
            val other = suspendVoteWithObligations("p2", ob1);

            val result = UnanimousVoteCombiner.combineVotes(acc, other, TEST_METADATA, true);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.SUSPEND);
                assertThat(r.outcome()).isEqualTo(Outcome.SUSPEND);
            });
        }

        @Test
        @DisplayName("strict mode: SUSPEND with different obligations -> INDETERMINATE with SUSPEND outcome")
        void whenSuspendDifferentObligationsStrictModeThenIndeterminateWithSuspendOutcome() {
            val ob1 = Value.of("{\"action\":\"log-A\"}");
            val ob2 = Value.of("{\"action\":\"log-B\"}");
            val acc = UnanimousVoteCombiner.accumulatorVoteFrom(suspendVoteWithObligations("p1", ob1), TEST_METADATA);

            val result = UnanimousVoteCombiner.combineVotes(acc, suspendVoteWithObligations("p2", ob2), TEST_METADATA,
                    true);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.SUSPEND);
            });
        }

        @Test
        @DisplayName("strict mode: SUSPEND vs PERMIT -> INDETERMINATE with PERMIT_OR_SUSPEND outcome")
        void whenSuspendVsPermitStrictModeThenOutcomeIsPermitOrSuspend() {
            val acc    = UnanimousVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UnanimousVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA, true);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("indeterminateIsFinal: INDETERMINATE(SUSPEND) is not final")
        void whenIndeterminateSuspendThenNotFinal() {
            val vote = indeterminateVote("p", Outcome.SUSPEND);
            assertThat(UnanimousVoteCombiner.indeterminateIsFinal(vote)).isFalse();
        }

        @Test
        @DisplayName("indeterminateIsFinal: INDETERMINATE(PERMIT_OR_SUSPEND) is final")
        void whenIndeterminatePermitOrSuspendThenFinal() {
            val vote = indeterminateVote("p", Outcome.PERMIT_OR_SUSPEND);
            assertThat(UnanimousVoteCombiner.indeterminateIsFinal(vote)).isTrue();
        }

        @Test
        @DisplayName("indeterminateIsFinal: INDETERMINATE(DENY_OR_SUSPEND) is final")
        void whenIndeterminateDenyOrSuspendThenFinal() {
            val vote = indeterminateVote("p", Outcome.DENY_OR_SUSPEND);
            assertThat(UnanimousVoteCombiner.indeterminateIsFinal(vote)).isTrue();
        }

        @Test
        @DisplayName("indeterminateIsFinal: INDETERMINATE(PERMIT_OR_DENY_OR_SUSPEND) is final")
        void whenIndeterminateAllThreeThenFinal() {
            val vote = indeterminateVote("p", Outcome.PERMIT_OR_DENY_OR_SUSPEND);
            assertThat(UnanimousVoteCombiner.indeterminateIsFinal(vote)).isTrue();
        }

        @Test
        @DisplayName("indeterminateIsFinal: INDETERMINATE(SUSPEND) of a voter with constraints is final")
        void whenIndeterminateSuspendOfVoterWithConstraintsThenFinal() {
            val vote = indeterminateVoteWithConstraints("p", Outcome.SUSPEND);
            assertThat(UnanimousVoteCombiner.indeterminateIsFinal(vote)).isTrue();
        }

        @Test
        @DisplayName("PERMIT, SUSPEND, PERMIT -> INDETERMINATE(PERMIT_OR_SUSPEND), every vote folded")
        void whenPermitSuspendPermitThenIndeterminateAndEveryVoteIsFolded() {
            val votes  = List.of(permitVote("p1"), suspendVote("p2"), permitVote("p3"));
            val result = UnanimousVoteCombiner.combineMultipleVotes(votes, TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }
    }

    @Nested
    @DisplayName("NOT_APPLICABLE does not inflate the INDETERMINATE outcome")
    class NotApplicableDoesNotInflateOutcome {

        @Test
        @DisplayName("NOT_APPLICABLE accumulator with INDETERMINATE vote keeps only the error's outcome")
        void whenNotApplicableAccumulatorThenOutcomeIsErrorOnly() {
            val notApplicable = Vote.abstain(testMetadata("seed", Outcome.PERMIT_OR_DENY));
            val indeterminate = indeterminateVote("erroring", Outcome.PERMIT);

            val result = UnanimousVoteCombiner.combineVotes(notApplicable, indeterminate, TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT);
            });
        }

        @Test
        @DisplayName("INDETERMINATE accumulator with NOT_APPLICABLE vote keeps only the error's outcome")
        void whenNotApplicableNewVoteThenOutcomeIsErrorOnly() {
            val indeterminate = indeterminateVote("erroring", Outcome.PERMIT);
            val notApplicable = Vote.abstain(testMetadata("seed", Outcome.PERMIT_OR_DENY));

            val result = UnanimousVoteCombiner.combineVotes(indeterminate, notApplicable, TEST_METADATA, false);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT);
            });
        }
    }

    @Nested
    @DisplayName("order of the votes")
    class OrderOfTheVotesTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("the decision is the same in every order")
        void whenVotesArriveInAnyOrderThenDecisionIsTheSame(String description, List<Vote> votes, boolean strictMode,
                Decision expectedDecision) {
            assertThat(orders(votes)).isNotEmpty().allSatisfy(order -> {
                val result = UnanimousVoteCombiner.combineMultipleVotes(order, TEST_METADATA, strictMode);
                assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
            });
        }

        static Stream<Arguments> whenVotesArriveInAnyOrderThenDecisionIsTheSame() {
            val first  = Value.of("first");
            val second = Value.of("second");
            return Stream.of(
                    arguments("a failed vote without constraints changes nothing beside an abstention",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT), notApplicableVote("c")),
                            false, Decision.PERMIT),
                    arguments("a failed vote with constraints blocks beside an abstention",
                            List.of(permitVote("a"), indeterminateVoteWithConstraints("b", Outcome.PERMIT),
                                    notApplicableVote("c")),
                            false, Decision.INDETERMINATE),
                    arguments("a failed vote that could have disagreed blocks two agreeing votes",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.DENY), permitVote("c")), false,
                            Decision.INDETERMINATE),
                    arguments("a disagreement stands beside a failed vote",
                            List.of(permitVote("a"), denyVote("b"), indeterminateVote("c", Outcome.PERMIT)), false,
                            Decision.INDETERMINATE),
                    arguments("strict: obligations in another order are identical",
                            List.of(permitVoteWithObligations("a", first, second),
                                    permitVoteWithObligations("b", second, first)),
                            true, Decision.PERMIT),
                    arguments("strict: a failed vote without constraints changes nothing between identical votes",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.PERMIT), permitVote("c")), true,
                            Decision.PERMIT),
                    arguments("strict: a failed vote without constraints is not identical to a vote with obligation",
                            List.of(permitVoteWithObligations("a", first), indeterminateVote("b", Outcome.PERMIT),
                                    notApplicableVote("c")),
                            true, Decision.INDETERMINATE));
        }

    }

}
