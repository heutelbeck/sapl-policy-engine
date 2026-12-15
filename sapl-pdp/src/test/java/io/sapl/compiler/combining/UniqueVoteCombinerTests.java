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

@DisplayName("UniqueVoteCombiner")
class UniqueVoteCombinerTests {

    static Vote voteFor(Decision decision) {
        return switch (decision) {
        case PERMIT         -> Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata("p", Outcome.PERMIT));
        case DENY           -> Vote.of(Decision.DENY, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata("p", Outcome.DENY));
        case SUSPEND        -> Vote.of(Decision.SUSPEND, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata("p", Outcome.SUSPEND));
        case NOT_APPLICABLE -> Vote.abstain(testMetadata("p", Outcome.PERMIT));
        case INDETERMINATE  -> Vote.error(Value.error("test error"), testMetadata("p", Outcome.PERMIT));
        };
    }

    @Nested
    @DisplayName("accumulatorVoteFrom")
    class AccumulatorVoteFromTests {

        @Test
        @DisplayName("preserves decision, outcome, and wraps as contributing vote")
        void preservesStateAndWrapsAsContributingVote() {
            val vote        = permitVote("policy-1");
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);
            assertThat(accumulator).satisfies(
                    a -> assertThat(a.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    a -> assertThat(a.outcome()).isEqualTo(Outcome.PERMIT),
                    a -> assertThat(a.contributingVotes()).hasSize(1).first().isSameAs(vote));
        }

        @Test
        @DisplayName("preserves errors from indeterminate vote")
        void preservesErrors() {
            val vote        = indeterminateVote("policy-1", Outcome.PERMIT);
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(vote, TEST_METADATA);
            assertThat(accumulator.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).isEqualTo("test error"));
        }

        @Test
        @DisplayName("uses provided metadata")
        void usesProvidedMetadata() {
            val vote        = permitVote("policy-1");
            val metadata    = testMetadata("accumulator", Outcome.DENY);
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(vote, metadata);
            assertThat(accumulator.voter().name()).isEqualTo("accumulator");
        }
    }

    @Nested
    @DisplayName("combineVotes pairwise")
    class CombineVotesPairwiseTests {

        static Stream<Arguments> pairwiseCombinationDecisionTable() {
            return Stream.of(arguments(Decision.NOT_APPLICABLE, Decision.NOT_APPLICABLE, Decision.NOT_APPLICABLE),
                    arguments(Decision.NOT_APPLICABLE, Decision.PERMIT, Decision.PERMIT),
                    arguments(Decision.NOT_APPLICABLE, Decision.DENY, Decision.DENY),
                    arguments(Decision.NOT_APPLICABLE, Decision.SUSPEND, Decision.SUSPEND),
                    arguments(Decision.NOT_APPLICABLE, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.NOT_APPLICABLE, Decision.PERMIT),
                    arguments(Decision.PERMIT, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.PERMIT, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.NOT_APPLICABLE, Decision.DENY),
                    arguments(Decision.DENY, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.DENY, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.NOT_APPLICABLE, Decision.SUSPEND),
                    arguments(Decision.SUSPEND, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.SUSPEND, Decision.INDETERMINATE, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.NOT_APPLICABLE, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.PERMIT, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.DENY, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.SUSPEND, Decision.INDETERMINATE),
                    arguments(Decision.INDETERMINATE, Decision.INDETERMINATE, Decision.INDETERMINATE));
        }

        @DisplayName("pairwise combination")
        @ParameterizedTest(name = "{0} + {1} = {2}")
        @MethodSource("pairwiseCombinationDecisionTable")
        void pairwiseCombination(Decision accDecision, Decision newDecision, Decision expectedDecision) {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(voteFor(accDecision), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, voteFor(newDecision), TEST_METADATA);
            assertThat(result.authorizationDecision().decision()).isEqualTo(expectedDecision);
        }

        @Test
        @DisplayName("collision creates error with message")
        void collisionCreatesErrorWithMessage() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA);
            assertThat(result.errors()).hasSize(1).first()
                    .satisfies(e -> assertThat(e.message()).isEqualTo(UniqueVoteCombiner.ERROR_MULTIPLE_APPLICABLE));
        }

        @Test
        @DisplayName("INDETERMINATE preserves outcome and errors from source")
        void indeterminatePreservesOutcomeAndErrors() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(indeterminateVote("p1", Outcome.PERMIT), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA);
            assertThat(result).satisfies(
                    actual -> assertThat(actual.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE),
                    actual -> assertThat(actual.outcome()).isEqualTo(Outcome.PERMIT),
                    actual -> assertThat(actual.errors()).hasSize(1).first()
                            .satisfies(e -> assertThat(e.message()).isEqualTo("test error")));
        }

        @Test
        @DisplayName("new INDETERMINATE adds its outcome to the decision of the applicable vote")
        void newIndeterminateAddsItsOutcomeToTheApplicableVote() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, indeterminateVote("p2", Outcome.DENY), TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
            });
        }

        @Test
        @DisplayName("appends to contributing votes")
        void appendsToContributingVotes() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, notApplicableVote("p2"), TEST_METADATA);
            assertThat(result.contributingVotes()).hasSize(2);
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: zero applicable")
    class CombineMultipleZeroApplicableTests {

        @Test
        @DisplayName("empty list returns NOT_APPLICABLE with no contributing votes")
        void whenEmptyListThenReturnsNotApplicableWithNoContributingVotes() {
            val result = UniqueVoteCombiner.combineMultipleVotes(List.of(), TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
                assertThat(r.contributingVotes()).isEmpty();
            });
        }

        @Test
        @DisplayName("all NOT_APPLICABLE returns NOT_APPLICABLE and records contributing votes")
        void whenAllNotApplicableThenReturnsNotApplicableAndRecordsContributingVotes() {
            val votes  = List.of(notApplicableVote("policy-1"), notApplicableVote("policy-2"),
                    notApplicableVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.NOT_APPLICABLE);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: one applicable")
    class CombineMultipleOneApplicableTests {

        static Stream<Arguments> singleApplicableVotes() {
            return Stream.of(arguments(Decision.PERMIT, Outcome.PERMIT), arguments(Decision.DENY, Outcome.DENY),
                    arguments(Decision.SUSPEND, Outcome.SUSPEND));
        }

        @MethodSource("singleApplicableVotes")
        @DisplayName("single applicable vote")
        @ParameterizedTest(name = "single {0} returns {0}")
        void whenSingleApplicableThenReturnsItsDecisionAndOutcome(Decision decision, Outcome expectedOutcome) {
            val votes  = List.of(voteFor(decision));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(decision);
                assertThat(r.outcome()).isEqualTo(expectedOutcome);
            });
        }

        @Test
        @DisplayName("single PERMIT among NOT_APPLICABLE returns PERMIT with all contributing votes")
        void whenSinglePermitAmongNotApplicableThenReturnsPermitWithAllContributingVotes() {
            val votes  = List.of(notApplicableVote("policy-1"), permitVote("policy-2"), notApplicableVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(
                    actual -> assertThat(actual.authorizationDecision().decision()).isEqualTo(Decision.PERMIT),
                    actual -> assertThat(actual.outcome()).isEqualTo(Outcome.PERMIT),
                    actual -> assertThat(actual.contributingVotes()).hasSize(3));
        }

        @Test
        @DisplayName("single DENY among NOT_APPLICABLE returns DENY")
        void whenSingleDenyAmongNotApplicableThenReturnsDeny() {
            val votes  = List.of(notApplicableVote("policy-1"), notApplicableVote("policy-2"), denyVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.DENY);
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: multiple applicable (collision)")
    class CombineMultipleCollisionTests {

        static Stream<Arguments> collisionScenarios() {
            return Stream.of(arguments("two PERMIT", List.of(voteFor(Decision.PERMIT), voteFor(Decision.PERMIT))),
                    arguments("two DENY", List.of(voteFor(Decision.DENY), voteFor(Decision.DENY))),
                    arguments("two SUSPEND", List.of(voteFor(Decision.SUSPEND), voteFor(Decision.SUSPEND))),
                    arguments("PERMIT and DENY", List.of(voteFor(Decision.PERMIT), voteFor(Decision.DENY))),
                    arguments("PERMIT and SUSPEND", List.of(voteFor(Decision.PERMIT), voteFor(Decision.SUSPEND))),
                    arguments("DENY and SUSPEND", List.of(voteFor(Decision.DENY), voteFor(Decision.SUSPEND))));
        }

        @MethodSource("collisionScenarios")
        @ParameterizedTest(name = "{0} returns INDETERMINATE")
        @DisplayName("multiple applicable returns INDETERMINATE")
        void whenMultipleApplicableThenReturnsIndeterminate(String scenario, List<Vote> votes) {
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("multiple applicable among NOT_APPLICABLE returns INDETERMINATE")
        void whenMultipleApplicableAmongNotApplicableThenReturnsIndeterminate() {
            val votes  = List.of(notApplicableVote("policy-1"), permitVote("policy-2"), notApplicableVote("policy-3"),
                    denyVote("policy-4"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
        }

        @Test
        @DisplayName("two PERMITs has PERMIT outcome and collision error")
        void whenTwoPermitsThenHasPermitOutcomeAndCollisionError() {
            val votes  = List.of(permitVote("policy-1"), permitVote("policy-2"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT);
                assertThat(r.errors()).hasSize(1).first().satisfies(
                        e -> assertThat(e.message()).isEqualTo(UniqueVoteCombiner.ERROR_MULTIPLE_APPLICABLE));
            });
        }

        @Test
        @DisplayName("PERMIT and DENY has PERMIT_OR_DENY outcome")
        void whenPermitAndDenyThenHasPermitOrDenyOutcome() {
            val votes  = List.of(permitVote("policy-1"), denyVote("policy-2"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: INDETERMINATE handling")
    class CombineMultipleIndeterminateTests {

        @Test
        @DisplayName("single INDETERMINATE returns INDETERMINATE preserving errors")
        void whenSingleIndeterminateThenReturnsIndeterminatePreservingErrors() {
            val votes  = List.of(indeterminateVote("policy-1", Outcome.PERMIT));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.errors()).hasSize(1).first()
                        .satisfies(e -> assertThat(e.message()).isEqualTo("test error"));
            });
        }

        @Test
        @DisplayName("single INDETERMINATE among NOT_APPLICABLE returns INDETERMINATE preserving outcome")
        void whenSingleIndeterminateAmongNotApplicableThenReturnsIndeterminatePreservingOutcome() {
            val votes  = List.of(notApplicableVote("policy-1"), indeterminateVote("policy-2", Outcome.DENY),
                    notApplicableVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.DENY);
            });
        }

        @Test
        @DisplayName("INDETERMINATE followed by PERMIT stays INDETERMINATE")
        void whenIndeterminateThenPermitThenStaysIndeterminate() {
            val votes  = List.of(indeterminateVote("policy-1", Outcome.PERMIT), permitVote("policy-2"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT);
            });
        }

        @Test
        @DisplayName("PERMIT followed by INDETERMINATE is INDETERMINATE with both effects")
        void whenPermitThenIndeterminateThenIndeterminateWithBothEffects() {
            val votes  = List.of(permitVote("policy-1"), indeterminateVote("policy-2", Outcome.DENY));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
            });
        }

        @Test
        @DisplayName("two INDETERMINATE votes give INDETERMINATE with the effects of both")
        void whenTwoIndeterminateThenIndeterminateWithTheEffectsOfBoth() {
            val votes  = List.of(indeterminateVote("policy-1", Outcome.PERMIT),
                    indeterminateVote("policy-2", Outcome.DENY));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY);
            });
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes: contributing votes")
    class CombineMultipleContributingVotesTests {

        @Test
        @DisplayName("all input votes become contributing votes in order")
        void whenMultipleVotesThenAllBecomeContributingVotesInOrder() {
            val votes  = List.of(notApplicableVote("policy-1"), permitVote("policy-2"), notApplicableVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                    .containsExactly("policy-1", "policy-2", "policy-3");
        }

        @Test
        @DisplayName("uses provided voter metadata")
        void whenProvidedMetadataThenUsesIt() {
            val metadata = testMetadata("combined-result", Outcome.PERMIT);
            val votes    = List.of(permitVote("policy-1"));
            val result   = UniqueVoteCombiner.combineMultipleVotes(votes, metadata);
            assertThat(result.voter().name()).isEqualTo("combined-result");
        }
    }

    @Nested
    @DisplayName("combineMultipleVotes with accumulator")
    class CombineMultipleVotesWithAccumulatorTests {

        @Test
        @DisplayName("empty list returns accumulator unchanged")
        void whenEmptyListThenReturnsAccumulatorUnchanged() {
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, List.of(), TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(1).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing");
            });
        }

        @Test
        @DisplayName("accumulator contributing votes are preserved")
        void whenAccumulatorHasContributingVotesThenPreserved() {
            val preExisting = notApplicableVote("pre-existing");
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(notApplicableVote("policy-1"), permitVote("policy-2"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "policy-1", "policy-2");
        }

        @Test
        @DisplayName("accumulator itself is not added as contribution")
        void whenAccumulatorUsedThenNotAddedAsContribution() {
            val preExisting = notApplicableVote("pre-existing");
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(preExisting, TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result.contributingVotes()).hasSize(2).extracting(v -> v.voter().name())
                    .containsExactly("pre-existing", "policy-1");
        }

        @Test
        @DisplayName("single applicable in new votes with NOT_APPLICABLE accumulator returns that decision")
        void whenAccumulatorNotApplicableAndSingleApplicableThenReturnsThatDecision() {
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(notApplicableVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
        }

        @Test
        @DisplayName("collision with accumulator returns INDETERMINATE")
        void whenNewVoteCollidesWithAccumulatorThenIndeterminate() {
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.errors()).hasSize(1).first().satisfies(
                        e -> assertThat(e.message()).isEqualTo(UniqueVoteCombiner.ERROR_MULTIPLE_APPLICABLE));
            });
        }

        @Test
        @DisplayName("folds every vote after an INDETERMINATE in accumulator")
        void whenAccumulatorIndeterminateThenEveryVoteIsFolded() {
            val errorVote   = indeterminateVote("pre-existing", Outcome.PERMIT);
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(errorVote, TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"), permitVote("policy-2"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(3).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing", "policy-1", "policy-2");
            });
        }

        @Test
        @DisplayName("folds every vote after a collision in new votes")
        void whenCollisionInNewVotesThenEveryVoteIsFolded() {
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(notApplicableVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(permitVote("policy-1"), permitVote("policy-2"), denyVote("policy-3"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.contributingVotes()).hasSize(4).extracting(v -> v.voter().name())
                        .containsExactly("pre-existing", "policy-1", "policy-2", "policy-3");
            });
        }

        @Test
        @DisplayName("NOT_APPLICABLE votes in new list do not cause collision")
        void whenOnlyNotApplicableInNewVotesThenNoCollision() {
            val accumulator = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("pre-existing"), TEST_METADATA);
            val newVotes    = List.of(notApplicableVote("policy-1"), notApplicableVote("policy-2"));

            val result = UniqueVoteCombiner.combineMultipleVotes(accumulator, newVotes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(r.contributingVotes()).hasSize(3);
            });
        }
    }

    @Nested
    @DisplayName("SUSPEND collision outcomes")
    class SuspendCollisionOutcomes {

        @Test
        @DisplayName("two SUSPEND collide with SUSPEND outcome (idempotent combine)")
        void whenTwoSuspendThenOutcomeIsSuspend() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, suspendVote("p2"), TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.SUSPEND);
            });
        }

        @Test
        @DisplayName("SUSPEND and PERMIT collide with PERMIT_OR_SUSPEND outcome")
        void whenSuspendAndPermitThenOutcomeIsPermitOrSuspend() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, permitVote("p2"), TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("SUSPEND and DENY collide with DENY_OR_SUSPEND outcome")
        void whenSuspendAndDenyThenOutcomeIsDenyOrSuspend() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(suspendVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, denyVote("p2"), TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.DENY_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("PERMIT then SUSPEND collide with PERMIT_OR_SUSPEND outcome (order-independent)")
        void whenPermitThenSuspendThenOutcomeIsPermitOrSuspend() {
            val acc    = UniqueVoteCombiner.accumulatorVoteFrom(permitVote("p1"), TEST_METADATA);
            val result = UniqueVoteCombiner.combineVotes(acc, suspendVote("p2"), TEST_METADATA);

            assertThat(result.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
        }

        @Test
        @DisplayName("PERMIT + DENY + SUSPEND gives INDETERMINATE with all three effects")
        void whenPermitAndDenyAndSuspendThenIndeterminateWithAllThreeEffects() {
            val votes  = List.of(permitVote("policy-1"), denyVote("policy-2"), suspendVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("SUSPEND + PERMIT + DENY gives INDETERMINATE with all three effects")
        void whenSuspendAndPermitAndDenyThenIndeterminateWithAllThreeEffects() {
            val votes  = List.of(suspendVote("policy-1"), permitVote("policy-2"), denyVote("policy-3"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_DENY_OR_SUSPEND);
            });
        }
    }

    @Nested
    @DisplayName("INDETERMINATE handling keeps SUSPEND-bearing outcomes")
    class IndeterminateSuspendOutcomePreservation {

        @Test
        @DisplayName("INDETERMINATE(SUSPEND) then PERMIT gives INDETERMINATE with both effects")
        void whenIndeterminateSuspendThenPermitThenIndeterminateWithBothEffects() {
            val votes  = List.of(indeterminateVote("policy-1", Outcome.SUSPEND), permitVote("policy-2"));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }

        @Test
        @DisplayName("PERMIT then INDETERMINATE(SUSPEND) gives INDETERMINATE with both effects")
        void whenPermitThenIndeterminateSuspendThenIndeterminateWithBothEffects() {
            val votes  = List.of(permitVote("policy-1"), indeterminateVote("policy-2", Outcome.SUSPEND));
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);

            assertThat(result).satisfies(r -> {
                assertThat(r.authorizationDecision().decision()).isEqualTo(Decision.INDETERMINATE);
                assertThat(r.outcome()).isEqualTo(Outcome.PERMIT_OR_SUSPEND);
            });
        }
    }

    @Nested
    @DisplayName("indeterminateIsFinal")
    class IndeterminateIsFinalTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("an INDETERMINATE result is final unless a single failed vote could still get the default decision")
        void whenVotesAreCombinedThenResultIsFinalAsExpected(String description, List<Vote> votes, boolean expected) {
            val result = UniqueVoteCombiner.combineMultipleVotes(votes, TEST_METADATA);
            assertThat(UniqueVoteCombiner.indeterminateIsFinal(result)).isEqualTo(expected);
        }

        static Stream<Arguments> whenVotesAreCombinedThenResultIsFinalAsExpected() {
            return Stream.of(
                    arguments("a single failed vote without constraints is not final",
                            List.of(indeterminateVote("a", Outcome.PERMIT)), false),
                    arguments("a single failed vote beside an abstention is not final",
                            List.of(indeterminateVote("a", Outcome.PERMIT), notApplicableVote("b")), false),
                    arguments("a failed voter with constraints is final",
                            List.of(indeterminateVoteWithConstraints("a", Outcome.PERMIT)), true),
                    arguments("a failed vote that could have had two effects is final",
                            List.of(indeterminateVote("a", Outcome.PERMIT_OR_DENY)), true),
                    arguments("two failed votes are final",
                            List.of(indeterminateVote("a", Outcome.PERMIT), indeterminateVote("b", Outcome.PERMIT)),
                            true),
                    arguments("a failed vote beside an applicable vote is final",
                            List.of(indeterminateVote("a", Outcome.PERMIT), permitVote("b")), true),
                    arguments("two applicable votes are final", List.of(permitVote("a"), permitVote("b")), true),
                    arguments("a concrete result is not INDETERMINATE",
                            List.of(permitVote("a"), notApplicableVote("b")), false));
        }
    }

    @Nested
    @DisplayName("order of the votes")
    class OrderOfTheVotesTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("decision and outcome are the same in every order")
        void whenVotesArriveInAnyOrderThenDecisionAndOutcomeAreTheSame(String description, List<Vote> votes,
                Decision expectedDecision, Outcome expectedOutcome) {
            assertThat(orders(votes)).isNotEmpty().allSatisfy(order -> {
                val result = UniqueVoteCombiner.combineMultipleVotes(order, TEST_METADATA);
                assertThat(result).satisfies(
                        r -> assertThat(r.authorizationDecision().decision()).isEqualTo(expectedDecision),
                        r -> assertThat(r.outcome()).isEqualTo(expectedOutcome));
            });
        }

        static Stream<Arguments> whenVotesArriveInAnyOrderThenDecisionAndOutcomeAreTheSame() {
            return Stream.of(
                    arguments("a failed vote blocks an applicable vote beside an abstention",
                            List.of(permitVote("a"), indeterminateVote("b", Outcome.DENY), notApplicableVote("c")),
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),
                    arguments("three applicable votes collide",
                            List.of(permitVote("a"), denyVote("b"), suspendVote("c")), Decision.INDETERMINATE,
                            Outcome.PERMIT_OR_DENY_OR_SUSPEND),
                    arguments("two failed votes name the effects of both",
                            List.of(indeterminateVote("a", Outcome.PERMIT), indeterminateVote("b", Outcome.DENY)),
                            Decision.INDETERMINATE, Outcome.PERMIT_OR_DENY),
                    arguments("a failed vote beside an abstention stands",
                            List.of(indeterminateVote("a", Outcome.SUSPEND), notApplicableVote("b")),
                            Decision.INDETERMINATE, Outcome.SUSPEND),
                    arguments("a single applicable vote wins beside abstentions",
                            List.of(permitVote("a"), notApplicableVote("b"), notApplicableVote("c")), Decision.PERMIT,
                            Outcome.PERMIT));
        }
    }
}
