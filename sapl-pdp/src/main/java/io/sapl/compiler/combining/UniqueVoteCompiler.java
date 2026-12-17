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
import io.sapl.ast.PolicySet;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.*;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.index.IndexFactory;
import io.sapl.compiler.index.PolicyIndex;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.policy.CoverageVoter;
import io.sapl.compiler.policyset.CompiledPolicySet;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static io.sapl.compiler.combining.CombiningUtils.classifyPoliciesByEvaluationStrategy;
import static io.sapl.compiler.policyset.PolicySetUtil.ERROR_UNEXPECTED_STREAM_IN_FOR_EXPRESSION;

/**
 * Compiles policy sets using the unique (only-one-applicable) combining
 * algorithm.
 * <p>
 * The unique algorithm requires exactly one policy to be applicable:
 * <ul>
 * <li><b>Zero applicable:</b> Returns NOT_APPLICABLE (or default decision)</li>
 * <li><b>One applicable:</b> Returns that policy's decision</li>
 * <li><b>Multiple applicable:</b> Returns INDETERMINATE (configuration
 * error)</li>
 * </ul>
 * <p>
 * Stream evaluation walks all matching policies sequentially per
 * snapshot round, combining each child vote via
 * {@link UniqueVoteCombiner}.
 * <p>
 * A policy set combines the votes of all its policies. The level above reads
 * the outcome of an INDETERMINATE set vote, and the outcome is exact only if
 * every policy has voted. A PDP holds far more documents than a set holds
 * policies and nothing reads its outcome. It stops as soon as its result is
 * INDETERMINATE and no further vote can change that.
 */
@UtilityClass
public class UniqueVoteCompiler {

    /**
     * Compiles the voter and the coverage voter of a policy set that combines
     * its policies by uniqueness.
     *
     * @param policySet the policy set
     * @param compiledPolicies the compiled policies of the set
     * @param isApplicable the compiled for-expression of the set
     * @param voterMetadata metadata for the combined vote
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @param ctx the compilation context
     * @return the voter and the coverage voter of the policy set
     */
    public static VoterAndCoverage compilePolicySet(PolicySet policySet,
            List<? extends CompiledDocument> compiledPolicies, CompiledExpression isApplicable,
            VoterMetadata voterMetadata, DefaultDecision defaultDecision, ErrorHandling errorHandling,
            CompilationContext ctx) {
        val voter         = compileVoter(compiledPolicies, voterMetadata, defaultDecision, errorHandling, false, ctx);
        val coverageVoter = compileCoverageVoter(policySet, isApplicable, compiledPolicies, voterMetadata,
                defaultDecision, errorHandling);
        return new VoterAndCoverage(voter, coverageVoter);
    }

    /**
     * Constructs the snapshot-driven coverage voter for a UNIQUE policy
     * set. Walks the policies sequentially per snapshot round, combines
     * each child vote via {@link UniqueVoteCombiner}, and assembles a
     * {@link Coverage.PolicySetCoverage} from the per-policy results.
     * Every policy votes.
     */
    private static CoverageVoter compileCoverageVoter(PolicySet policySet, CompiledExpression isApplicable,
            List<? extends CompiledDocument> compiledPolicies, VoterMetadata voterMetadata,
            DefaultDecision defaultDecision, ErrorHandling errorHandling) {
        val forExpressionLocation = policySet.forExpressionLocation();
        return new UniquePolicySetCoverageVoter(isApplicable, forExpressionLocation, compiledPolicies, voterMetadata,
                defaultDecision, errorHandling);
    }

    /**
     * Constructs the snapshot-driven coverage voter for a UNIQUE PDP.
     * Mirrors {@link #compileCoverageVoter} but at PDP level: no for-expression
     * gate, output wrapped in {@link Coverage.PdpCoverage}.
     *
     * @param compiledDocuments the compiled documents of the PDP
     * @param voterMetadata metadata for the combined vote
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @return the coverage voter of the PDP
     */
    public static CoverageVoter compilePdpCoverageVoter(List<? extends CompiledDocument> compiledDocuments,
            VoterMetadata voterMetadata, DefaultDecision defaultDecision, ErrorHandling errorHandling) {
        return new UniquePdpCoverageVoter(compiledDocuments, voterMetadata, defaultDecision, errorHandling);
    }

