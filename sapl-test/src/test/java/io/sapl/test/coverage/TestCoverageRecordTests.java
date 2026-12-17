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

import static io.sapl.test.coverage.CoverageItemFixtures.conditionHit;
import static io.sapl.test.coverage.CoverageItemFixtures.policyOutcome;
import static io.sapl.test.coverage.CoverageItemFixtures.policySetOutcome;
import io.sapl.api.coverage.PolicyCoverageData;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.pdp.Decision;
import lombok.val;

import java.util.List;

@DisplayName("TestCoverageRecord tests")
class TestCoverageRecordTests {

    @Test
    @DisplayName("initializes with provided test identifier")
    void whenCreatedWithIdentifier_thenHasIdentifier() {
        val coverageRecord = new TestCoverageRecord("ritual-summoning-test");

        assertThat(coverageRecord.getTestIdentifier()).isEqualTo("ritual-summoning-test");
        assertThat(coverageRecord.getTimestamp()).isNotNull();
        assertThat(coverageRecord.getEvaluationCount()).isZero();
        assertThat(coverageRecord.getErrorCount()).isZero();
        assertThat(coverageRecord.getPolicyCount()).isZero();
    }

    @Test
    @DisplayName("uses default identifier when null provided")
    void whenCreatedWithNull_thenUsesDefault() {
        val coverageRecord = new TestCoverageRecord(null);

        assertThat(coverageRecord.getTestIdentifier()).isEqualTo("unnamed-test");
    }

    @Test
    @DisplayName("records decision and increments evaluation count")
    void whenRecordDecision_thenCountsIncremented() {
        val coverageRecord = new TestCoverageRecord("test");

        coverageRecord.recordDecision(Decision.PERMIT);
        coverageRecord.recordDecision(Decision.PERMIT);
        coverageRecord.recordDecision(Decision.DENY);

        assertThat(coverageRecord.getEvaluationCount()).isEqualTo(3);
        assertThat(coverageRecord.getDecisionCount(Decision.PERMIT)).isEqualTo(2);
        assertThat(coverageRecord.getDecisionCount(Decision.DENY)).isOne();
        assertThat(coverageRecord.getDecisionCount(Decision.INDETERMINATE)).isZero();
        assertThat(coverageRecord.getDecisionCount(Decision.NOT_APPLICABLE)).isZero();
    }

    @Test
    @DisplayName("records errors separately from evaluations")
    void whenRecordError_thenErrorCountIncremented() {
        val coverageRecord = new TestCoverageRecord("test");

        coverageRecord.recordError();
        coverageRecord.recordError();

        assertThat(coverageRecord.getErrorCount()).isEqualTo(2);
        assertThat(coverageRecord.getEvaluationCount()).isZero();
    }

    @Test
    @DisplayName("adds and merges policy coverage data")
    void whenAddPolicyCoverage_thenMergedByName() {
        val coverageRecord = new TestCoverageRecord("test");

        val coverage1 = new PolicyCoverageData("necronomicon-policy", "", "policy");
        policyOutcome(coverage1, 1, 0, true, false);

        val coverage2 = new PolicyCoverageData("necronomicon-policy", "", "policy");
        policyOutcome(coverage2, 1, 0, false, false);

        val coverage3 = new PolicyCoverageData("dagon-policy", "", "policy");
        policyOutcome(coverage3, 1, 0, true, false);

        coverageRecord.addPolicyCoverage(coverage1);
        coverageRecord.addPolicyCoverage(coverage2);
        coverageRecord.addPolicyCoverage(coverage3);

        assertThat(coverageRecord.getPolicyCount()).isEqualTo(2);
        assertThat(coverageRecord.getMatchedPolicyCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("returns policy coverage as immutable list")
    void whenGetPolicyCoverageList_thenReturnsImmutableCopy() {
        val coverageRecord = new TestCoverageRecord("test");

        val coverage = new PolicyCoverageData("cthulhu-policy", "", "policy");
        coverageRecord.addPolicyCoverage(coverage);

        val list = coverageRecord.getPolicyCoverageList();

        assertThat(list).hasSize(1);
        assertThat(list.getFirst().getDocumentName()).isEqualTo("cthulhu-policy");
    }

    @Test
    @DisplayName("counts a policy and a set as matched when it returned its own effect")
    void whenPoliciesAndSetsAreHitOrMissedThenEachDocumentIsCountedByItsOwnHit() {
        val coverageRecord = new TestCoverageRecord("test");

        val activatedPolicy = new PolicyCoverageData("activated-policy", "", "policy");
        policyOutcome(activatedPolicy, 2, 0, true, true);
        val abstainingPolicy = new PolicyCoverageData("abstaining-policy", "", "policy");
        policyOutcome(abstainingPolicy, 2, 0, false, true);
        val returningSet = new PolicyCoverageData("returning-set", "", "set");
        policySetOutcome(returningSet, 1, 0, true);
        val matchedButAbstainingSet = new PolicyCoverageData("matched-but-abstaining-set", "", "set");
        policySetOutcome(matchedButAbstainingSet, 1, 0, false);
        for (val coverage : List.of(activatedPolicy, abstainingPolicy, returningSet, matchedButAbstainingSet)) {
            coverageRecord.addPolicyCoverage(coverage);
        }
        val aggregated = new AggregatedCoverageData();
        aggregated.merge(coverageRecord);

        assertThat(List.of(coverageRecord.getPolicyCount(), coverageRecord.getMatchedPolicyCount(),
                aggregated.getMatchedPolicyCount())).containsExactly(4, 2, 2);
    }

    @Test
    @DisplayName("calculates the branch coverage ratio across all policies")
    void whenMultiplePoliciesWithBranches_thenCalculatesOverallCoverage() {
        val coverageRecord = new TestCoverageRecord("test");

        val coverage1 = new PolicyCoverageData("policy1", "", "policy");
        conditionHit(coverage1, 3, 3, 0, 0, true);
        conditionHit(coverage1, 3, 3, 0, 0, false);

        val coverage2 = new PolicyCoverageData("policy2", "", "policy");
        conditionHit(coverage2, 5, 5, 0, 0, true);

        coverageRecord.addPolicyCoverage(coverage1);
        coverageRecord.addPolicyCoverage(coverage2);

        assertThat(coverageRecord.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO)).isEqualTo(75.0);
    }

    @Test
    @DisplayName("the branch coverage ratio is 100% when there is nothing to cover")
    void whenNoDocumentHasCoverageItemsThenTheBranchCoverageRatioIsHundred() {
        val coverageRecord = new TestCoverageRecord("test");

        val coverage = new PolicyCoverageData("empty-policy", "", "policy");
        coverageRecord.addPolicyCoverage(coverage);

        assertThat(coverageRecord.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO)).isEqualTo(100.0);
    }

