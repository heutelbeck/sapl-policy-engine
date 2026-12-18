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
package io.sapl.compiler.policy;

import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.model.*;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteResult;
import io.sapl.compiler.document.VoteResultWithCoverage;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.policy.PolicyCompiler.IndexedCompiledCondition;
import lombok.val;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.api.model.StreamOperator.mergeAttributeDependencies;

/**
 * Snapshot-driven coverage-instrumented evaluator for a single policy.
 * Walks the body conditions once per round in stratum order (constants, then
 * pure operators, then streams), accumulates attribute dependencies and per-condition
 * hits, and dispatches to the constraints voter when the body resolves to
 * {@link Value#TRUE}. The body is the Kleene strong three-valued AND of its
 * conditions: a {@link Value#FALSE} dominates and short-circuits regardless of
 * position, an {@link ErrorValue} is carried forward so a later FALSE can still
 * dominate, and only an all-TRUE body dispatches. Evaluating the always
 * resolvable constant and pure strata first lets such a FALSE dominate before
 * any stream is subscribed or awaited, matching production. Two implementations
 * select the body-walk strategy at compile time:
 * <ul>
 * <li>{@link Lazy} subscribes lazily, stopping at the first {@link Value#FALSE}
 * or incomplete child. Minimal subscription set. Convergence may take multiple
 * trigger-loop rounds when independent attribute dependencies are missing.</li>
 * <li>{@link Eager} walks every condition unconditionally to gather the full
 * subscription set, then resolves the body value. Larger subscription set.
 * Single-round convergence once the snapshot is sufficient.</li>
 * </ul>
 * Observable {@link VoteResultWithCoverage} is identical across both
 * variants. Only the per-pass subscription set differs.
 *
 * @since 4.1.0
 */
public interface CoverageVoter {

    VoteResultWithCoverage evaluate(EvaluationContext ctx);

    /**
     * The places of the document that a test run counts in its coverage,
     * whether they are evaluated or not, in the order they are written. Read
     * from what the voter holds for its evaluation.
     *
     * @return the coverage items of the document of this voter
     */
    List<Coverage.CoverageItem> coverageItems();

    /**
     * The documents this voter combines: the documents of a PDP, the policies
     * of a policy set. None for a policy.
     *
     * @return the combined documents
     */
    List<? extends CompiledDocument> documents();

    /**
     * The coverage items of a policy: its enforced schemas, its outcome and its
     * conditions, in the order they are written.
     */
    static List<Coverage.CoverageItem> policyItems(List<IndexedCompiledCondition> bodyConditions, Outcome outcome,
            SourceLocation location) {
        val items = new ArrayList<Coverage.CoverageItem>();
        for (val condition : bodyConditions) {
            if (condition.statementId() == SchemaValidatorCompiler.SCHEMA_STATEMENT_ID) {
                items.addAll(SchemaValidatorCompiler.schemaItems(condition.expression()));
            } else {
                items.add(new Coverage.ConditionItem(condition.location(), conditionResults(condition.expression())));
            }
        }
        val outcomeResults = Coverage.effectResults(outcome);
        if (!bodyConditions.isEmpty()) {
            outcomeResults.add(CoverageResult.NOT_APPLICABLE);
        }
        items.add(new Coverage.OutcomeItem(location, outcomeResults));
        return inWrittenOrder(items);
    }

    // A condition known when compiling has its value as its single result.
    private static Set<CoverageResult> conditionResults(CompiledExpression expression) {
        if (!(expression instanceof Value value)) {
            return Coverage.TRUE_AND_FALSE;
        }
        if (Value.TRUE.equals(value)) {
            return Set.of(CoverageResult.TRUE);
        }
        if (Value.FALSE.equals(value)) {
            return Set.of(CoverageResult.FALSE);
        }
        return Set.of();
    }

    /**
     * Orders coverage items by where they start in the document.
     *
     * @param items the items
     * @return the items in the order they are written
     */
    static List<Coverage.CoverageItem> inWrittenOrder(List<Coverage.CoverageItem> items) {
        return items.stream().sorted(Comparator.comparingInt(item -> item.location().start())).toList();
    }

    /**
     * The voter of a single policy. Its body conditions, the voter of its
     * constraints, its metadata and where it is written are fixed when the
     * policy compiles.
     */
    interface PolicyBodyVoter extends CoverageVoter {

        List<IndexedCompiledCondition> bodyConditions();

        Voter constraintsVoter();

        VoterMetadata metadata();

        SourceLocation location();

