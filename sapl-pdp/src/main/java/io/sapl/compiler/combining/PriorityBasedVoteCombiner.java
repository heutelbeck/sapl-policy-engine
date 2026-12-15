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
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Effect;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.Vote;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.List;

import static io.sapl.compiler.combining.CombiningUtils.*;

/**
 * Combines votes by priority.
 * <p>
 * <b>Order of the decisions.</b> The priority decision is the strongest. A
 * fixed order decides between the other two:
 * <ul>
 * <li>priority deny: DENY &gt; SUSPEND &gt; PERMIT</li>
 * <li>priority permit: PERMIT &gt; SUSPEND &gt; DENY</li>
 * <li>priority suspend: SUSPEND &gt; DENY &gt; PERMIT</li>
 * </ul>
 * The strongest decision among the concrete votes wins. The votes with that
 * decision merge their obligations and advice. Weaker votes contribute nothing.
 * <p>
 * <b>Failed votes.</b> An INDETERMINATE vote carries an {@link Outcome}. It
 * holds the effects the vote could have had without its error. The vote may
 * also not have been applicable at all. A failed vote counts only if it could
 * have changed the result. It blocks the winning decision, and the result is
 * INDETERMINATE, in two cases:
 * <ul>
 * <li>Its outcome holds an effect that is stronger than the winning decision.
 * The failed vote could have won.</li>
 * <li>Its outcome holds the winning decision and its voter has constraints,
 * that is an obligation, an advice or a transformation (see
 * {@link VoterMetadata#hasConstraints()}). The failed vote could have added
 * constraints that are now missing.</li>
 * </ul>
 * A failed vote that could only have been weaker than the winner, or equal to
 * the winner without any constraints, changes nothing.
 * <p>
 * <b>Transformation uncertainty.</b> Two winning votes with different
 * resources cannot merge. The result is INDETERMINATE. Identical resources are
 * unambiguous and merge. A stronger concrete vote overrides the uncertainty,
 * because the uncertain votes then contribute nothing.
 * <p>
 * <b>Abstentions.</b> A NOT_APPLICABLE vote never changes the result.
 * <p>
 * <b>Order independence.</b> The result depends on the votes and not on their
 * order. Two concrete votes combine directly. As soon as a failed vote is
 * involved, the result is decided from all votes seen so far. The accumulator
 * carries them as its contributing votes.
 * <p>
 * <b>Outcome of the result.</b> A concrete result carries its own decision. An
 * INDETERMINATE result carries the winning decision, if there is one, and every
 * stronger effect a failed vote could have had. These are the decisions the
 * combination could have reached. The default decision of the algorithm is not
 * part of it. The combiner does not know it.
 */
@UtilityClass
public class PriorityBasedVoteCombiner {

    static final String ERROR_PRIORITY_DECISION_INVALID  = "Priority decision must be PERMIT, DENY, or SUSPEND, but was %s.";
    static final String ERROR_TRANSFORMATION_UNCERTAINTY = "Transformation uncertainty: multiple policies define different resource transformations. Cannot determine which transformation to apply.";

    private static final int RANK_PRIORITY     = 2;
    private static final int RANK_CHAIN_HEAD   = 1;
    private static final int RANK_CHAIN_TAIL   = 0;
    private static final int RANK_NOT_CONCRETE = -1;

    /**
     * Combines multiple votes into a single vote using priority-based logic.
     * <p>
     * Every vote is folded. A blocked result can still change, because a stronger
     * concrete vote overrides it, and the outcome of the result needs all votes.
     *
     * @param foldableVotes the votes to combine (may be empty)
     * @param priorityDecision the strongest decision
     * @param voterMetadata metadata for the combined vote
     * @return combined vote, or abstain if input is empty
     */
    public static Vote combineMultipleVotes(List<Vote> foldableVotes, Decision priorityDecision,
            VoterMetadata voterMetadata) {
        if (foldableVotes.isEmpty()) {
            return Vote.abstain(voterMetadata);
        }
        var accumulatorVote = accumulatorVoteFrom(foldableVotes.getFirst(), voterMetadata);
        for (var i = 1; i < foldableVotes.size(); i++) {
            accumulatorVote = combineVotes(accumulatorVote, foldableVotes.get(i), priorityDecision, voterMetadata);
        }
        return accumulatorVote;
    }

