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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.pdp.Decision;
import lombok.val;

@DisplayName("AggregatedCoverageData tests")
class AggregatedCoverageDataTests {

    @Test
    @DisplayName("empty aggregation has zero counts")
    void whenEmpty_thenZeroCounts() {
        val aggregated = new AggregatedCoverageData();

        assertThat(aggregated.getTestCount()).isZero();
        assertThat(aggregated.getTotalEvaluations()).isZero();
        assertThat(aggregated.getTotalErrors()).isZero();
        assertThat(aggregated.getPolicyCount()).isZero();
    }

    @Test
    @DisplayName("merging single record")
    void whenMergeSingle_thenCountsMatch() {
        val aggregated     = new AggregatedCoverageData();
        val coverageRecord = new TestCoverageRecord("innsmouth-test");
        coverageRecord.recordDecision(Decision.PERMIT);
        coverageRecord.recordError();

        aggregated.merge(coverageRecord);

        assertThat(aggregated.getTestCount()).isOne();
        assertThat(aggregated.getTotalEvaluations()).isOne();
        assertThat(aggregated.getTotalErrors()).isOne();
        assertThat(aggregated.getDecisionCount(Decision.PERMIT)).isOne();
    }

    @Test
    @DisplayName("merging multiple records sums counts")
    void whenMergeMultiple_thenCountsSummed() {
        val aggregated = new AggregatedCoverageData();

        val record1 = new TestCoverageRecord("dunwich-test-1");
        record1.recordDecision(Decision.PERMIT);
        record1.recordDecision(Decision.PERMIT);

        val record2 = new TestCoverageRecord("dunwich-test-2");
        record2.recordDecision(Decision.DENY);
        record2.recordError();

        aggregated.merge(record1);
        aggregated.merge(record2);

        assertThat(aggregated.getTestCount()).isEqualTo(2);
        assertThat(aggregated.getTotalEvaluations()).isEqualTo(3);
        assertThat(aggregated.getTotalErrors()).isOne();
        assertThat(aggregated.getDecisionCount(Decision.PERMIT)).isEqualTo(2);
        assertThat(aggregated.getDecisionCount(Decision.DENY)).isOne();
    }

    @Test
    @DisplayName("merging same policy combines coverage")
    void whenMergeSamePolicy_thenCoverageCombined() {
        val aggregated = new AggregatedCoverageData();

        val record1 = new TestCoverageRecord("ritual-test-1");
        val policy1 = new PolicyCoverageData("summoning-policy", null, "policy");
        conditionHit(policy1, 5, 5, 0, 0, true);
        record1.addPolicyCoverage(policy1);
        record1.recordDecision(Decision.PERMIT);

        val record2 = new TestCoverageRecord("ritual-test-2");
        val policy2 = new PolicyCoverageData("summoning-policy", null, "policy");
        conditionHit(policy2, 5, 5, 0, 0, false);
        record2.addPolicyCoverage(policy2);
        record2.recordDecision(Decision.DENY);

        aggregated.merge(record1);
        aggregated.merge(record2);

        assertThat(aggregated.getPolicyCount()).isOne();
        val policy = aggregated.getPolicyCoverageList().getFirst();
        assertThat(policy.getItemHits()).singleElement().satisfies(item -> assertThat(item.isFullyCovered()).isTrue());
        assertThat(CoverageMetric.BRANCH_COVERAGE_RATIO.ratioOf(List.of(policy))).isEqualTo(100.0);
    }

    @Test
    @DisplayName("merging different policies keeps separate")
    void whenMergeDifferentPolicies_thenKeptSeparate() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("multi-test");
        val policy1        = new PolicyCoverageData("deep-ones-access", null, "policy");
        policyOutcome(policy1, 1, 0, true, false);
        val policy2 = new PolicyCoverageData("elder-things-access", null, "policy");
        policyOutcome(policy2, 1, 0, false, false);
        coverageRecord.addPolicyCoverage(policy1);
        coverageRecord.addPolicyCoverage(policy2);
        coverageRecord.recordDecision(Decision.PERMIT);

        aggregated.merge(coverageRecord);

