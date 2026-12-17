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

import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Effect;
import io.sapl.ast.PolicySet;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.*;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.index.IndexFactory;
import io.sapl.compiler.index.PolicyIndex;
import io.sapl.compiler.policyset.CompiledPolicySet;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.policy.CoverageVoter;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static io.sapl.compiler.combining.CombiningUtils.classifyPoliciesByEvaluationStrategy;
import static io.sapl.compiler.policyset.PolicySetUtil.ERROR_UNEXPECTED_STREAM_IN_FOR_EXPRESSION;

/**
 * Compiles policy sets using a priority combining algorithm.
 * <p>
 * The priority algorithm combines all applicable child votes via
 * {@link PriorityBasedVoteCombiner} with a fixed
 * {@link Effect priorityDecision} that wins ties (PERMIT, DENY, or
 * SUSPEND). Unlike UNIQUE and UNANIMOUS, no early termination is
 * possible: the highest-priority decision can only be determined after
 * every applicable child has voted.
 * <p>
 * Stream evaluation walks all matching policies sequentially per
 * snapshot round, combining each child vote into the running
 * accumulator. Returns an incomplete result when any child voter has
 * unbound attribute dependencies in this snapshot.
 */
@UtilityClass
public class PriorityVoteCompiler {

    /**
     * Compiles the voter and the coverage voter of a policy set that combines
     * its policies by priority.
     *
     * @param policySet the policy set
     * @param compiledPolicies the compiled policies of the set
     * @param isApplicable the compiled for-expression of the set
     * @param voterMetadata metadata for the combined vote
     * @param priorityDecision the strongest decision
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @param ctx the compilation context
     * @return the voter and the coverage voter of the policy set
     */
    public static VoterAndCoverage compilePolicySet(PolicySet policySet,
            List<? extends CompiledDocument> compiledPolicies, CompiledExpression isApplicable,
            VoterMetadata voterMetadata, Effect priorityDecision, DefaultDecision defaultDecision,
            ErrorHandling errorHandling, CompilationContext ctx) {
        val voter         = compileVoter(compiledPolicies, voterMetadata, priorityDecision, defaultDecision,
                errorHandling, ctx);
        val coverageVoter = compileCoverageVoter(policySet, isApplicable, compiledPolicies, voterMetadata,
                priorityDecision, defaultDecision, errorHandling);
        return new VoterAndCoverage(voter, coverageVoter);
    }

    /**
     * Constructs the snapshot-driven coverage voter for a PRIORITY policy
     * set. Walks the policies sequentially per snapshot round, combines
     * each child vote via {@link PriorityBasedVoteCombiner}, and assembles
     * a {@link Coverage.PolicySetCoverage} from the per-policy results.
     * No early termination: every applicable child contributes.
     */
    private static CoverageVoter compileCoverageVoter(PolicySet policySet, CompiledExpression isApplicable,
            List<? extends CompiledDocument> compiledPolicies, VoterMetadata voterMetadata, Effect priorityDecision,
            DefaultDecision defaultDecision, ErrorHandling errorHandling) {
        val forExpressionLocation = policySet.forExpressionLocation();
        return new PriorityPolicySetCoverageVoter(isApplicable, forExpressionLocation, compiledPolicies, voterMetadata,
                priorityDecision, defaultDecision, errorHandling);
    }

    /**
     * Constructs the snapshot-driven coverage voter for a PRIORITY PDP.
     * Mirrors {@link #compileCoverageVoter} but at PDP level: no for-expression
     * gate, output wrapped in {@link Coverage.PdpCoverage}.
     *
     * @param compiledDocuments the compiled documents of the PDP
     * @param voterMetadata metadata for the combined vote
     * @param priorityDecision the strongest decision
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @return the coverage voter of the PDP
     */
    public static CoverageVoter compilePdpCoverageVoter(List<? extends CompiledDocument> compiledDocuments,
            VoterMetadata voterMetadata, Effect priorityDecision, DefaultDecision defaultDecision,
            ErrorHandling errorHandling) {
        return new PriorityPdpCoverageVoter(compiledDocuments, voterMetadata, priorityDecision, defaultDecision,
                errorHandling);
    }