    /**
     * Compiles the voter that combines the given documents by uniqueness.
     *
     * @param compiledPolicies the documents to combine
     * @param voterMetadata metadata for the combined vote
     * @param defaultDecision the default decision of the algorithm
     * @param errorHandling the error handling of the algorithm
     * @param allowShortCircuitOnIndeterminate true to stop as soon as the result
     * is INDETERMINATE and no further vote can change that. Only for a voter
     * whose outcome nothing reads, that is the PDP. A policy set passes false.
     * @param ctx the compilation context
     * @return the compiled voter
     */
    public static Voter compileVoter(List<? extends CompiledDocument> compiledPolicies, VoterMetadata voterMetadata,
            DefaultDecision defaultDecision, ErrorHandling errorHandling, boolean allowShortCircuitOnIndeterminate,
            CompilationContext ctx) {

        val classified      = classifyPoliciesByEvaluationStrategy(compiledPolicies);
        var accumulatorVote = UniqueVoteCombiner.combineMultipleVotes(classified.foldableVotes(), voterMetadata);

        if (classified.purePolicies().isEmpty() && classified.streamPolicies().isEmpty()) {
            return accumulatorVote.finalizeCompleteUniqueVote(defaultDecision, errorHandling);
        }

        val index = IndexFactory.createIndex(classified.allIndexedPolicies(), ctx);

        if (classified.streamPolicies().isEmpty()) {
            return new PureUniqueVoter(accumulatorVote, index, defaultDecision, errorHandling, voterMetadata,
                    allowShortCircuitOnIndeterminate);
        }
        return new StreamUniqueVoter(accumulatorVote, index, defaultDecision, errorHandling, voterMetadata,
                allowShortCircuitOnIndeterminate);
    }

    /**
     * Tells whether a voter that may stop early can stop at this vote.
     * <p>
     * A single failed vote can still become the default decision, if no further
     * voter is applicable (see {@link UniqueVoteCombiner#indeterminateIsFinal(Vote)}).
     * Without a default decision nothing can replace it, so every INDETERMINATE
     * result is final.
     */
    private static boolean indeterminateIsFinal(Vote vote, DefaultDecision defaultDecision) {
        if (vote.authorizationDecision().decision() != Decision.INDETERMINATE) {
            return false;
        }
        return defaultDecision == DefaultDecision.ABSTAIN || UniqueVoteCombiner.indeterminateIsFinal(vote);
    }

    record PureUniqueVoter(
            Vote accumulatorVote,
            PolicyIndex index,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling,
            VoterMetadata voterMetadata,
            boolean allowShortCircuitOnIndeterminate) implements PureVoter {
        @Override
        public Vote vote(EvaluationContext ctx) {
            // A stop is safe for the finalization. An INDETERMINATE that is final never
            // gets the default decision, so the votes that were not asked cannot matter.
            val vote = allowShortCircuitOnIndeterminate
                    ? combineMatchedVotersWhileOpen(accumulatorVote, index, defaultDecision, voterMetadata, ctx)
                    : combineAllMatchedVoters(accumulatorVote, index, voterMetadata, ctx);
            return vote.finalizeCompleteUniqueVote(defaultDecision, errorHandling);
        }

        private static Vote combineMatchedVotersWhileOpen(Vote accumulatorVote, PolicyIndex index,
                DefaultDecision defaultDecision, VoterMetadata voterMetadata, EvaluationContext ctx) {
            val holder = new Vote[] { accumulatorVote };
            index.matchKleeneWhile(ctx, stepResult -> {
                for (val errorMatch : stepResult.errorMatches()) {
                    // A pure-path candidate has no streaming section, so an applicability
                    // error is terminal and the policy is INDETERMINATE.
                    holder[0] = UniqueVoteCombiner.combineVotes(holder[0],
                            Vote.error(errorMatch.error(), errorMatch.document().metadata()), voterMetadata);
                }
                for (val document : stepResult.trueMatches()) {
                    val  voter = document.voter();
                    Vote newVote;
                    if (voter instanceof Vote constantVote) {
                        newVote = constantVote;
                    } else {
                        newVote = ((PureVoter) voter).vote(ctx);
                    }
                    holder[0] = UniqueVoteCombiner.combineVotes(holder[0], newVote, voterMetadata);
                }
                return !indeterminateIsFinal(holder[0], defaultDecision);
            });
            return holder[0];
        }

        private static Vote combineAllMatchedVoters(Vote accumulatorVote, PolicyIndex index,
                VoterMetadata voterMetadata, EvaluationContext ctx) {
            val result = index.matchKleene(ctx);
            var vote   = accumulatorVote;
            for (val errorMatch : result.errorMatches()) {
                // A pure-path candidate has no streaming section, so an applicability
                // error is terminal and the policy is INDETERMINATE.
                vote = UniqueVoteCombiner.combineVotes(vote,
                        Vote.error(errorMatch.error(), errorMatch.document().metadata()), voterMetadata);
            }
            for (val document : result.trueMatches()) {
                val  voter = document.voter();
                Vote newVote;
                if (voter instanceof Vote constantVote) {
                    newVote = constantVote;
                } else {
                    newVote = ((PureVoter) voter).vote(ctx);
                }
                vote = UniqueVoteCombiner.combineVotes(vote, newVote, voterMetadata);
            }
            return vote;
        }
    }

