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

import io.sapl.api.model.*;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.Vote;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Shared utility methods for combining algorithm implementations.
 */
@UtilityClass
public class CombiningUtils {

    static final String ERROR_NON_CONCRETE_DECISION = "Cannot map non-concrete decision %s to an outcome.";

    /**
     * Appends an element to a list, returning a new immutable list.
     *
     * @param <T> the element type
     * @param list the original list
     * @param newElement the element to append
     * @return a new list with the element appended
     */
    public static <T> List<T> appendToList(List<T> list, T newElement) {
        if (list.isEmpty())
            return List.of(newElement);
        val result = new ArrayList<T>(list.size() + 1);
        result.addAll(list);
        result.add(newElement);
        return result;
    }

    /**
     * The documents of a combining voter, sorted by how they are evaluated.
     *
     * @param foldableVotes the votes that are known at compile time
     * @param purePolicies the documents that vote without reading attributes
     * @param streamPolicies the documents that read attributes to vote
     */
    public record StratifiedPolicies(
            List<Vote> foldableVotes,
            List<CompiledDocument> purePolicies,
            List<CompiledDocument> streamPolicies) {

        List<CompiledDocument> allIndexedPolicies() {
            if (streamPolicies.isEmpty()) {
                return purePolicies;
            }
            if (purePolicies.isEmpty()) {
                return streamPolicies;
            }
            val combined = new ArrayList<CompiledDocument>(purePolicies.size() + streamPolicies.size());
            combined.addAll(purePolicies);
            combined.addAll(streamPolicies);
            return combined;
        }
    }

    /**
     * Sorts compiled documents by how they are evaluated. A document that is
     * never applicable is left out.
     *
     * @param compiledPolicies the compiled documents
     * @return the documents sorted into constant votes, pure documents and
     * streaming documents
     */
    public static StratifiedPolicies classifyPoliciesByEvaluationStrategy(
            List<? extends CompiledDocument> compiledPolicies) {
        val foldableVotes  = new ArrayList<Vote>();
        val purePolicies   = new ArrayList<CompiledDocument>();
        val streamPolicies = new ArrayList<CompiledDocument>();

        for (val policy : compiledPolicies) {
            val isApplicable = policy.isApplicable();
            val voter        = policy.voter();

            if (isApplicable instanceof BooleanValue(var b) && !b) {
                continue; // Constant FALSE is not applicable. Skip.
            }

            if (isApplicable instanceof ErrorValue error) {
                if (policy.applicabilityAndVote() instanceof StreamVoter) {
                    // A streaming section that is FALSE dominates the error, so it decides.
                    streamPolicies.add(policy);
                } else {
                    foldableVotes.add(Vote.error(error, policy.metadata()));
                }
            } else if (isApplicable instanceof BooleanValue && voter instanceof Vote vote) {
                foldableVotes.add(vote);
            } else if (voter instanceof StreamVoter) {
                streamPolicies.add(policy);
            } else {
                purePolicies.add(policy);
            }
        }
        return new StratifiedPolicies(foldableVotes, purePolicies, streamPolicies);
    }

    /**
     * Evaluates the applicability of a document. The expression is a constant
     * or a pure operator.
     *
     * @param isApplicableExpression the compiled applicability expression
     * @param ctx the evaluation context
     * @return the value of the expression
     */
    public static Value evaluateApplicability(CompiledExpression isApplicableExpression, EvaluationContext ctx) {
        if (isApplicableExpression instanceof Value v) {
            return v;
        }
        return ((PureOperator) isApplicableExpression).evaluate(ctx);
    }

    /**
     * Views an array as a list of the element type the caller expects.
     *
     * @param <T> the element type
     * @param array the array, whose elements must all be of type {@code T}
     * @return a list backed by the array
     */
    @SuppressWarnings("unchecked")
    public static <T> List<T> asTypedList(Object[] array) {
        return (List<T>) (List<?>) Arrays.asList(array);
    }

    /**
     * Converts a concrete decision (PERMIT, DENY, or SUSPEND) to its corresponding
     * outcome.
     *
     * @param decision the decision to convert (must be PERMIT, DENY, or SUSPEND)
     * @return Outcome.PERMIT for PERMIT, Outcome.DENY for DENY, Outcome.SUSPEND
     * for SUSPEND
     * @throws IllegalArgumentException if the decision is INDETERMINATE or
     * NOT_APPLICABLE
     */
    public static Outcome decisionToOutcome(Decision decision) {
        return switch (decision) {
        case PERMIT                        -> Outcome.PERMIT;
        case DENY                          -> Outcome.DENY;
        case SUSPEND                       -> Outcome.SUSPEND;
        case INDETERMINATE, NOT_APPLICABLE ->
            throw new IllegalArgumentException(ERROR_NON_CONCRETE_DECISION.formatted(decision));
        };
    }