        assertThat(aggregated.getPolicyCount()).isEqualTo(2);
        assertThat(aggregated.getMatchedPolicyCount()).isOne();
    }

    @Test
    @DisplayName("branch coverage ratio counts the branches the tests took")
    void whenSomeBranchesAreTakenThenTheBranchCoverageRatioIsTheirShare() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("coverage-test");
        val policy         = new PolicyCoverageData("arcane-policy", null, "policy");
        conditionHit(policy, 3, 3, 0, 0, true);
        conditionHit(policy, 3, 3, 0, 0, false);
        conditionHit(policy, 5, 5, 0, 0, true);
        coverageRecord.addPolicyCoverage(policy);
        coverageRecord.recordDecision(Decision.PERMIT);

        aggregated.merge(coverageRecord);

        assertThat(aggregated.ratio(CoverageMetric.BRANCH_COVERAGE_RATIO)).isEqualTo(75.0);
    }

    @Test
    @DisplayName("preserves file path through aggregation")
    void whenFilePathSet_thenPreservedInAggregation() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("path-test");
        val policy         = new PolicyCoverageData("shoggoth-policy", null, "policy");
        policy.setFilePath("policies/shoggoth-access.sapl");
        coverageRecord.addPolicyCoverage(policy);
        coverageRecord.recordDecision(Decision.PERMIT);

        aggregated.merge(coverageRecord);

        val aggregatedPolicy = aggregated.getPolicyCoverageList().getFirst();
        assertThat(aggregatedPolicy.getFilePath()).isEqualTo("policies/shoggoth-access.sapl");
    }

    @Test
    @DisplayName("file path from later record fills in missing path")
    void whenFilePathAddedLater_thenFillsIn() {
        val aggregated = new AggregatedCoverageData();

        val record1 = new TestCoverageRecord("no-path-test");
        val policy1 = new PolicyCoverageData("nyarlathotep-policy", null, "policy");
        record1.addPolicyCoverage(policy1);
        record1.recordDecision(Decision.PERMIT);

        val record2 = new TestCoverageRecord("with-path-test");
        val policy2 = new PolicyCoverageData("nyarlathotep-policy", null, "policy");
        policy2.setFilePath("policies/nyarlathotep.sapl");
        record2.addPolicyCoverage(policy2);
        record2.recordDecision(Decision.DENY);

        aggregated.merge(record1);
        aggregated.merge(record2);

        val aggregatedPolicy = aggregated.getPolicyCoverageList().getFirst();
        assertThat(aggregatedPolicy.getFilePath()).isEqualTo("policies/nyarlathotep.sapl");
    }

    @Test
    @DisplayName("document hit ratio counts each document once, hit when it returned its own effect")
    void whenDocumentsReturnTheirOwnEffectThenTheyCountAsHit() {
        val activated      = new PolicyCoverageData("activated", null, "policy");
        val notApplying    = new PolicyCoverageData("not-applying", null, "policy");
        val setNotApplying = new PolicyCoverageData("set-not-applying", null, "set");
        val setReturning   = new PolicyCoverageData("set-returning", null, "set");
        policyOutcome(activated, 1, 0, true, true);
        policyOutcome(notApplying, 1, 0, false, true);
        policySetOutcome(setNotApplying, 1, 0, false);
        policyOutcome(setNotApplying, 2, 0, true, false);
        policySetOutcome(setReturning, 1, 0, true);
        val coverageRecord = new TestCoverageRecord("documents");
        List.of(activated, notApplying, setNotApplying, setReturning).forEach(coverageRecord::addPolicyCoverage);
        val aggregated = new AggregatedCoverageData();

        aggregated.merge(coverageRecord);

        assertThat(aggregated.ratio(CoverageMetric.DOCUMENT_HIT_RATIO)).isEqualTo(50.0);
    }

    @Test
    @DisplayName("overall coverage ratio with fully covered conditions")
    void whenConditionsAreFullyCoveredThenTheOverallCoverageRatioIsHundred() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("condition-test");
        val policy         = new PolicyCoverageData("cond-policy", null, "policy");
        conditionHit(policy, 5, 5, 0, 0, true);
        conditionHit(policy, 5, 5, 0, 0, false);
        coverageRecord.addPolicyCoverage(policy);
        coverageRecord.recordDecision(Decision.PERMIT);

        aggregated.merge(coverageRecord);

        assertThat(aggregated.ratio(CoverageMetric.OVERALL_COVERAGE_RATIO)).isEqualTo(100.0);
    }

    @Test
    @DisplayName("overall coverage ratio with partially covered conditions")
    void whenConditionsArePartiallyCoveredThenTheOverallCoverageRatioIsZero() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("partial-test");
        val policy         = new PolicyCoverageData("partial-policy", null, "policy");
        conditionHit(policy, 5, 5, 0, 0, true);
        conditionHit(policy, 7, 7, 0, 0, true);
        coverageRecord.addPolicyCoverage(policy);
        coverageRecord.recordDecision(Decision.PERMIT);

        aggregated.merge(coverageRecord);

        assertThat(aggregated.ratio(CoverageMetric.OVERALL_COVERAGE_RATIO)).isZero();
    }

    @Test
    @DisplayName("every metric is 100% when nothing was recorded")
    void whenNothingWasRecordedThenEveryMetricIsHundred() {
        val aggregated = new AggregatedCoverageData();

        assertThat(CoverageMetric.values()).allSatisfy(metric -> assertThat(aggregated.ratio(metric)).isEqualTo(100.0));
    }

    @Test
    @DisplayName("decision count for all decision types")
    void whenMultipleDecisions_thenAllCounted() {
        val aggregated = new AggregatedCoverageData();

        val coverageRecord = new TestCoverageRecord("decision-test");
        coverageRecord.recordDecision(Decision.PERMIT);
        coverageRecord.recordDecision(Decision.DENY);
        coverageRecord.recordDecision(Decision.NOT_APPLICABLE);
        coverageRecord.recordDecision(Decision.INDETERMINATE);

        aggregated.merge(coverageRecord);

        assertThat(aggregated.getDecisionCount(Decision.PERMIT)).isOne();
        assertThat(aggregated.getDecisionCount(Decision.DENY)).isOne();
        assertThat(aggregated.getDecisionCount(Decision.NOT_APPLICABLE)).isOne();
        assertThat(aggregated.getDecisionCount(Decision.INDETERMINATE)).isOne();
    }
}
