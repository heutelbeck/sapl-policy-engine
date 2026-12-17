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

import static io.sapl.api.coverage.CoverageItemKind.CONDITION;
import static io.sapl.api.coverage.CoverageItemKind.POLICY;
import static io.sapl.api.coverage.CoverageItemKind.POLICY_SET;
import static io.sapl.api.coverage.CoverageResult.DENY;
import static io.sapl.api.coverage.CoverageResult.ERROR;
import static io.sapl.api.coverage.CoverageResult.FALSE;
import static io.sapl.api.coverage.CoverageResult.INDETERMINATE;
import static io.sapl.api.coverage.CoverageResult.NOT_APPLICABLE;
import static io.sapl.api.coverage.CoverageResult.PERMIT;
import static io.sapl.api.coverage.CoverageResult.TRUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.coverage.CoverageItemHits;
import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;

import lombok.val;

@DisplayName("Coverage item hits")
class CoverageItemHitsTests {

    private static final Set<CoverageResult> TRUE_AND_FALSE = Set.of(TRUE, FALSE);

    private static CoverageItemHits item(CoverageItemKind kind, Set<CoverageResult> required,
            List<CoverageResult> results) {
        var hits = CoverageItemHits.registered(kind, 3, 3, 4, 20, required);
        for (val result : results) {
            hits = hits.merge(CoverageItemHits.hit(kind, 3, 3, 4, 20, result));
        }
        return hits;
    }

    @Nested
    @DisplayName("Covering the branches")
    class Covering {

        static Stream<Arguments> coverageCases() {
            return Stream.of(arguments("condition never reached", CONDITION, TRUE_AND_FALSE, List.of(), 0, false),
                    arguments("condition only true", CONDITION, TRUE_AND_FALSE, List.of(TRUE, TRUE), 1, false),
                    arguments("condition true and false", CONDITION, TRUE_AND_FALSE, List.of(TRUE, FALSE), 2, true),
                    arguments("condition only with errors", CONDITION, TRUE_AND_FALSE, List.of(ERROR, ERROR), 0, false),
                    arguments("constant condition reached", CONDITION, Set.of(TRUE), List.of(TRUE), 1, true),
                    arguments("policy returned its effect and did not apply", POLICY, Set.of(PERMIT, NOT_APPLICABLE),
                            List.of(PERMIT, NOT_APPLICABLE), 2, true),
                    arguments("policy only failed", POLICY, Set.of(PERMIT, NOT_APPLICABLE), List.of(INDETERMINATE), 0,
                            false),
                    arguments("policy set returned one of two effects", POLICY_SET,
                            Set.of(PERMIT, DENY, NOT_APPLICABLE), List.of(PERMIT, NOT_APPLICABLE), 2, false),
                    arguments("not applicable after an error, not required", POLICY_SET, Set.of(PERMIT, DENY),
                            List.of(PERMIT, DENY, NOT_APPLICABLE), 2, true));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("coverageCases")
        @DisplayName("an item is covered when the tests took each branch, other results do not count")
        void whenResultsGivenThenCoveredBranchesCounted(String description, CoverageItemKind kind,
                Set<CoverageResult> required, List<CoverageResult> results, int covered, boolean fullyCovered) {
            val hits = item(kind, required, results);

            assertThat(hits).satisfies(h -> assertThat(h.coveredBranchCount()).isEqualTo(covered),
                    h -> assertThat(h.branchCount()).isEqualTo(required.size()),
                    h -> assertThat(h.isFullyCovered()).isEqualTo(fullyCovered));
        }
    }

    @Nested
    @DisplayName("Merging")
    class Merging {

        @Test
        @DisplayName("merging sums the hits of each result and keeps the branches")
        void whenMergedThenHitsSummedAndRequiredKept() {
            val hits = item(CONDITION, TRUE_AND_FALSE, List.of(TRUE, TRUE, ERROR))
                    .merge(item(CONDITION, Set.of(), List.of(TRUE, FALSE)));

            assertThat(hits).satisfies(h -> assertThat(h.hitCount(TRUE)).isEqualTo(3),
                    h -> assertThat(h.hitCount(FALSE)).isOne(), h -> assertThat(h.hitCount(ERROR)).isOne(),
                    h -> assertThat(h.hitCount(NOT_APPLICABLE)).isZero(),
                    h -> assertThat(h.branches()).isEqualTo(TRUE_AND_FALSE));
        }

        @Test
        @DisplayName("the hits of items of different kinds cannot be merged")
        void whenKindsDifferThenMergeFails() {
            val condition = item(CONDITION, TRUE_AND_FALSE, List.of(TRUE));
            val policy    = item(POLICY, Set.of(PERMIT), List.of(PERMIT));

            assertThatThrownBy(() -> condition.merge(policy)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("Returned effect")
    class ReturnedEffect {

        static Stream<Arguments> effectCases() {
            return Stream.of(arguments("never reached", List.of(), false),
                    arguments("only not applicable", List.of(NOT_APPLICABLE), false),
                    arguments("only failed", List.of(INDETERMINATE), false),
                    arguments("denied once", List.of(NOT_APPLICABLE, DENY), true));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("effectCases")
        @DisplayName("a document returned its effect when it gave PERMIT, DENY or SUSPEND")
        void whenResultsGivenThenReturnedEffectKnown(String description, List<CoverageResult> results,
                boolean returned) {
            assertThat(item(POLICY_SET, Set.of(PERMIT, DENY, NOT_APPLICABLE), results).returnedEffect())
                    .isEqualTo(returned);
        }
    }

    @Nested
    @DisplayName("Summary")
    class Summary {

        static Stream<Arguments> summaryCases() {
            return Stream.of(
                    arguments("branches with their counts", CONDITION, TRUE_AND_FALSE, List.of(TRUE, TRUE),
                            "Condition, 1 of 2 branches: true 2, false 0"),
                    arguments("errors after the branches", CONDITION, TRUE_AND_FALSE, List.of(ERROR, FALSE, ERROR),
                            "Condition, 1 of 2 branches: true 0, false 1, error 2"),
                    arguments("decisions of a policy set", POLICY_SET, Set.of(PERMIT, DENY, NOT_APPLICABLE),
                            List.of(INDETERMINATE, DENY),
                            "Policy set, 1 of 3 branches: PERMIT 0, DENY 1, NOT_APPLICABLE 0, INDETERMINATE 1"),
                    arguments("a constant condition with a single branch", CONDITION, Set.of(TRUE), List.of(),
                            "Condition, 0 of 1 branch: true 0"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("summaryCases")
        @DisplayName("the summary names the kind, the branches taken and the count of each branch and each other result")
        void whenSummarizedThenKindAndCountsShown(String description, CoverageItemKind kind,
                Set<CoverageResult> required, List<CoverageResult> results, String expected) {
            assertThat(item(kind, required, results).summary()).isEqualTo(expected);
        }
    }
}
