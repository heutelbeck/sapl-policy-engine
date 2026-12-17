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

import static io.sapl.test.coverage.CoverageMetric.countHits;
import static io.sapl.test.coverage.TestCoverageRecord.emptyCoverageOf;

import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.pdp.Decision;
import lombok.Getter;
import lombok.val;

import java.util.*;

/**
 * Aggregated coverage data from multiple test executions.
 * <p>
 * Combines coverage from multiple TestCoverageRecord instances into a unified
 * view suitable for generating reports and validating coverage thresholds.
 */
@Getter
public class AggregatedCoverageData {

    private final Map<String, PolicyCoverageData> policyCoverageByName = new HashMap<>();
    private final Map<Decision, Integer>          decisionCounts       = new EnumMap<>(Decision.class);
    private int                                   totalEvaluations;
    private int                                   totalErrors;
    private int                                   testCount;

    /**
     * Creates empty aggregated coverage data.
     */
    public AggregatedCoverageData() {
        for (val decision : Decision.values()) {
            decisionCounts.put(decision, 0);
        }
    }

    /**
     * Merges a test coverage record into this aggregated data.
     *
     * @param coverageRecord the test coverage record to merge
     */
    public void merge(TestCoverageRecord coverageRecord) {
        testCount++;
        totalEvaluations += coverageRecord.getEvaluationCount();
        totalErrors      += coverageRecord.getErrorCount();

        for (val decision : Decision.values()) {
            decisionCounts.merge(decision, coverageRecord.getDecisionCount(decision), Integer::sum);
        }

        for (val coverage : coverageRecord.getPolicyCoverageList()) {
            policyCoverageByName.computeIfAbsent(uniqueKeyFor(coverage), key -> emptyCoverageOf(coverage))
                    .merge(coverage);
        }
    }

    /**
     * Returns all policy coverage data as a list.
     *
     * @return list of aggregated policy coverage
     */
    public List<PolicyCoverageData> getPolicyCoverageList() {
        return new ArrayList<>(policyCoverageByName.values());
    }

    /**
     * Returns the count of documents that were hit: documents that returned their
     * own effect at least once.
     *
     * @return matched document count
     */
    public int getMatchedPolicyCount() {
        return countHits(policyCoverageByName.values());
    }

    /**
     * Returns the total policy count.
     *
     * @return policy count
     */
    public int getPolicyCount() {
        return policyCoverageByName.size();
    }

    /**
     * Calculates a coverage metric over the documents of all records.
     *
     * @param metric the metric
     * @return the percentage from 0 to 100
     */
    public double ratio(CoverageMetric metric) {
        return metric.ratioOf(policyCoverageByName.values());
    }

    /**
     * Returns the count for a specific decision type.
     *
     * @param decision the decision type
     * @return count of that decision
     */
    public int getDecisionCount(Decision decision) {
        return decisionCounts.getOrDefault(decision, 0);
    }

    /**
     * Creates a unique key for a policy coverage entry.
     * <p>
     * Uses source hash to distinguish policies with the same name but different
     * content.
     * This handles cases where integration tests and unit tests use policies with
     * the same document name but from different source files.
     */
    private String uniqueKeyFor(PolicyCoverageData coverage) {
        return coverage.getDocumentName() + "#" + coverage.getSourceHash();
    }

}
