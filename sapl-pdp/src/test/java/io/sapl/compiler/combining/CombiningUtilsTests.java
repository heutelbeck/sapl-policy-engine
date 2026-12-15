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

import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static io.sapl.compiler.combining.VoteTestSupport.TEST_METADATA;
import static io.sapl.compiler.combining.VoteTestSupport.denyVote;
import static io.sapl.compiler.combining.VoteTestSupport.indeterminateVote;
import static io.sapl.compiler.combining.VoteTestSupport.permitVote;
import static io.sapl.compiler.combining.VoteTestSupport.testMetadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("CombiningUtils")
class CombiningUtilsTests {

    @Nested
    @DisplayName("decisionToOutcome")
    class DecisionToOutcome {

        @MethodSource("concreteDecisionCases")
        @ParameterizedTest(name = "Decision.{0} -> Outcome.{1}")
        @DisplayName("when concrete decision then maps to corresponding outcome")
        void whenConcreteDecisionThenMapsToCorrespondingOutcome(Decision decision, Outcome expected) {
            assertThat(CombiningUtils.decisionToOutcome(decision)).isEqualTo(expected);
        }

        static Stream<Arguments> concreteDecisionCases() {
            return Stream.of(arguments(Decision.PERMIT, Outcome.PERMIT), arguments(Decision.DENY, Outcome.DENY),
                    arguments(Decision.SUSPEND, Outcome.SUSPEND));
        }

        @MethodSource("nonConcreteDecisionCases")
        @ParameterizedTest(name = "Decision.{0} throws")
        @DisplayName("when non concrete decision then throws illegal argument exception")
        void whenNonConcreteDecisionThenThrowsIllegalArgumentException(Decision decision) {
            assertThatThrownBy(() -> CombiningUtils.decisionToOutcome(decision))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(CombiningUtils.ERROR_NON_CONCRETE_DECISION.formatted(decision));
        }

        static Stream<Arguments> nonConcreteDecisionCases() {
            return Stream.of(arguments(Decision.INDETERMINATE), arguments(Decision.NOT_APPLICABLE));
        }
    }

    @Nested
    @DisplayName("combineOutcomes")
    class CombineOutcomes {

        @Test
        @DisplayName("null left returns right")
        void whenLeftIsNullThenReturnsRight() {
            assertThat(CombiningUtils.combineOutcomes(null, Outcome.PERMIT)).isEqualTo(Outcome.PERMIT);
        }

        @Test
        @DisplayName("null right returns left")
        void whenRightIsNullThenReturnsLeft() {
            assertThat(CombiningUtils.combineOutcomes(Outcome.DENY, null)).isEqualTo(Outcome.DENY);
        }

        @Test
        @DisplayName("both null returns null")
        void whenBothNullThenReturnsNull() {
            assertThat(CombiningUtils.combineOutcomes(null, null)).isNull();
        }

        @MethodSource("unionCases")
        @DisplayName("when both non null then returns union")
        @ParameterizedTest(name = "combineOutcomes({0}, {1}) = {2}")
        void whenBothNonNullThenReturnsUnion(Outcome a, Outcome b, Outcome expected) {
            assertThat(CombiningUtils.combineOutcomes(a, b)).isEqualTo(expected);
        }

        static Stream<Arguments> unionCases() {
            return Stream.of(arguments(Outcome.PERMIT, Outcome.PERMIT, Outcome.PERMIT),
                    arguments(Outcome.PERMIT, Outcome.DENY, Outcome.PERMIT_OR_DENY),
                    arguments(Outcome.PERMIT, Outcome.SUSPEND, Outcome.PERMIT_OR_SUSPEND),
                    arguments(Outcome.DENY, Outcome.SUSPEND, Outcome.DENY_OR_SUSPEND),
                    arguments(Outcome.PERMIT_OR_DENY, Outcome.SUSPEND, Outcome.PERMIT_OR_DENY_OR_SUSPEND));
        }
    }

    @Nested
    @DisplayName("accumulatorVoteFrom")
    class AccumulatorVoteFrom {

        @Test
        @DisplayName("the vote is the only contributing vote and keeps its decision and its outcome")
        void whenVoteBecomesAccumulatorThenItIsTheOnlyContributingVoteAndKeepsDecisionAndOutcome() {
            val vote     = permitVote("policy-1");
            val metadata = testMetadata("accumulator", Outcome.DENY);

            val accumulator = CombiningUtils.accumulatorVoteFrom(vote, metadata);

            assertThat(accumulator).satisfies(a -> {
                assertThat(a.authorizationDecision()).isEqualTo(vote.authorizationDecision());
                assertThat(a.outcome()).isEqualTo(Outcome.PERMIT);
                assertThat(a.contributingVotes()).containsExactly(vote);
                assertThat(a.voter()).isSameAs(metadata);
            });
        }

        @Test
        @DisplayName("a failed vote keeps its errors and the effect it could have had")
        void whenFailedVoteBecomesAccumulatorThenItKeepsErrorsAndOutcome() {
            val vote = indeterminateVote("policy-1", Outcome.DENY);

            val accumulator = CombiningUtils.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(accumulator).satisfies(a -> {
                assertThat(a.errors()).isNotEmpty().isEqualTo(vote.errors());
                assertThat(a.outcome()).isEqualTo(Outcome.DENY);
            });
        }
    }

    @Nested
    @DisplayName("votes of an accumulator")
    class VotesOfAnAccumulator {

        @Test
        @DisplayName("an accumulator without contributing votes is itself the single folded vote")
        void whenAccumulatorHasNoContributingVotesThenItIsTheFoldedVote() {
            val vote = permitVote("policy-1");

            assertThat(CombiningUtils.foldedVotes(vote)).containsExactly(vote);
        }

        @Test
        @DisplayName("an accumulator with contributing votes gives them as the folded votes")
        void whenAccumulatorHasContributingVotesThenTheyAreTheFoldedVotes() {
            val vote        = permitVote("policy-1");
            val accumulator = CombiningUtils.accumulatorVoteFrom(vote, TEST_METADATA);

            assertThat(CombiningUtils.foldedVotes(accumulator)).containsExactly(vote);
        }

        @Test
        @DisplayName("all votes of an accumulator without contributing votes are the accumulator and the new vote")
        void whenAccumulatorHasNoContributingVotesThenAllVotesAreAccumulatorAndNewVote() {
            val accumulator = permitVote("policy-1");
            val newVote     = denyVote("policy-2");

            assertThat(CombiningUtils.allVotes(accumulator, newVote, List.of(newVote))).containsExactly(accumulator,
                    newVote);
        }

        @Test
        @DisplayName("all votes of an accumulator with contributing votes are these and the new vote")
        void whenAccumulatorHasContributingVotesThenAllVotesAreTheseAndNewVote() {
            val vote              = permitVote("policy-1");
            val newVote           = denyVote("policy-2");
            val accumulator       = CombiningUtils.accumulatorVoteFrom(vote, TEST_METADATA);
            val contributingVotes = List.of(vote, newVote);

            assertThat(CombiningUtils.allVotes(accumulator, newVote, contributingVotes)).isSameAs(contributingVotes);
        }
    }

}