    /**
     * Compiles the voter that combines the given documents by priority.
     *
     * @param compiledPolicies the documents to combine
     * @param voterMetadata metadata for the combined vote
     * @param priorityDecision the strongest decision
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @param ctx the compilation context
     * @return the compiled voter
     */
    public static Voter compileVoter(List<? extends CompiledDocument> compiledPolicies, VoterMetadata voterMetadata,
            Effect priorityDecision, DefaultDecision defaultDecision, ErrorHandling errorHandling,
            CompilationContext ctx) {

        val classified      = classifyPoliciesByEvaluationStrategy(compiledPolicies);
        val accumulatorVote = PriorityBasedVoteCombiner.combineMultipleVotes(classified.foldableVotes(),
                priorityDecision, voterMetadata);

        if (classified.purePolicies().isEmpty() && classified.streamPolicies().isEmpty()) {
            return accumulatorVote.finalizeCompleteVote(defaultDecision, errorHandling);
        }

        val index = IndexFactory.createIndex(classified.allIndexedPolicies(), ctx);

        if (classified.streamPolicies().isEmpty()) {
            return new PurePriorityVoter(accumulatorVote, index, priorityDecision, defaultDecision, errorHandling,
                    voterMetadata);
        }
        return new StreamPriorityVoter(accumulatorVote, index, priorityDecision, defaultDecision, errorHandling,
                voterMetadata);
    }

    record PurePriorityVoter(
            Vote accumulatorVote,
            PolicyIndex index,
            Effect priorityDecision,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling,
            VoterMetadata voterMetadata) implements PureVoter {
        @Override
        public Vote vote(EvaluationContext ctx) {
            val vote = combinePureVoters(accumulatorVote, index, priorityDecision, voterMetadata, ctx);
            return vote.finalizeCompleteVote(defaultDecision, errorHandling);
        }

        private static Vote combinePureVoters(Vote accumulatorVote, PolicyIndex index, Effect priorityDecision,
                VoterMetadata voterMetadata, EvaluationContext ctx) {
            val result = index.matchKleene(ctx);
            var vote   = accumulatorVote;
            for (val document : result.trueMatches()) {
                val  voter = document.voter();
                Vote newVote;
                if (voter instanceof Vote constantVote) {
                    newVote = constantVote;
                } else {
                    newVote = ((PureVoter) voter).vote(ctx);
                }
                vote = PriorityBasedVoteCombiner.combineVotes(vote, newVote, priorityDecision, voterMetadata);
            }
            // A pure-path candidate has no streaming section, so an applicability error is
            // terminal. The policy or set is INDETERMINATE.
            for (val errorMatch : result.errorMatches()) {
                val errorVote = Vote.error(errorMatch.error(), errorMatch.document().metadata());
                vote = PriorityBasedVoteCombiner.combineVotes(vote, errorVote, priorityDecision, voterMetadata);
            }
            return vote;
        }
    }

