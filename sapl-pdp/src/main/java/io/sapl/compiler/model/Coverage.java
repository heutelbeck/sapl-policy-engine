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

import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.ast.VoterMetadata;
import lombok.NonNull;
import lombok.val;

import java.util.ArrayList;
import java.util.List;

public record Coverage(List<DocumentCoverage> coverage) {

    public static final ForExpressionHit FOR_EXPRESSION_NOT_EVALUATED = new Coverage.ForExpressionNotEvaluated();
    public static final ForExpressionHit NO_FOR_EXPRESSION = new Coverage.NoForExpression();

    public sealed interface DocumentCoverage permits PolicyCoverage, PolicySetCoverage, PdpCoverage {
        VoterMetadata voter();
    }

    public record PolicyCoverage(VoterMetadata voter, BodyCoverage bodyCoverage) implements DocumentCoverage {}

    /**
     * Coverage of a policy set.
     *
     * @param voter the policy set
     * @param schemaHits a hit for each enforced schema of the set that was
     * evaluated, in the order of evaluation
     * @param forExpressionHit the hit of the for-expression
     * @param policyCoverages the coverage of the policies the set evaluated
     */
    public record PolicySetCoverage(
            @NonNull VoterMetadata voter,
            @NonNull List<ConditionHit> schemaHits,
            @NonNull ForExpressionHit forExpressionHit,
            @NonNull List<DocumentCoverage> policyCoverages) implements DocumentCoverage {
        public PolicySetCoverage with(DocumentCoverage newCoverage) {
            val aggregatedPolicyCoverage = new ArrayList<>(policyCoverages);
            aggregatedPolicyCoverage.add(newCoverage);
            return new PolicySetCoverage(voter, schemaHits, forExpressionHit, aggregatedPolicyCoverage);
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

    public record ConditionHit(Value result, SourceLocation location, long statementId) {}
}
