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

    public static Value evaluateApplicability(CompiledExpression isApplicableExpression, EvaluationContext ctx) {
        if (isApplicableExpression instanceof Value v) {
            return v;
        }
        return ((PureOperator) isApplicableExpression).evaluate(ctx);
    }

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
     * Completes the could-have-been outcome of a short-circuited INDETERMINATE
     * set vote. When a set-level combiner (UNANIMOUS, UNIQUE) settles its
     * decision before folding every child, the un-folded children are still
     * reachable effects, so the partial outcome under-reports the set
     * potential. This broadens the outcome by the un-folded children's
     * compile-time metadata potential without evaluating them, so an enclosing
     * priority combiner does not under-judge the error's criticality (a
     * fail-open). Only INDETERMINATE results are affected, and only at the set
     * level. The terminal PDP vote's outcome has no consumer, so the PDP keeps
     * its hard short-circuit.
     *
     * @param vote the short-circuited combined vote
     * @param unfolded the children not folded into the decision
     * @return the vote with its outcome broadened, or unchanged when not
     * INDETERMINATE or nothing remains
     */
    public static Vote completeSetOutcome(Vote vote, List<? extends CompiledDocument> unfolded) {
        if (vote.authorizationDecision().decision() != Decision.INDETERMINATE || unfolded.isEmpty()) {
            return vote;
        }
        var outcome = vote.outcome();
        for (val document : unfolded) {
            outcome = Outcome.combine(outcome, document.metadata().outcome());
        }
        return vote.withOutcome(outcome);
    }

    /**
     * Completes the could-have-been outcome of a short-circuited INDETERMINATE
     * set vote built from already-evaluated constant child votes (the all-static
     * fold). The applicable children's potential is the union of the non
     * NOT_APPLICABLE votes' outcomes. Folding all of them is idempotent for the
     * children already incorporated and adds those the short-circuit skipped.
     * Mirrors {@link #completeSetOutcome(Vote, List)} for the static path.
     *
     * @param vote the short-circuited combined vote
     * @param childVotes the constant child votes of the set
     * @return the vote with its outcome broadened, or unchanged when not
     * INDETERMINATE
     */
    public static Vote completeSetOutcomeFromVotes(Vote vote, List<Vote> childVotes) {
        if (vote.authorizationDecision().decision() != Decision.INDETERMINATE) {
            return vote;
        }
        var outcome = vote.outcome();
        for (val childVote : childVotes) {
            if (childVote.authorizationDecision().decision() != Decision.NOT_APPLICABLE) {
                outcome = Outcome.combine(outcome, childVote.outcome());
            }
        }
        return vote.withOutcome(outcome);
    }

}
