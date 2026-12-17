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

import static io.sapl.api.coverage.CoverageResult.FALSE;
import static io.sapl.api.coverage.CoverageResult.NOT_APPLICABLE;
import static io.sapl.api.coverage.CoverageResult.PERMIT;
import static io.sapl.api.coverage.CoverageResult.TRUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import lombok.val;

@DisplayName("Coverage metrics")
class CoverageMetricTests {

    /**
     * A policy whose enforced schema only accepted, with one condition true and
     * false and one only true, that permitted but never did not apply. A set
     * that never returned its effect, whose for-expression matched and did not
     * match, with a policy without conditions that permitted.
     */
    private static List<PolicyCoverageData> twoDocuments() {
        val policy = new PolicyCoverageData("policy", "", "policy");
        item(policy, CoverageItemKind.SCHEMA, 1, Set.of(TRUE, FALSE), TRUE);
        item(policy, CoverageItemKind.POLICY, 2, Set.of(PERMIT, NOT_APPLICABLE), PERMIT);
        item(policy, CoverageItemKind.CONDITION, 4, Set.of(TRUE, FALSE), TRUE, FALSE);
        item(policy, CoverageItemKind.CONDITION, 5, Set.of(TRUE, FALSE), TRUE);
        val set = new PolicyCoverageData("set", "", "set");
        item(set, CoverageItemKind.POLICY_SET, 1, Set.of(PERMIT), NOT_APPLICABLE);
        item(set, CoverageItemKind.FOR_EXPRESSION, 3, Set.of(TRUE, FALSE), TRUE, FALSE);
        item(set, CoverageItemKind.POLICY, 4, Set.of(PERMIT), PERMIT);
        return List.of(policy, set);
    }

    private static void item(PolicyCoverageData coverage, CoverageItemKind kind, int line, Set<CoverageResult> branches,
            CoverageResult... results) {
        coverage.registerItem(kind, line, line, 0, 10, branches);
        Arrays.stream(results).forEach(result -> coverage.recordHit(kind, line, line, 0, 10, result));
    }

    static Stream<Arguments> metricsOfTwoDocuments() {
        return Stream.of(arguments(CoverageMetric.DOCUMENT_HIT_RATIO, 50.0),
                arguments(CoverageMetric.OVERALL_COVERAGE_RATIO, 300.0 / 7),
                arguments(CoverageMetric.SCHEMA_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.CONDITION_COVERAGE_RATIO, 50.0),
                arguments(CoverageMetric.FOR_EXPRESSION_COVERAGE_RATIO, 100.0),
                arguments(CoverageMetric.POLICY_COVERAGE_RATIO, 50.0),
                arguments(CoverageMetric.POLICY_SET_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.BRANCH_COVERAGE_RATIO, 800.0 / 12));
    }

    @MethodSource("metricsOfTwoDocuments")
    @ParameterizedTest(name = "{0} is {1}")
    @DisplayName("each metric counts what the tests covered of its documents or coverage items")
    void whenTwoDocumentsAreCoveredThenEachMetricCountsItsShare(CoverageMetric metric, double expected) {
        assertThat(metric.ratioOf(twoDocuments())).isCloseTo(expected, within(0.001));
    }

    @EnumSource(CoverageMetric.class)
    @ParameterizedTest(name = "{0}")
    @DisplayName("a metric over no documents is fulfilled")
    void whenThereAreNoDocumentsThenTheMetricIsHundred(CoverageMetric metric) {
        assertThat(metric.ratioOf(List.of())).isEqualTo(100.0);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = CoverageMetric.class, mode = EXCLUDE, names = "DOCUMENT_HIT_RATIO")
    @DisplayName("a metric over coverage items is fulfilled when the documents have none of them")
    void whenTheDocumentsHaveNoCoverageItemsThenTheMetricIsHundred(CoverageMetric metric) {
        val documentWithoutItems = new PolicyCoverageData("empty", "", "policy");
        assertThat(metric.ratioOf(List.of(documentWithoutItems))).isEqualTo(100.0);
    }
}