    /**
     * Combines votes into an existing accumulator using priority-based logic.
     * <p>
     * Unlike {@link #combineMultipleVotes(List, Decision, VoterMetadata)}, this
     * method treats the accumulator as a pre-existing collection state. Votes are
     * folded INTO the accumulator without the accumulator itself becoming a
     * contribution.
     *
     * @param accumulator the existing accumulator to fold into
     * @param votes the votes to combine into the accumulator
     * @param priorityDecision the strongest decision
     * @param voterMetadata metadata for the combined vote
     * @return combined vote
     */
    public static Vote combineMultipleVotes(Vote accumulator, List<Vote> votes, Decision priorityDecision,
            VoterMetadata voterMetadata) {
        var result = accumulator;
        for (val vote : votes) {
            result = combineVotes(result, vote, priorityDecision, voterMetadata);
        }
        return result;
    }

    /**
     * Wraps a single vote as an accumulator for fold operations.
     * <p>
     * The original vote becomes the sole entry in the contributing votes list.
     * The outcome is preserved from the wrapped vote for extended indeterminate
     * tracking.
     *
     * @param vote the vote to wrap
     * @param voterMetadata metadata for the accumulator
     * @return accumulator vote containing the original as a contributing vote
     */
    public Vote accumulatorVoteFrom(Vote vote, VoterMetadata voterMetadata) {
        return new Vote(vote.authorizationDecision(), vote.errors(), List.of(vote), voterMetadata, vote.outcome());
    }

    /**
     * Folds one more vote into an accumulator. The rules are in the class
     * documentation.
     * <p>
     * The accumulator must be a result of this combiner. Its contributing votes
     * are then all votes folded so far. A single vote without contributing votes
     * counts in this step as the vote folded so far, but it does not become a
     * contributing vote of the result, and later steps do not see it. Only an
     * abstention may therefore start a fold of several votes as it is. Any other
     * vote is first wrapped with
     * {@link #accumulatorVoteFrom(Vote, VoterMetadata)}.
     * <p>
     * Examples for priority deny (DENY &gt; SUSPEND &gt; PERMIT). The same holds
     * in every order of the votes:
     *
     * <pre>
     * Votes                                      | Result
     * -------------------------------------------|--------------
     * PERMIT, DENY                               | DENY
     * PERMIT, SUSPEND                            | SUSPEND
     * PERMIT, NOT_APPLICABLE                     | PERMIT
     * PERMIT, failed PERMIT without constraints  | PERMIT
     * PERMIT, failed PERMIT with constraints     | INDETERMINATE
     * PERMIT, failed SUSPEND                     | INDETERMINATE
     * PERMIT, failed DENY                        | INDETERMINATE
     * DENY, failed PERMIT                        | DENY
     * DENY, failed DENY without constraints      | DENY
     * DENY, failed DENY with constraints         | INDETERMINATE
     * failed PERMIT, NOT_APPLICABLE              | INDETERMINATE
     * PERMIT, failed SUSPEND, DENY               | DENY
     * </pre>
     *
     * @param accumulatorVote the accumulated result (may be NOT_APPLICABLE if
     * starting empty)
     * @param newVote the new vote to incorporate
     * @param priorityDecision the strongest decision
     * @param voterMetadata metadata for the combined result
     * @return the combined vote
     */
    public static Vote combineVotes(Vote accumulatorVote, Vote newVote, Decision priorityDecision,
            VoterMetadata voterMetadata) {
        val accAuthz = accumulatorVote.authorizationDecision();
        val newAuthz = newVote.authorizationDecision();
        val accDec   = accAuthz.decision();
        val newDec   = newAuthz.decision();

        val contributingVotes = appendToList(accumulatorVote.contributingVotes(), newVote);

        // A failed vote is involved. Whether it blocks depends on every vote, so the
        // result is decided from all of them and not from the two at hand.
        if (accDec == Decision.INDETERMINATE || newDec == Decision.INDETERMINATE) {
            // An accumulator without contributing votes is itself a single vote.
            val votes = accumulatorVote.contributingVotes().isEmpty() ? List.of(accumulatorVote, newVote)
                    : contributingVotes;
            return combineWithFailedVotes(votes, contributingVotes, priorityDecision, voterMetadata);
        }

        // An abstention never changes the result.
        if (accDec == Decision.NOT_APPLICABLE) {
            return concreteResult(newAuthz, newVote.outcome(), contributingVotes, voterMetadata);
        }
        if (newDec == Decision.NOT_APPLICABLE) {
            return concreteResult(accAuthz, accumulatorVote.outcome(), contributingVotes, voterMetadata);
        }

        // Two concrete votes. Failed votes folded earlier need no second look. They
        // did not block the accumulator, so they cannot block a decision that is
        // equal or stronger.
        if (accDec == newDec) {
            return handleSameDecision(accAuthz, newAuthz, contributingVotes, accumulatorVote, newVote, voterMetadata);
        }

        // The stronger decision wins alone. The weaker vote stays a contributing
        // vote and contributes no constraints.
        val winner = rank(accDec, priorityDecision) > rank(newDec, priorityDecision) ? accumulatorVote : newVote;
        return concreteResult(winner.authorizationDecision(), winner.outcome(), contributingVotes, voterMetadata);
    }

