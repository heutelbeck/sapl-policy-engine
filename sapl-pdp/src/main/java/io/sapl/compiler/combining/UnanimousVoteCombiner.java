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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.Vote;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.HashSet;
import java.util.List;

import static io.sapl.ast.Outcome.combine;
import static io.sapl.compiler.combining.CombiningUtils.*;

/**
 * Combines votes by unanimity.
 * <p>
 * <b>Agreement.</b> All concrete votes must agree. NOT_APPLICABLE votes do
 * not take part.
 * <ul>
 * <li><b>Normal mode:</b> The votes agree if they have the same decision.
 * Their obligations and advice are merged. Two votes with different resources
 * cannot merge (transformation uncertainty). Identical resources merge.</li>
 * <li><b>Strict mode:</b> The votes agree only if they are identical in
 * decision, obligations, advice and resource. Obligations and advice are
 * compared as sets, so their order does not count. The order inside a
 * resource counts.</li>
 * </ul>
 * Votes that do not agree give INDETERMINATE.
 * <p>
 * <b>Failed votes.</b> An INDETERMINATE vote carries an {@link Outcome}. It
 * holds the effects the vote could have had without its error. The vote may
 * also not have been applicable at all. A failed vote counts only if it could
 * have changed the result. It blocks the agreed decision, and the result is
 * INDETERMINATE, in these cases:
 * <ul>
 * <li>Its outcome holds another effect than the agreed decision. The failed
 * vote could have disagreed.</li>
 * <li>Its outcome holds the agreed decision and its voter has constraints,
 * that is an obligation, an advice or a transformation (see
 * {@link VoterMetadata#hasConstraints()}). The failed vote could have added
 * constraints that are now missing.</li>
 * <li>Strict mode only: its outcome holds the agreed decision and the agreed
 * vote has constraints. The failed vote has none and would not have been
 * identical.</li>
 * </ul>
 * A failed vote that could only have been the agreed decision without any
 * constraints changes nothing.
 * <p>
 * <b>Order independence.</b> The result depends on the votes and not on their
 * order. Concrete votes combine directly. As soon as an INDETERMINATE is
 * involved, the result is decided from all votes seen so far. The accumulator
 * carries them as its contributing votes.
 * <p>
 * <b>Outcome of the result.</b> A concrete result carries its own decision. An
 * INDETERMINATE result carries the decisions of all concrete votes and every
 * effect a failed vote could have had. The default decision of the algorithm
 * is not part of it. The combiner does not know it.
 */
@UtilityClass
public class UnanimousVoteCombiner {

    static final String ERROR_EFFECT_DISAGREEMENT        = "Policies disagree on effect during unanimous combining.";
    static final String ERROR_NOT_IDENTICAL              = "Policies are not identical during strict unanimous combining.";
    static final String ERROR_TRANSFORMATION_UNCERTAINTY = "Transformation uncertainty: multiple policies define different resource transformations.";

    /**
     * Combines multiple votes into a single vote using unanimous semantics.
     * <p>
     * Every vote is folded, so the outcome of the result names every effect that
     * was possible.
     *
     * @param votes the votes to combine (may be empty)
     * @param voterMetadata metadata for the combined vote
     * @param strictMode if true, requires exact equality. If false, only
     * requires agreement on the decision
     * @return combined vote, or abstain if input is empty
     */
    public static Vote combineMultipleVotes(List<Vote> votes, VoterMetadata voterMetadata, boolean strictMode) {
        if (votes.isEmpty()) {
            return Vote.abstain(voterMetadata);
        }
        var accumulatorVote = accumulatorVoteFrom(votes.getFirst(), voterMetadata);
        for (val vote : votes.subList(1, votes.size())) {
            accumulatorVote = combineVotes(accumulatorVote, vote, voterMetadata, strictMode);
        }
        return accumulatorVote;
    }

    /**
     * Combines votes into an existing accumulator using unanimous semantics.
     * <p>
     * Unlike {@link #combineMultipleVotes(List, VoterMetadata, boolean)}, this
     * method treats the accumulator as a pre-existing collection state. Votes are
     * folded INTO the accumulator without the accumulator itself becoming a
     * contribution.
     *
     * @param accumulator the existing accumulator to fold into
     * @param votes the votes to combine into the accumulator
     * @param voterMetadata metadata for the combined vote
     * @param strictMode if true, requires exact equality
     * @return combined vote
     */
    public static Vote combineMultipleVotes(Vote accumulator, List<Vote> votes, VoterMetadata voterMetadata,
            boolean strictMode) {
        var result = accumulator;
        for (val vote : votes) {
            result = combineVotes(result, vote, voterMetadata, strictMode);
        }
        return result;
    }