    /**
     * Stream voter for PRIORITY evaluation. Walks all matching policies
     * sequentially per snapshot round, combines via
     * {@link PriorityBasedVoteCombiner}. No early termination. Every
     * applicable child must vote so the highest priority can be
     * determined. Returns an incomplete result when any child voter has
     * unbound attribute dependencies in this snapshot.
     */
    record StreamPriorityVoter(
            Vote accumulatorVote,
            PolicyIndex index,
            Effect priorityDecision,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling,
            VoterMetadata voterMetadata) implements StreamVoter {

        @Override
        public VoteResult evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val result                = index.matchKleene(ctx);
            var combinedVote          = accumulatorVote;
            for (val document : result.trueMatches()) {
                val sub  = document.voter().evaluate(ctx);
                val vote = sub.vote();
                StreamOperator.mergeAttributeDependencies(attributeDependencies, sub.attributeDependencies());
                if (vote == null) {
                    return new VoteResult(null, attributeDependencies);
                }
                combinedVote = PriorityBasedVoteCombiner.combineVotes(combinedVote, vote, priorityDecision,
                        voterMetadata);
            }
            for (val errorMatch : result.errorMatches()) {
                val document = errorMatch.document();
                // A set has no streaming section to dominate a for-expression error, so an erroring
                // set is terminal INDETERMINATE.
                if (document instanceof CompiledPolicySet) {
                    combinedVote = PriorityBasedVoteCombiner.combineVotes(combinedVote,
                            Vote.error(errorMatch.error(), document.metadata()), priorityDecision, voterMetadata);
                    continue;
                }
                // The voter of the whole body abstains exactly when the streaming section is
                // FALSE, which dominates the pure error and yields NOT_APPLICABLE. Otherwise
                // the error stands and the policy is INDETERMINATE. It evaluates the pure
                // section once more and never the constraints, which cannot count for a
                // policy whose body is not TRUE.
                val sub  = document.applicabilityAndVote().evaluate(ctx);
                val vote = sub.vote();
                StreamOperator.mergeAttributeDependencies(attributeDependencies, sub.attributeDependencies());
                if (vote == null) {
                    return new VoteResult(null, attributeDependencies);
                }
                Vote contribution;
                if (vote.authorizationDecision().decision() == Decision.NOT_APPLICABLE) {
                    contribution = vote;
                } else {
                    contribution = Vote.error(errorMatch.error(), document.metadata());
                }
                combinedVote = PriorityBasedVoteCombiner.combineVotes(combinedVote, contribution, priorityDecision,
                        voterMetadata);
            }
            return new VoteResult(combinedVote.finalizeCompleteVote(defaultDecision, errorHandling),
                    attributeDependencies);
        }
    }

    /**
     * Snapshot-driven coverage voter for PRIORITY evaluation. Mirrors
     * {@link StreamPriorityVoter} but emits {@link VoteResultWithCoverage}:
     * walks policies sequentially per snapshot round, evaluates each via
     * {@code coverageVoter().evaluate(ctx)}, combines votes via
     * {@link PriorityBasedVoteCombiner}, and assembles a
     * {@link Coverage.PolicySetCoverage} from the per-policy results.
     * No early termination.
     * <p>
     * The for-expression / {@code isApplicable} gate is evaluated inline. Same
     * dispatch as the production voter.
     */
    record PriorityPolicySetCoverageVoter(
            CompiledExpression isApplicable,
            @Nullable SourceLocation forExpressionLocation,
            List<? extends CompiledDocument> policies,
            VoterMetadata voterMetadata,
            Effect priorityDecision,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling) implements CoverageVoter {

        @Override
        public List<? extends CompiledDocument> documents() {
            return policies;
        }

        @Override
        public List<Coverage.CoverageItem> coverageItems() {
            return policies.stream().flatMap(policy -> policy.coverageItems().stream()).toList();
        }

        @Override
        public VoteResultWithCoverage evaluate(EvaluationContext ctx) {
            final Value forExpressionMatch;
            switch (isApplicable) {
            case Value v        -> forExpressionMatch = v;
            case PureOperator p -> forExpressionMatch = p.evaluate(ctx);
            default             -> {
                val coverage = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(),
                        Coverage.FOR_EXPRESSION_NOT_EVALUATED, List.of());
                val vote     = Vote.error(Value.error(ERROR_UNEXPECTED_STREAM_IN_FOR_EXPRESSION), voterMetadata);
                return new VoteResultWithCoverage(new VoteResult(vote, new AttributeDependencies()), coverage);
            }
            }
            val forExpressionHit = forExpressionLocation == null ? Coverage.NO_FOR_EXPRESSION
                    : new Coverage.ForExpressionResult(forExpressionMatch, forExpressionLocation);
            if (forExpressionMatch instanceof ErrorValue err) {
                val coverage = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(), forExpressionHit,
                        List.of());
                return new VoteResultWithCoverage(
                        new VoteResult(Vote.error(err, voterMetadata), new AttributeDependencies()), coverage);
            }
            if (Value.FALSE.equals(forExpressionMatch)) {
                val coverage = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(), forExpressionHit,
                        List.of());
                return new VoteResultWithCoverage(
                        new VoteResult(Vote.abstain(voterMetadata), new AttributeDependencies()), coverage);
            }

            val attributeDependencies = new AttributeDependencies();
            val perPolicyCoverage     = new ArrayList<Coverage.DocumentCoverage>(policies.size());
            var combinedVote          = Vote.abstain(voterMetadata);
            for (val policy : policies) {
                val sub        = policy.coverageVoter().evaluate(ctx);
                val voteResult = sub.voteResult();
                StreamOperator.mergeAttributeDependencies(attributeDependencies, voteResult.attributeDependencies());
                val vote = voteResult.vote();
                if (vote == null) {
                    val partial = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(), forExpressionHit,
                            perPolicyCoverage);
                    return new VoteResultWithCoverage(new VoteResult(null, attributeDependencies), partial);
                }
                perPolicyCoverage.add(sub.coverage());
                combinedVote = PriorityBasedVoteCombiner.combineVotes(combinedVote, vote, priorityDecision,
                        voterMetadata);
            }
            val finalVote = combinedVote.finalizeCompleteVote(defaultDecision, errorHandling);
            val coverage  = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(), forExpressionHit,
                    perPolicyCoverage);
            return new VoteResultWithCoverage(new VoteResult(finalVote, attributeDependencies), coverage);
        }
    }

    /**
     * Snapshot-driven PDP-level coverage voter for PRIORITY combining.
     * Walks all compiled documents per snapshot round, calls each one's
     * {@link CompiledDocument#coverageVoter()}, combines votes via
     * {@link PriorityBasedVoteCombiner}, and assembles a
     * {@link Coverage.PdpCoverage} from the per-document results. No
     * for-expression gate (PDPs apply universally). No early termination: every
     * applicable child must vote to determine the highest priority.
     */
    record PriorityPdpCoverageVoter(
            List<? extends CompiledDocument> documents,
            VoterMetadata voterMetadata,
            Effect priorityDecision,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling) implements CoverageVoter {

        // A PDP is no document and has no coverage items of its own.
        @Override
        public List<? extends CompiledDocument> documents() {
            return documents;
        }

        @Override
        public List<Coverage.CoverageItem> coverageItems() {
            return List.of();
        }

        @Override
        public VoteResultWithCoverage evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val perDocumentCoverage   = new ArrayList<Coverage.DocumentCoverage>(documents.size());
            var combinedVote          = Vote.abstain(voterMetadata);
            for (val document : documents) {
                val sub        = document.coverageVoter().evaluate(ctx);
                val voteResult = sub.voteResult();
                StreamOperator.mergeAttributeDependencies(attributeDependencies, voteResult.attributeDependencies());
                val vote = voteResult.vote();
                if (vote == null) {
                    val partial = new Coverage.PdpCoverage(voterMetadata, perDocumentCoverage);
                    return new VoteResultWithCoverage(new VoteResult(null, attributeDependencies), partial);
                }
                perDocumentCoverage.add(sub.coverage());
                combinedVote = PriorityBasedVoteCombiner.combineVotes(combinedVote, vote, priorityDecision,
                        voterMetadata);
            }
            val finalVote = combinedVote.finalizeCompleteVote(defaultDecision, errorHandling);
            val coverage  = new Coverage.PdpCoverage(voterMetadata, perDocumentCoverage);
            return new VoteResultWithCoverage(new VoteResult(finalVote, attributeDependencies), coverage);
        }
    }
}
