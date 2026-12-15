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
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.Vote;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.List;

import static io.sapl.compiler.combining.CombiningUtils.*;

/**
 * Combines votes by uniqueness (only-one-applicable).
 * <p>
 * <b>Uniqueness.</b> Exactly one voter may be applicable. This enforces
 * mutual exclusivity in a policy configuration:
 * <ul>
 * <li><b>Zero applicable:</b> NOT_APPLICABLE</li>
 * <li><b>One applicable:</b> the vote of that voter</li>
 * <li><b>Several applicable:</b> INDETERMINATE (configuration error)</li>
 * </ul>
 * <p>
 * <b>Failed votes.</b> An INDETERMINATE vote counts as applicable. Nobody
 * knows whether its voter would have been applicable without the error. A
 * failed vote therefore blocks every concrete vote beside it, whatever effect
 * it could have had and whether or not its voter has constraints. The two
 * voters could both have been applicable. This differs from the priority and
 * the unanimous algorithm, where a failed vote that could only have agreed
 * with the result does not count.
 * <p>
 * <b>Order independence.</b> The result depends on the votes and not on their
 * order.
 * <p>
 * <b>Outcome of the result.</b> A concrete result carries its own decision. An
 * INDETERMINATE result carries the decisions of all concrete votes and every
 * effect a failed vote could have had (see {@link Outcome}). The default
 * decision of the algorithm is not part of it. The combiner does not know it.
 */
@UtilityClass
public class UniqueVoteCombiner {

    static final String ERROR_MULTIPLE_APPLICABLE = "Multiple applicable policies found during combining votes using the unique combining algorithm.";

    /**
     * Combines multiple votes into a single vote using unique semantics.
     * <p>
     * Every vote is folded, so the outcome of the result names every effect that
     * was possible.
     *
     * @param votes the votes to combine (maybe empty)
     * @param voterMetadata metadata for the combined vote
     * @return combined vote, or abstain if input is empty
     */
    public static Vote combineMultipleVotes(List<Vote> votes, VoterMetadata voterMetadata) {
        if (votes.isEmpty()) {
            return Vote.abstain(voterMetadata);
        }
        var accumulatorVote = accumulatorVoteFrom(votes.getFirst(), voterMetadata);
        for (val vote : votes.subList(1, votes.size())) {
            accumulatorVote = combineVotes(accumulatorVote, vote, voterMetadata);
        }
        return accumulatorVote;
    }

    /**
     * Combines votes into an existing accumulator using unique semantics.
     * <p>
     * Unlike {@link #combineMultipleVotes(List, VoterMetadata)}, this method
     * treats the accumulator as a pre-existing collection state. Votes are
     * folded INTO the accumulator without the accumulator itself becoming a
     * contribution.
     *
     * @param accumulator the existing accumulator to fold into
     * @param votes the votes to combine into the accumulator
     * @param voterMetadata metadata for the combined vote
     * @return combined vote
     */
    public static Vote combineMultipleVotes(Vote accumulator, List<Vote> votes, VoterMetadata voterMetadata) {
        var result = accumulator;
        for (val vote : votes) {
            result = combineVotes(result, vote, voterMetadata);
        }
        return result;
    }

    /**
     * Wraps a single vote as an accumulator for fold operations.
     * <p>
     * The original vote becomes the sole entry in the contributing votes list.
     *
     * @param vote the vote to wrap
     * @param voterMetadata metadata for the accumulator
     * @return accumulator vote containing the original as a contributing vote
     */
    public static Vote accumulatorVoteFrom(Vote vote, VoterMetadata voterMetadata) {
        return new Vote(vote.authorizationDecision(), vote.errors(), List.of(vote), voterMetadata, vote.outcome());
    }

