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
package io.sapl.test.coverage;

import static io.sapl.api.coverage.CoverageResult.NOT_APPLICABLE;
import static io.sapl.api.coverage.CoverageResult.PERMIT;

import java.util.Set;

import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.compiler.model.Coverage;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Records the hits of coverage items as a test run of a permitting document
 * gives them, each item registered with its branches.
 */
@UtilityClass
public class CoverageItemFixtures {

    /**
     * A condition that has to be true and false gave a result.
     */
    public static void conditionHit(PolicyCoverageData coverage, int startLine, int endLine, int startChar, int endChar,
            boolean result) {
        expressionHit(CoverageItemKind.CONDITION, coverage, startLine, endLine, startChar, endChar, result);
    }

    /**
     * The for-expression of a set in the first line gave a result.
     */
    public static void forExpressionHit(PolicyCoverageData coverage, boolean result) {
        expressionHit(CoverageItemKind.FOR_EXPRESSION, coverage, 1, 1, 4, 30, result);
    }

    /**
     * A permitting policy returned its effect or did not apply. A policy
     * without conditions has to permit only.
     */
    public static void policyOutcome(PolicyCoverageData coverage, int line, int startChar, boolean effectReturned,
            boolean hasConditions) {
        val required = hasConditions ? Set.of(PERMIT, NOT_APPLICABLE) : Set.of(PERMIT);
        outcome(CoverageItemKind.POLICY, coverage, line, startChar, required, effectReturned);
    }

    /**
     * A permitting policy set that always applies returned its effect or
     * abstained.
     */
    public static void policySetOutcome(PolicyCoverageData coverage, int line, int startChar, boolean effectReturned) {
        outcome(CoverageItemKind.POLICY_SET, coverage, line, startChar, Set.of(PERMIT), effectReturned);
    }

    private static void expressionHit(CoverageItemKind kind, PolicyCoverageData coverage, int startLine, int endLine,
            int startChar, int endChar, boolean result) {
        coverage.registerItem(kind, startLine, endLine, startChar, endChar, Coverage.TRUE_AND_FALSE);
        coverage.recordHit(kind, startLine, endLine, startChar, endChar, CoverageResult.of(result));
    }

    private static void outcome(CoverageItemKind kind, PolicyCoverageData coverage, int line, int startChar,
            Set<CoverageResult> required, boolean effectReturned) {
        coverage.registerItem(kind, line, line, startChar, startChar, required);
        coverage.recordHit(kind, line, line, startChar, startChar, effectReturned ? PERMIT : NOT_APPLICABLE);
    }
}