        /**
         * Body value resolved to {@link Value#TRUE}: dispatch to
         * {@code constraintsVoter}, merge its attribute dependencies, wrap as
         * {@link VoteResultWithCoverage}. Body value resolved to
         * {@link ErrorValue}: emit error vote with the accumulated body
         * coverage. Body value resolved to {@link Value#FALSE}: emit abstain
         * vote with the accumulated body coverage. The coverage holds where the
         * policy is written and the decision of its vote.
         *
         * @param bodyValue the value the body resolved to
         * @param attributeDependencies the attribute dependencies gathered so far
         * @param schemaHits the hits of the enforced schemas
         * @param hits the hits of the conditions
         * @param ctx the evaluation context
         * @return the vote with the coverage of the body
         */
        default VoteResultWithCoverage finishWithVote(Value bodyValue, AttributeDependencies attributeDependencies,
                List<Coverage.ConditionHit> schemaHits, List<Coverage.ConditionHit> hits, EvaluationContext ctx) {
            final Vote vote;
            if (bodyValue instanceof ErrorValue err) {
                vote = Vote.error(err, metadata());
            } else if (Value.FALSE.equals(bodyValue)) {
                vote = Vote.abstain(metadata());
            } else {
                val constraintsResult = constraintsVoter().evaluate(ctx);
                mergeAttributeDependencies(attributeDependencies, constraintsResult.attributeDependencies());
                vote = constraintsResult.vote();
            }
            val decision       = vote == null ? null : vote.authorizationDecision().decision();
            val policyCoverage = new Coverage.PolicyCoverage(metadata(), location(), decision,
                    new Coverage.BodyCoverage(schemaHits, hits, bodyConditions().size()));
            return new VoteResultWithCoverage(new VoteResult(vote, attributeDependencies), policyCoverage);
        }
    }

    /**
     * Records the hit of a condition. The enforced schemas are one condition of
     * the body, but each schema they evaluate is a hit of its own. Their value
     * for the body still comes from the compiled condition.
     */
    static void recordHit(IndexedCompiledCondition condition, Value value, EvaluationContext ctx,
            List<Coverage.ConditionHit> schemaHits, List<Coverage.ConditionHit> hits) {
        if (condition.statementId() == SchemaValidatorCompiler.SCHEMA_STATEMENT_ID
                && condition.expression() instanceof PureOperator schemas) {
            SchemaValidatorCompiler.recordSchemaHits(schemas, ctx, schemaHits);
        } else {
            hits.add(new Coverage.ConditionHit(value, condition.location(), condition.statementId()));
        }
    }

    /**
     * Orders the body conditions by stratum (constants, then pure operators,
     * then streams), preserving source order within each stratum. A constant
     * FALSE folds the body at compile time in production and a pure FALSE is
     * always resolvable, so walking the sync strata first lets such a FALSE
     * dominate and short-circuit before any stream is subscribed or awaited.
     *
     * @param conditions the body conditions in source order
     * @return the conditions reordered by stratum
     */
    static List<IndexedCompiledCondition> stratify(List<IndexedCompiledCondition> conditions) {
        val constants = new ArrayList<IndexedCompiledCondition>();
        val pures     = new ArrayList<IndexedCompiledCondition>();
        val streams   = new ArrayList<IndexedCompiledCondition>();
        for (val condition : conditions) {
            switch (condition.expression()) {
            case Value ignored          -> constants.add(condition);
            case PureOperator ignored   -> pures.add(condition);
            case StreamOperator ignored -> streams.add(condition);
            }
        }
        val ordered = new ArrayList<IndexedCompiledCondition>(conditions.size());
        ordered.addAll(constants);
        ordered.addAll(pures);
        ordered.addAll(streams);
        return ordered;
    }