    /**
     * Folds one more vote into an accumulator. The rules are in the class
     * documentation. A concrete decision stands for PERMIT, DENY or SUSPEND:
     *
     * <pre>
     * Accumulator      | New Vote        | Result
     * -----------------|-----------------|------------------
     * NOT_APPLICABLE   | NOT_APPLICABLE  | NOT_APPLICABLE
     * NOT_APPLICABLE   | concrete        | new vote
     * concrete         | NOT_APPLICABLE  | accumulator
     * concrete         | concrete        | INDETERMINATE (collision)
     * INDETERMINATE    | any             | INDETERMINATE
     * any              | INDETERMINATE   | INDETERMINATE
     * </pre>
     *
     * @param accumulatorVote the accumulated result
     * @param newVote the new vote to incorporate
     * @param voterMetadata metadata for the combined result
     * @return the combined vote
     */
    public static Vote combineVotes(Vote accumulatorVote, Vote newVote, VoterMetadata voterMetadata) {
        val accDec = accumulatorVote.authorizationDecision().decision();
        val newDec = newVote.authorizationDecision().decision();

        val contributingVotes = appendToList(accumulatorVote.contributingVotes(), newVote);

        // A failed vote counts as applicable. It stands alone or it stands beside
        // another applicable vote. Both give INDETERMINATE. The first error is kept.
        if (accDec == Decision.INDETERMINATE || newDec == Decision.INDETERMINATE) {
            val source = accDec == Decision.INDETERMINATE ? accumulatorVote : newVote;
            return indeterminateResult(possibleEffects(accumulatorVote, newVote), source.errors(), contributingVotes,
                    voterMetadata);
        }

        // Both NOT_APPLICABLE
        if (accDec == Decision.NOT_APPLICABLE && newDec == Decision.NOT_APPLICABLE) {
            return Vote.abstain(voterMetadata, contributingVotes);
        }

        // Exactly one applicable. Take it.
        if (accDec == Decision.NOT_APPLICABLE) {
            return Vote.combinedVote(newVote.authorizationDecision(), voterMetadata, contributingVotes,
                    newVote.outcome());
        }
        if (newDec == Decision.NOT_APPLICABLE) {
            return Vote.combinedVote(accumulatorVote.authorizationDecision(), voterMetadata, contributingVotes,
                    accumulatorVote.outcome());
        }

        // Both applicable means a collision.
        val collisionError = Value.error(ERROR_MULTIPLE_APPLICABLE);
        return indeterminateResult(possibleEffects(accumulatorVote, newVote), List.of(collisionError),
                contributingVotes, voterMetadata);
    }

    /**
     * The effects the two votes had or could have had.
     */
    private static Outcome possibleEffects(Vote accumulatorVote, Vote newVote) {
        return combineOutcomes(possibleEffects(accumulatorVote), possibleEffects(newVote));
    }

    /**
     * @return the decision of a concrete vote, the outcome of an INDETERMINATE
     * vote, null for a NOT_APPLICABLE vote. A NOT_APPLICABLE vote carries the
     * effects its voter could have in general. They are no possible effects of
     * this result.
     */
    private static Outcome possibleEffects(Vote vote) {
        val decision = vote.authorizationDecision().decision();
        if (decision == Decision.NOT_APPLICABLE) {
            return null;
        }
        if (decision != Decision.INDETERMINATE) {
            return decisionToOutcome(decision);
        }
        // A failed vote without an outcome could have been anything.
        return vote.outcome() == null ? Outcome.PERMIT_OR_DENY_OR_SUSPEND : vote.outcome();
    }

    /**
     * Tells whether an INDETERMINATE result can still change.
     * <p>
     * It can change only as long as it comes from a single failed vote without
     * constraints that could only have had a single effect, and all other voters
     * abstained. The default decision may then apply, if no further voter is
     * applicable. Every other INDETERMINATE result stands. No further vote
     * changes it.
     *
     * @param vote the combined vote
     * @return true if the vote is INDETERMINATE and no further vote can change
     * that
     */
    static boolean indeterminateIsFinal(Vote vote) {
        if (vote.authorizationDecision().decision() != Decision.INDETERMINATE) {
            return false;
        }
        val outcome = vote.outcome();
        if (outcome == null || outcome.isAmbiguous()) {
            return true;
        }
        val votes       = vote.contributingVotes().isEmpty() ? List.of(vote) : vote.contributingVotes();
        var failedVotes = 0;
        for (val contributingVote : votes) {
            val decision = contributingVote.authorizationDecision().decision();
            if (decision == Decision.NOT_APPLICABLE) {
                continue;
            }
            if (decision != Decision.INDETERMINATE || contributingVote.voter().hasConstraints()) {
                return true;
            }
            failedVotes++;
        }
        return failedVotes != 1;
    }

}