    /**
     * Decides the result from all votes when at least one of them failed.
     *
     * @param votes all votes folded so far
     * @param contributingVotes the contributing votes of the result
     * @param priorityDecision the strongest decision
     * @param voterMetadata metadata for the combined result
     * @return the winning decision, or INDETERMINATE if a failed vote blocks it
     */
    private static Vote combineWithFailedVotes(List<Vote> votes, List<Vote> contributingVotes,
            Decision priorityDecision, VoterMetadata voterMetadata) {
        val winner         = winnerOf(votes, priorityDecision);
        val winnerDecision = winner.authorizationDecision().decision();
        val winnerRank     = rank(winnerDecision, priorityDecision);
        val failed         = failedOutcome(votes, false);
        val constrained    = failedOutcome(votes, true);

        var blocked = winner.resourcesConflict();
        var outcome = winnerRank == RANK_NOT_CONCRETE ? null : decisionToOutcome(winnerDecision);
        for (val effect : Effect.values()) {
            val effectRank = rank(effect.decision(), priorityDecision);
            if (effectRank > winnerRank && contains(failed, effect)) {
                // The failed vote could have won.
                blocked = true;
                outcome = combineOutcomes(outcome, decisionToOutcome(effect.decision()));
            } else if (effectRank == winnerRank && contains(constrained, effect)) {
                // The failed vote could have added constraints to the winner.
                blocked = true;
            }
        }
        if (!blocked) {
            return concreteResult(winner.authorizationDecision(), outcome, contributingVotes, voterMetadata);
        }
        return indeterminateResult(outcome, errorsOf(votes), contributingVotes, voterMetadata);
    }

    /**
     * The strongest decision among the concrete votes with the merged constraints
     * of all votes that have it.
     *
     * @param authorizationDecision the merged winner, NOT_APPLICABLE without a
     * concrete vote
     * @param resourcesConflict true if two winning votes have different resources
     */
    private record Winner(AuthorizationDecision authorizationDecision, boolean resourcesConflict) {}

    private static Winner winnerOf(List<Vote> votes, Decision priorityDecision) {
        var winner            = AuthorizationDecision.NOT_APPLICABLE;
        var resourcesConflict = false;
        for (val vote : votes) {
            val authz    = vote.authorizationDecision();
            val decision = authz.decision();
            if (decision == Decision.NOT_APPLICABLE || decision == Decision.INDETERMINATE) {
                continue;
            }
            if (decision == winner.decision()) {
                resourcesConflict |= resourcesConflict(winner, authz);
                winner             = mergeConstraints(winner, authz);
            } else if (rank(decision, priorityDecision) > rank(winner.decision(), priorityDecision)) {
                winner            = authz;
                resourcesConflict = false;
            }
        }
        return new Winner(winner, resourcesConflict);
    }