    record Lazy(
            List<IndexedCompiledCondition> bodyConditions,
            Voter constraintsVoter,
            VoterMetadata metadata,
            SourceLocation location) implements PolicyBodyVoter {

        @Override
        public List<? extends CompiledDocument> documents() {
            return List.of();
        }

        @Override
        public List<Coverage.CoverageItem> coverageItems() {
            return policyItems(bodyConditions, metadata.outcome(), location);
        }

        public Lazy {
            bodyConditions = stratify(bodyConditions);
        }

        @Override
        public VoteResultWithCoverage evaluate(EvaluationContext ctx) {
            val   attributeDependencies = new AttributeDependencies();
            val   schemaHits            = new ArrayList<Coverage.ConditionHit>();
            val   hits                  = new ArrayList<Coverage.ConditionHit>(bodyConditions.size());
            val   totalConditions       = (long) bodyConditions.size();
            Value firstError            = null;

            for (val condition : bodyConditions) {
                if (!(evalChild(condition.expression(), ctx, attributeDependencies) instanceof Value raw)) {
                    val partial = new Coverage.PolicyCoverage(metadata, location, null,
                            new Coverage.BodyCoverage(schemaHits, hits, totalConditions));
                    return new VoteResultWithCoverage(new VoteResult(null, attributeDependencies), partial);
                }
                val v = StratifiedBooleanOperationCompiler.asBoolean(raw, condition.location());
                recordHit(condition, v, ctx, schemaHits, hits);
                if (Value.FALSE.equals(v)) {
                    return finishWithVote(Value.FALSE, attributeDependencies, schemaHits, hits, ctx);
                }
                if (v instanceof ErrorValue && firstError == null) {
                    firstError = v;
                }
            }
            val bodyValue = firstError != null ? firstError : Value.TRUE;
            return finishWithVote(bodyValue, attributeDependencies, schemaHits, hits, ctx);
        }
    }

    record Eager(
            List<IndexedCompiledCondition> bodyConditions,
            Voter constraintsVoter,
            VoterMetadata metadata,
            SourceLocation location) implements PolicyBodyVoter {

        @Override
        public List<? extends CompiledDocument> documents() {
            return List.of();
        }

        @Override
        public List<Coverage.CoverageItem> coverageItems() {
            return policyItems(bodyConditions, metadata.outcome(), location);
        }

        public Eager {
            bodyConditions = stratify(bodyConditions);
        }

        @Override
        public VoteResultWithCoverage evaluate(EvaluationContext ctx) {
            val   attributeDependencies = new AttributeDependencies();
            val   schemaHits            = new ArrayList<Coverage.ConditionHit>();
            val   hits                  = new ArrayList<Coverage.ConditionHit>(bodyConditions.size());
            val   totalConditions       = (long) bodyConditions.size();
            Value firstError            = null;

            // Constants and pures are synchronous and come first. A FALSE here decides the
            // body before any stream is gathered, so an unused stream is never subscribed.
            int firstStream = bodyConditions.size();
            for (int i = 0; i < bodyConditions.size(); i++) {
                val condition = bodyConditions.get(i);
                if (condition.expression() instanceof StreamOperator) {
                    firstStream = i;
                    break;
                }
                if (!(evalChild(condition.expression(), ctx, attributeDependencies) instanceof Value raw)) {
                    // Only a condition that reads attributes can be unbound, and those follow below.
                    continue;
                }
                val v = StratifiedBooleanOperationCompiler.asBoolean(raw, condition.location());
                recordHit(condition, v, ctx, schemaHits, hits);
                if (Value.FALSE.equals(v)) {
                    return finishWithVote(Value.FALSE, attributeDependencies, schemaHits, hits, ctx);
                }
                if (v instanceof ErrorValue && firstError == null) {
                    firstError = v;
                }
            }

            // Gather every stream attribute dependency up front, then resolve in order. Only FALSE
            // short circuits. A carried error still loses to a later FALSE.
            val streamValues = new ArrayList<StreamResult>(bodyConditions.size() - firstStream);
            for (int i = firstStream; i < bodyConditions.size(); i++) {
                streamValues.add(evalChild(bodyConditions.get(i).expression(), ctx, attributeDependencies));
            }
            for (int i = 0; i < streamValues.size(); i++) {
                if (!(streamValues.get(i) instanceof Value v)) {
                    val partial = new Coverage.PolicyCoverage(metadata, location, null,
                            new Coverage.BodyCoverage(schemaHits, hits, totalConditions));
                    return new VoteResultWithCoverage(new VoteResult(null, attributeDependencies), partial);
                }
                val condition = bodyConditions.get(firstStream + i);
                val coerced   = StratifiedBooleanOperationCompiler.asBoolean(v, condition.location());
                hits.add(new Coverage.ConditionHit(coerced, condition.location(), condition.statementId()));
                if (Value.FALSE.equals(coerced)) {
                    return finishWithVote(Value.FALSE, attributeDependencies, schemaHits, hits, ctx);
                }
                if (coerced instanceof ErrorValue && firstError == null) {
                    firstError = coerced;
                }
            }
            val bodyValue = firstError != null ? firstError : Value.TRUE;
            return finishWithVote(bodyValue, attributeDependencies, schemaHits, hits, ctx);
        }
    }

}