    @Test
    @DisplayName("merges two records combining all data")
    void whenMergeTwoRecords_thenCombinesAllData() {
        val record1 = new TestCoverageRecord("test1");
        record1.recordDecision(Decision.PERMIT);
        record1.recordDecision(Decision.DENY);
        record1.recordError();

        val coverage1 = new PolicyCoverageData("shared-policy", "", "policy");
        conditionHit(coverage1, 3, 3, 0, 0, true);
        record1.addPolicyCoverage(coverage1);

        val record2 = new TestCoverageRecord("test2");
        record2.recordDecision(Decision.PERMIT);
        record2.recordDecision(Decision.INDETERMINATE);
        record2.recordError();
        record2.recordError();

        val coverage2 = new PolicyCoverageData("shared-policy", "", "policy");
        conditionHit(coverage2, 3, 3, 0, 0, false);
        record2.addPolicyCoverage(coverage2);

        val unique = new PolicyCoverageData("unique-policy", "", "policy");
        record2.addPolicyCoverage(unique);

        record1.merge(record2);

        assertThat(record1.getEvaluationCount()).isEqualTo(4);
        assertThat(record1.getErrorCount()).isEqualTo(3);
        assertThat(record1.getDecisionCount(Decision.PERMIT)).isEqualTo(2);
        assertThat(record1.getDecisionCount(Decision.DENY)).isOne();
        assertThat(record1.getDecisionCount(Decision.INDETERMINATE)).isOne();
        assertThat(record1.getPolicyCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("merged records combine their covered branches")
    void whenMergeRecords_thenBranchCoveragesCombined() {
        val record1   = new TestCoverageRecord("test1");
        val coverage1 = new PolicyCoverageData("policy", "", "policy");
        conditionHit(coverage1, 3, 3, 0, 0, true);
        record1.addPolicyCoverage(coverage1);

        val record2   = new TestCoverageRecord("test2");
        val coverage2 = new PolicyCoverageData("policy", "", "policy");
        conditionHit(coverage2, 3, 3, 0, 0, false);
        record2.addPolicyCoverage(coverage2);

        record1.merge(record2);

        assertThat(record1.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO)).isEqualTo(100.0);
    }

    @Test
    @DisplayName("preserves original test identifier after merge")
    void whenMerge_thenOriginalIdentifierPreserved() {
        val record1 = new TestCoverageRecord("arkham-test-suite");
        val record2 = new TestCoverageRecord("miskatonic-tests");

        record1.merge(record2);

        assertThat(record1.getTestIdentifier()).isEqualTo("arkham-test-suite");
    }

    @Test
    @DisplayName("a merged record keeps its coverage when the record it was merged into gains more")
    void whenMergedRecordIsFollowedByMoreCoverageThenTheMergedRecordStaysUnchanged() {
        val merged         = new TestCoverageRecord("merged");
        val mergedCoverage = new PolicyCoverageData("policy", "", "policy");
        conditionHit(mergedCoverage, 3, 3, 0, 0, true);
        merged.addPolicyCoverage(mergedCoverage);
        val target = new TestCoverageRecord("target");
        target.merge(merged);
        val later = new PolicyCoverageData("policy", "", "policy");
        conditionHit(later, 3, 3, 0, 0, false);

        target.addPolicyCoverage(later);

        assertThat(List.of(merged.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO),
                target.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO))).containsExactly(50.0, 100.0);
    }
}