    /**
     * Wraps a single vote as an accumulator for fold operations.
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
     * Examples for normal mode. The same holds in every order of the votes:
     *
     * <pre>
     * Votes                                      | Result
     * -------------------------------------------|--------------
     * PERMIT, PERMIT                             | PERMIT (merged)
     * PERMIT, DENY                               | INDETERMINATE
     * PERMIT, NOT_APPLICABLE                     | PERMIT
     * PERMIT, failed PERMIT without constraints  | PERMIT
     * PERMIT, failed PERMIT with constraints     | INDETERMINATE
     * PERMIT, failed DENY                        | INDETERMINATE
     * failed PERMIT, NOT_APPLICABLE              | INDETERMINATE
     * </pre>
     *
     * @param accumulatorVote the accumulated result
     * @param newVote the new vote to incorporate
     * @param voterMetadata metadata for the combined result
     * @param strictMode if true, requires exact equality
     * @return the combined vote
     */
    public static Vote combineVotes(Vote accumulatorVote, Vote newVote, VoterMetadata voterMetadata,
            boolean strictMode) {
        val accDec = accumulatorVote.authorizationDecision().decision();
        val newDec = newVote.authorizationDecision().decision();

        val contributingVotes = appendToList(accumulatorVote.contributingVotes(), newVote);

        // An INDETERMINATE is involved. Whether a failed vote blocks depends on every
        // vote, so the result is decided from all of them and not from the two at
        // hand.
        if (accDec == Decision.INDETERMINATE || newDec == Decision.INDETERMINATE) {
            // An accumulator without contributing votes is itself a single vote.
            val votes = accumulatorVote.contributingVotes().isEmpty() ? List.of(accumulatorVote, newVote)
                    : contributingVotes;
            return combineAllVotes(votes, contributingVotes, voterMetadata, strictMode);
        }

        // Both NOT_APPLICABLE
        if (accDec == Decision.NOT_APPLICABLE && newDec == Decision.NOT_APPLICABLE) {
            return Vote.abstain(voterMetadata, contributingVotes);
        }

        // One NOT_APPLICABLE. Take the other.
        if (accDec == Decision.NOT_APPLICABLE) {
            return Vote.combinedVote(newVote.authorizationDecision(), voterMetadata, contributingVotes,
                    newVote.outcome());
        }
        if (newDec == Decision.NOT_APPLICABLE) {
            return Vote.combinedVote(accumulatorVote.authorizationDecision(), voterMetadata, contributingVotes,
                    accumulatorVote.outcome());
        }

        // Two concrete votes. Failed votes folded earlier need no second look. They
        // did not block the accumulator. If the new vote agrees, they still do not
        // block. If it does not agree, the result is INDETERMINATE anyway.
        if (strictMode) {
            return combineStrictMode(accumulatorVote, newVote, voterMetadata, contributingVotes);
        }
        return combineNormalMode(accumulatorVote, newVote, voterMetadata, contributingVotes);
    }

    /**
     * Decides the result from all votes when an INDETERMINATE is involved.
     *
     * @param votes all votes folded so far
     * @param contributingVotes the contributing votes of the result
     * @param voterMetadata metadata for the combined result
     * @param strictMode if true, requires exact equality
     * @return the agreed decision, NOT_APPLICABLE without any applicable vote, or
     * INDETERMINATE if the votes do not agree or a failed vote blocks
     */
    private static Vote combineAllVotes(List<Vote> votes, List<Vote> contributingVotes, VoterMetadata voterMetadata,
            boolean strictMode) {
        val agreement   = agreementOf(votes, strictMode);
        val failed      = failedOutcome(votes, false);
        val constrained = failedOutcome(votes, true);
        val agreed      = agreement.authorizationDecision();

        if (agreed == null) {
            if (failed == null) {
                return Vote.abstain(voterMetadata, contributingVotes);
            }
            return indeterminateResult(failed, errorsOf(votes, null), contributingVotes, voterMetadata);
        }

        val agreedOutcome = decisionToOutcome(agreed.decision());
        // The failed vote could have disagreed.
        var blocked = agreement.error() != null || (failed != null && failed != agreedOutcome);
        // The failed vote could have added constraints to the agreed vote.
        blocked |= constrained != null;
        // A failed vote without constraints would not have been identical to an agreed
        // vote with constraints.
        blocked |= strictMode && failed != null && hasConstraints(agreed);
        if (!blocked) {
            return Vote.combinedVote(agreed, voterMetadata, contributingVotes, agreedOutcome);
        }
        return indeterminateResult(combineOutcomes(agreement.outcome(), failed), errorsOf(votes, agreement.error()),
                contributingVotes, voterMetadata);
    }

    /**
     * What the concrete votes agree on.
     *
     * @param authorizationDecision the agreed vote with merged constraints, the
     * first concrete vote if they do not agree, null without a concrete vote
     * @param outcome the decisions of all concrete votes, null without a concrete
     * vote
     * @param error why the concrete votes do not agree, null if they agree
     */
    private record Agreement(AuthorizationDecision authorizationDecision, Outcome outcome, String error) {}