    /**
     * Merges constraints from two authorization decisions with the same
     * effect.
     * <p>
     * Assumes transformation uncertainty has been checked before calling.
     *
     * @param a first authorization decision
     * @param b second authorization decision
     * @return merged authorization decision with concatenated obligations/advice
     */
    public static AuthorizationDecision mergeConstraints(AuthorizationDecision a, AuthorizationDecision b) {
        val resourceA   = a.resource();
        val resourceB   = b.resource();
        val resource    = Value.UNDEFINED.equals(resourceA) ? resourceB : resourceA;
        val obligations = a.obligations().append(b.obligations());
        val advice      = a.advice().append(b.advice());
        return new AuthorizationDecision(a.decision(), obligations, advice, resource);
    }

    /**
     * Makes a single vote the accumulator that further votes are folded into. The
     * vote is its only contributing vote. Its decision, its errors and its outcome
     * are kept.
     *
     * @param vote the vote to wrap
     * @param voterMetadata metadata for the accumulator
     * @return accumulator vote containing the original as a contributing vote
     */
    public static Vote accumulatorVoteFrom(Vote vote, VoterMetadata voterMetadata) {
        return new Vote(vote.authorizationDecision(), vote.errors(), List.of(vote), voterMetadata, vote.outcome());
    }

    /**
     * The votes folded into an accumulator. An accumulator without contributing
     * votes is itself a single vote.
     *
     * @param accumulatorVote the accumulator
     * @return its contributing votes, or the accumulator alone if it has none
     */
    static List<Vote> foldedVotes(Vote accumulatorVote) {
        val contributingVotes = accumulatorVote.contributingVotes();
        if (contributingVotes.isEmpty()) {
            return List.of(accumulatorVote);
        }
        return contributingVotes;
    }

    /**
     * The votes folded into an accumulator followed by a new vote. An accumulator
     * without contributing votes is itself a single vote.
     *
     * @param accumulatorVote the accumulator
     * @param newVote the vote that is folded into it
     * @param contributingVotes the contributing votes of the accumulator followed
     * by the new vote
     * @return the contributing votes as given, or the accumulator and the new vote
     * if the accumulator has no contributing votes
     */
    static List<Vote> allVotes(Vote accumulatorVote, Vote newVote, List<Vote> contributingVotes) {
        if (accumulatorVote.contributingVotes().isEmpty()) {
            return List.of(accumulatorVote, newVote);
        }
        return contributingVotes;
    }

    /**
     * Creates an INDETERMINATE vote with the given outcome and errors.
     *
     * @param outcome the extended indeterminate outcome
     * @param errors the errors that caused the indeterminate result
     * @param contributingVotes the votes that contributed to this result
     * @param voterMetadata metadata for the result
     * @return an INDETERMINATE vote
     */
    public static Vote indeterminateResult(Outcome outcome, List<ErrorValue> errors, List<Vote> contributingVotes,
            VoterMetadata voterMetadata) {
        return new Vote(AuthorizationDecision.INDETERMINATE, errors, contributingVotes, voterMetadata, outcome);
    }

    /**
     * Combines two outcomes into the union of their effect sets, tolerating null
     * inputs by treating null as "no contribution".
     *
     * @param a first outcome (may be null)
     * @param b second outcome (may be null)
     * @return the union outcome, or whichever input is non-null when one is null
     */
    public static Outcome combineOutcomes(Outcome a, Outcome b) {
        if (a == null)
            return b;
        if (b == null)
            return a;
        return Outcome.combine(a, b);
    }

    /**
     * The effects the failed votes could have had.
     *
     * @param votes all votes folded so far
     * @param onlyWithConstraints true to count only failed votes whose voter has
     * constraints
     * @return the union of their outcomes, or null if no failed vote counts
     */
    static Outcome failedOutcome(List<Vote> votes, boolean onlyWithConstraints) {
        Outcome failed = null;
        for (val vote : votes) {
            if (vote.authorizationDecision().decision() != Decision.INDETERMINATE) {
                continue;
            }
            // A failed vote without an outcome could have been anything.
            if (vote.outcome() == null) {
                return Outcome.PERMIT_OR_DENY_OR_SUSPEND;
            }
            if (!onlyWithConstraints || vote.voter().hasConstraints()) {
                failed = combineOutcomes(failed, vote.outcome());
            }
        }
        return failed;
    }

    /**
     * Transformation uncertainty: both decisions define a resource and the
     * resources differ. Identical transformations are unambiguous and merge.
     *
     * @param a first decision
     * @param b second decision
     * @return true if the two decisions transform the resource differently
     */
    static boolean resourcesConflict(AuthorizationDecision a, AuthorizationDecision b) {
        val resourceA = a.resource();
        val resourceB = b.resource();
        return !Value.UNDEFINED.equals(resourceA) && !Value.UNDEFINED.equals(resourceB) && !resourceA.equals(resourceB);
    }

}