    /**
     * Stream voter for UNIQUE evaluation. Walks all matching policies
     * sequentially per snapshot round, combines via
     * {@link UniqueVoteCombiner}. A voter that may stop early stops as soon
     * as its INDETERMINATE result is final. Returns an incomplete result when
     * any child voter has unbound attribute dependencies in this snapshot.
     */
    record StreamUniqueVoter(
            Vote accumulatorVote,
            PolicyIndex index,
            DefaultDecision defaultDecision,
            ErrorHandling errorHandling,
            VoterMetadata voterMetadata,
            boolean allowShortCircuitOnIndeterminate) implements StreamVoter {

        @Override
        public VoteResult evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val result                = index.matchKleene(ctx);
            var combinedVote          = accumulatorVote;
            for (val errorMatch : result.errorMatches()) {
                val document = errorMatch.document();
                // A set has no streaming section to dominate a for-expression error, so an erroring
                // set is terminal INDETERMINATE.
                if (document instanceof CompiledPolicySet) {
                    combinedVote = UniqueVoteCombiner.combineVotes(combinedVote,
                            Vote.error(errorMatch.error(), document.metadata()), voterMetadata);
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
                combinedVote = UniqueVoteCombiner.combineVotes(combinedVote, contribution, voterMetadata);
            }
            for (val document : result.trueMatches()) {
                val sub  = document.voter().evaluate(ctx);
                val vote = sub.vote();
                StreamOperator.mergeAttributeDependencies(attributeDependencies, sub.attributeDependencies());
                if (vote == null) {
                    return new VoteResult(null, attributeDependencies);
                }
                combinedVote = UniqueVoteCombiner.combineVotes(combinedVote, vote, voterMetadata);
                if (allowShortCircuitOnIndeterminate && indeterminateIsFinal(combinedVote, defaultDecision)) {
                    break;
                }
            }
            return new VoteResult(combinedVote.finalizeCompleteUniqueVote(defaultDecision, errorHandling),
                    attributeDependencies);
        }
    }

    /**
     * Snapshot-driven coverage voter for UNIQUE evaluation. Mirrors
     * {@link StreamUniqueVoter} but emits {@link VoteResultWithCoverage}:
     * walks policies sequentially per snapshot round, evaluates each via
     * {@code coverageVoter().evaluate(ctx)}, combines votes via
     * {@link UniqueVoteCombiner}, and assembles a
     * {@link Coverage.PolicySetCoverage} from the per-policy results. Every
     * policy votes, as in the production voter of a policy set.
     * <p>
     * The for-expression / {@code isApplicable} gate is evaluated inline. Same
     * dispatch as the production voter.
     */
    record UniquePolicySetCoverageVoter(
            CompiledExpression isApplicable,
            @Nullable SourceLocation forExpressionLocation,
            List<? extends CompiledDocument> policies,
            VoterMetadata voterMetadata,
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
                combinedVote = UniqueVoteCombiner.combineVotes(combinedVote, vote, voterMetadata);
            }
            val finalVote = combinedVote.finalizeCompleteUniqueVote(defaultDecision, errorHandling);
            val coverage  = new Coverage.PolicySetCoverage(voterMetadata, null, null, List.of(), forExpressionHit,
                    perPolicyCoverage);
            return new VoteResultWithCoverage(new VoteResult(finalVote, attributeDependencies), coverage);
        }
    }

    /**
     * Snapshot-driven PDP-level coverage voter for UNIQUE combining.
     * Walks all compiled documents per snapshot round, calls each one's
     * {@link CompiledDocument#coverageVoter()}, combines votes via
     * {@link UniqueVoteCombiner}, and assembles a
     * {@link Coverage.PdpCoverage} from the per-document results. Stops as
     * soon as its INDETERMINATE result is final, as the production voter of
     * the PDP does. No for-expression gate.
     */
    record UniquePdpCoverageVoter(
            List<? extends CompiledDocument> documents,
            VoterMetadata voterMetadata,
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
                combinedVote = UniqueVoteCombiner.combineVotes(combinedVote, vote, voterMetadata);
                if (indeterminateIsFinal(combinedVote, defaultDecision)) {
                    break;
                }
            }
            val finalVote = combinedVote.finalizeCompleteUniqueVote(defaultDecision, errorHandling);
            val coverage  = new Coverage.PdpCoverage(voterMetadata, perDocumentCoverage);
            return new VoteResultWithCoverage(new VoteResult(finalVote, attributeDependencies), coverage);
        }
    }
}