    private static Agreement agreementOf(List<Vote> votes, boolean strictMode) {
        AuthorizationDecision agreed  = null;
        Outcome               outcome = null;
        String                error   = null;
        for (val vote : votes) {
            val authz    = vote.authorizationDecision();
            val decision = authz.decision();
            if (decision == Decision.NOT_APPLICABLE || decision == Decision.INDETERMINATE) {
                continue;
            }
            outcome = combineOutcomes(outcome, decisionToOutcome(decision));
            if (agreed == null) {
                agreed = authz;
            } else if (error == null) {
                error = disagreement(agreed, authz, strictMode);
                if (error == null && !strictMode) {
                    agreed = mergeConstraints(agreed, authz);
                }
            }
        }
        return new Agreement(agreed, outcome, error);
    }

    /**
     * @return the reason why two concrete votes do not agree, null if they agree
     */
    private static String disagreement(AuthorizationDecision a, AuthorizationDecision b, boolean strictMode) {
        if (strictMode) {
            return areIdentical(a, b) ? null : ERROR_NOT_IDENTICAL;
        }
        if (a.decision() != b.decision()) {
            return ERROR_EFFECT_DISAGREEMENT;
        }
        return resourcesConflict(a, b) ? ERROR_TRANSFORMATION_UNCERTAINTY : null;
    }

    /**
     * The reason why the concrete votes do not agree, otherwise the errors of the
     * first failed vote.
     */
    private static List<ErrorValue> errorsOf(List<Vote> votes, String disagreement) {
        if (disagreement != null) {
            return List.of(Value.error(disagreement));
        }
        for (val vote : votes) {
            if (vote.authorizationDecision().decision() == Decision.INDETERMINATE) {
                return vote.errors();
            }
        }
        return List.of();
    }

    private static Vote combineNormalMode(Vote accumulatorVote, Vote newVote, VoterMetadata voterMetadata,
            List<Vote> contributingVotes) {
        val accAuthz = accumulatorVote.authorizationDecision();
        val newAuthz = newVote.authorizationDecision();
        val outcome  = combine(decisionToOutcome(accAuthz.decision()), decisionToOutcome(newAuthz.decision()));

        val disagreement = disagreement(accAuthz, newAuthz, false);
        if (disagreement != null) {
            return indeterminateResult(outcome, List.of(Value.error(disagreement)), contributingVotes, voterMetadata);
        }
        return Vote.combinedVote(mergeConstraints(accAuthz, newAuthz), voterMetadata, contributingVotes, outcome);
    }

    private static Vote combineStrictMode(Vote accumulatorVote, Vote newVote, VoterMetadata voterMetadata,
            List<Vote> contributingVotes) {
        val accAuthz = accumulatorVote.authorizationDecision();
        val newAuthz = newVote.authorizationDecision();
        val outcome  = combine(decisionToOutcome(accAuthz.decision()), decisionToOutcome(newAuthz.decision()));

        if (areIdentical(accAuthz, newAuthz)) {
            return Vote.combinedVote(accAuthz, voterMetadata, contributingVotes, outcome);
        }
        return indeterminateResult(outcome, List.of(Value.error(ERROR_NOT_IDENTICAL)), contributingVotes,
                voterMetadata);
    }

    /**
     * Obligations and advice are sets, so their order does not count. The resource
     * is compared exactly.
     */
    private static boolean areIdentical(AuthorizationDecision a, AuthorizationDecision b) {
        return a.decision() == b.decision() && sameElements(a.obligations(), b.obligations())
                && sameElements(a.advice(), b.advice()) && a.resource().equals(b.resource());
    }

    private static boolean sameElements(ArrayValue a, ArrayValue b) {
        return a.equals(b) || new HashSet<>(a).equals(new HashSet<>(b));
    }

    private static boolean hasConstraints(AuthorizationDecision authorizationDecision) {
        return !authorizationDecision.obligations().isEmpty() || !authorizationDecision.advice().isEmpty()
                || !Value.UNDEFINED.equals(authorizationDecision.resource());
    }

    /**
     * Tells whether an INDETERMINATE result can still change.
     * <p>
     * It can change as long as it comes only from failed votes without
     * constraints that could all only have had the same single effect. A concrete
     * vote with that effect then gives that vote, and without a further vote the
     * default decision may apply. Every other INDETERMINATE result stands. No
     * further vote changes it.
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
        val votes = vote.contributingVotes().isEmpty() ? List.of(vote) : vote.contributingVotes();
        for (val contributingVote : votes) {
            val decision = contributingVote.authorizationDecision().decision();
            if (decision == Decision.NOT_APPLICABLE) {
                continue;
            }
            if (decision != Decision.INDETERMINATE || contributingVote.voter().hasConstraints()) {
                return true;
            }
        }
        return false;
    }

}