    private static boolean contains(Outcome outcome, Effect effect) {
        return outcome != null && outcome.contains(effect);
    }

    /**
     * The errors of the first failed vote. Without a failed vote the result is
     * blocked by a transformation uncertainty.
     */
    private static List<ErrorValue> errorsOf(List<Vote> votes) {
        for (val vote : votes) {
            if (vote.authorizationDecision().decision() == Decision.INDETERMINATE && !vote.errors().isEmpty()) {
                return vote.errors();
            }
        }
        return List.of(Value.error(ERROR_TRANSFORMATION_UNCERTAINTY));
    }

    /**
     * Merges two votes that share the same concrete decision. Caller invariant:
     * both votes are concrete and
     * {@code accAuthz.decision() == newAuthz.decision()}.
     * Under this invariant {@code combineOutcomes} is idempotent on the
     * matching single-bit outcomes, so the result outcome remains single-bit
     * for both the concrete merge result and the transformation-uncertainty
     * INDETERMINATE result (the would-have-been marker correctly equals the
     * agreed decision).
     */
    private static Vote handleSameDecision(AuthorizationDecision accAuthz, AuthorizationDecision newAuthz,
            List<Vote> contributingVotes, Vote accVote, Vote newVote, VoterMetadata voterMetadata) {
        if (resourcesConflict(accAuthz, newAuthz)) {
            val transformationError = Value.error(ERROR_TRANSFORMATION_UNCERTAINTY);
            return indeterminateResult(combineOutcomes(accVote.outcome(), newVote.outcome()),
                    List.of(transformationError), contributingVotes, voterMetadata);
        }
        val merged = mergeConstraints(accAuthz, newAuthz);
        return concreteResult(merged, combineOutcomes(accVote.outcome(), newVote.outcome()), contributingVotes,
                voterMetadata);
    }

    private static Vote concreteResult(AuthorizationDecision authz, Outcome outcome, List<Vote> contributingVotes,
            VoterMetadata voterMetadata) {
        return new Vote(authz, List.of(), contributingVotes, voterMetadata, outcome);
    }

    /**
     * The strength of a decision under a priority. A vote that is not concrete
     * ranks below every concrete decision.
     */
    private static int rank(Decision decision, Decision priorityDecision) {
        if (decision == Decision.NOT_APPLICABLE || decision == Decision.INDETERMINATE) {
            return RANK_NOT_CONCRETE;
        }
        if (decision == priorityDecision) {
            return RANK_PRIORITY;
        }
        if (decision == nonPriorityChainHead(priorityDecision)) {
            return RANK_CHAIN_HEAD;
        }
        return RANK_CHAIN_TAIL;
    }

    /**
     * Returns the stronger of the two decisions that are not the priority
     * decision. This encodes the per-priority chain:
     * <ul>
     * <li>priority deny chain: DENY &gt; SUSPEND &gt; PERMIT, so SUSPEND is
     * stronger than PERMIT</li>
     * <li>priority permit chain: PERMIT &gt; SUSPEND &gt; DENY, so SUSPEND is
     * stronger than DENY</li>
     * <li>priority suspend chain: SUSPEND &gt; DENY &gt; PERMIT, so DENY is
     * stronger than PERMIT</li>
     * </ul>
     */
    private static Decision nonPriorityChainHead(Decision priorityDecision) {
        return switch (priorityDecision) {
        case PERMIT, DENY -> Decision.SUSPEND;
        case SUSPEND      -> Decision.DENY;
        default           ->
            throw new IllegalArgumentException(ERROR_PRIORITY_DECISION_INVALID.formatted(priorityDecision));
        };
    }

}
