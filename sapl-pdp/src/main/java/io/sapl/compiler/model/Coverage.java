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
package io.sapl.compiler.model;

import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Effect;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import lombok.NonNull;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public record Coverage(List<DocumentCoverage> coverage) {

    public static final ForExpressionHit FOR_EXPRESSION_NOT_EVALUATED = new Coverage.ForExpressionNotEvaluated();
    public static final ForExpressionHit NO_FOR_EXPRESSION = new Coverage.NoForExpression();

    public sealed interface DocumentCoverage permits PolicyCoverage, PolicySetCoverage, PdpCoverage {
        VoterMetadata voter();
    }

    /**
     * Coverage of a policy.
     *
     * @param voter the policy
     * @param location where the policy is written
     * @param decision the decision of the vote of the policy, null while the
     * vote waits for attributes
     * @param bodyCoverage what was covered of its body
     */
    public record PolicyCoverage(
            VoterMetadata voter,
            SourceLocation location,
            @Nullable Decision decision,
            BodyCoverage bodyCoverage) implements DocumentCoverage {}

    /**
     * Coverage of a policy set.
     *
     * @param voter the policy set
     * @param location where the policy set is written
     * @param decision the decision of the vote of the policy set, null while
     * the vote waits for attributes
     * @param schemaHits a hit for each enforced schema of the set that was
     * evaluated, in the order of evaluation
     * @param forExpressionHit the hit of the for-expression
     * @param policyCoverages the coverage of the policies the set evaluated
     */
    public record PolicySetCoverage(
            @NonNull VoterMetadata voter,
            @Nullable SourceLocation location,
            @Nullable Decision decision,
            @NonNull List<ConditionHit> schemaHits,
            @NonNull ForExpressionHit forExpressionHit,
            @NonNull List<DocumentCoverage> policyCoverages) implements DocumentCoverage {

        public PolicySetCoverage with(DocumentCoverage newCoverage) {
            val aggregatedPolicyCoverage = new ArrayList<>(policyCoverages);
            aggregatedPolicyCoverage.add(newCoverage);
            return new PolicySetCoverage(voter, location, decision, schemaHits, forExpressionHit,
                    aggregatedPolicyCoverage);
        }
    }

    /**
     * PDP-level coverage: a top-level voter combining several documents
     * (policies and policy sets). Has no for-expression gate (the PDP applies to
     * every authorization subscription), so unlike
     * {@link PolicySetCoverage} it carries no {@link ForExpressionHit}.
     */
    public record PdpCoverage(@NonNull VoterMetadata voter, @NonNull List<DocumentCoverage> documentCoverages)
            implements DocumentCoverage {
        public PdpCoverage with(DocumentCoverage newCoverage) {
            val aggregated = new ArrayList<>(documentCoverages);
            aggregated.add(newCoverage);
            return new PdpCoverage(voter, aggregated);
        }
    }

    /**
     * Coverage of the body of a policy.
     *
     * @param schemaHits a hit for each enforced schema of the policy that was
     * evaluated, in the order of evaluation
     * @param hits a hit for each other condition that was evaluated
     * @param numberOfConditions the number of conditions of the body, the
     * enforced schemas counting as one
     */
    public record BodyCoverage(List<ConditionHit> schemaHits, List<ConditionHit> hits, long numberOfConditions) {
        public BodyCoverage with(ConditionHit newHit) {
            val merged = new ArrayList<ConditionHit>(hits.size() + 1);
            merged.addAll(hits);
            merged.add(newHit);
            return new BodyCoverage(schemaHits, merged, numberOfConditions);
        }
    }

    public sealed interface ForExpressionHit permits NoForExpression, ForExpressionNotEvaluated, ForExpressionResult {
    }

    public record ForExpressionNotEvaluated() implements ForExpressionHit {}

    public record NoForExpression() implements ForExpressionHit {}

    public record ForExpressionResult(Value match, SourceLocation location) implements ForExpressionHit {}

    /**
     * A place in a document that the coverage of a test run counts, whether it
     * was evaluated or not. A document lists them in the order they are
     * written.
     */
    public sealed interface CoverageItem
            permits SchemaItem, ConditionItem, ForExpressionItem, OutcomeItem, PolicySetOutcomeItem {
        SourceLocation location();

        /**
         * @return the branches of the item, the results a test run has to see
         * for the item to be covered
         */
        Set<CoverageResult> branches();
    }

    /**
     * The results of an expression that can be true or false.
     */
    public static final Set<CoverageResult> TRUE_AND_FALSE = Set.of(CoverageResult.TRUE, CoverageResult.FALSE);

    /**
     * An enforced schema. It has to accept and to refuse.
     *
     * @param location where the schema is written
     */
    public record SchemaItem(SourceLocation location) implements CoverageItem {
        @Override
        public Set<CoverageResult> branches() {
            return TRUE_AND_FALSE;
        }
    }

    /**
     * A condition of the body of a policy.
     *
     * @param location where the condition is written
     * @param branches true and false, or the single value of a condition
     * known when compiling
     */
    public record ConditionItem(SourceLocation location, Set<CoverageResult> branches) implements CoverageItem {}

    /**
     * The for-expression of a policy set. It has to be true and false.
     *
     * @param location where the for-expression is written
     */
    public record ForExpressionItem(SourceLocation location) implements CoverageItem {
        @Override
        public Set<CoverageResult> branches() {
            return TRUE_AND_FALSE;
        }
    }

    /**
     * The outcome of a policy.
     *
     * @param location where the policy starts
     * @param branches the effect of the policy, and not applicable if
     * its body has conditions or enforced schemas
     */
    public record OutcomeItem(SourceLocation location, Set<CoverageResult> branches) implements CoverageItem {}

    /**
     * The outcome of a policy set itself, apart from the outcomes of its
     * policies.
     *
     * @param location where the set starts
     * @param branches the effects of the policies and of the default
     * decision of the set, and not applicable if the set can be not applicable
     * without an error
     */
    public record PolicySetOutcomeItem(SourceLocation location, Set<CoverageResult> branches) implements CoverageItem {}

    /**
     * The effects of an outcome as coverage results.
     *
     * @param outcome the outcome of a document
     * @return the results of the effects the outcome carries
     */
    public static Set<CoverageResult> effectResults(Outcome outcome) {
        val results = EnumSet.noneOf(CoverageResult.class);
        for (val effect : Effect.values()) {
            if (outcome.contains(effect)) {
                results.add(CoverageResult.of(effect.decision()));
            }
        }
        return results;
    }

    public record ConditionHit(Value result, SourceLocation location, long statementId) {}
}
