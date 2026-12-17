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

import java.util.Collection;
import java.util.Locale;
import java.util.function.Predicate;

import io.sapl.api.coverage.CoverageItemHits;
import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.PolicyCoverageData;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;

/**
 * The metrics of the coverage of a test run, each a percentage that a quality
 * gate can require. The Document Hit Ratio counts the documents that returned
 * their own effect at least once. The coverage ratios count the coverage items
 * whose branches the tests all took, all of them or those of one kind. The
 * Branch Coverage Ratio counts the branches the tests took.
 */
@Getter
@RequiredArgsConstructor
public enum CoverageMetric {

    DOCUMENT_HIT_RATIO("Document Hit Ratio"),
    OVERALL_COVERAGE_RATIO("Overall Coverage Ratio"),
    SCHEMA_COVERAGE_RATIO("Schema Coverage Ratio"),
    CONDITION_COVERAGE_RATIO("Condition Coverage Ratio"),
    FOR_EXPRESSION_COVERAGE_RATIO("For-Expression Coverage Ratio"),
    POLICY_COVERAGE_RATIO("Policy Coverage Ratio"),
    POLICY_SET_COVERAGE_RATIO("Policy Set Coverage Ratio"),
    BRANCH_COVERAGE_RATIO("Branch Coverage Ratio");

    private final String label;

    /**
     * @return the name of the metric as a Maven parameter and a key in
     * coverage.ndjson, such as overallCoverageRatio
     */
    public String parameterName() {
        val words = name().toLowerCase(Locale.ROOT).split("_");
        val name  = new StringBuilder(words[0]);
        for (var i = 1; i < words.length; i++) {
            name.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
        }
        return name.toString();
    }

    /**
     * @return the name of the metric as an option of the command line, such
     * as overall-coverage-ratio
     */
    public String optionName() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * Calculates the metric over the coverage of documents.
     *
     * @param coverages the coverage of each document
     * @return the percentage from 0 to 100, and 100 when there is nothing to
     * count
     */
    public double ratioOf(Collection<PolicyCoverageData> coverages) {
        return switch (this) {
        case DOCUMENT_HIT_RATIO            -> percentage(countHits(coverages), coverages.size());
        case OVERALL_COVERAGE_RATIO        -> coveredItemShare(coverages, item -> true);
        case SCHEMA_COVERAGE_RATIO         -> coveredItemShare(coverages, ofKind(CoverageItemKind.SCHEMA));
        case CONDITION_COVERAGE_RATIO      -> coveredItemShare(coverages, ofKind(CoverageItemKind.CONDITION));
        case FOR_EXPRESSION_COVERAGE_RATIO -> coveredItemShare(coverages, ofKind(CoverageItemKind.FOR_EXPRESSION));
        case POLICY_COVERAGE_RATIO         -> coveredItemShare(coverages, ofKind(CoverageItemKind.POLICY));
        case POLICY_SET_COVERAGE_RATIO     -> coveredItemShare(coverages, ofKind(CoverageItemKind.POLICY_SET));
        case BRANCH_COVERAGE_RATIO         -> coveredBranchShare(coverages);
        };
    }

    /**
     * Counts the documents that were hit: documents that returned their own
     * effect at least once.
     */
    static int countHits(Collection<PolicyCoverageData> coverages) {
        return (int) coverages.stream().filter(PolicyCoverageData::wasActivated).count();
    }

    private static Predicate<CoverageItemHits> ofKind(CoverageItemKind kind) {
        return item -> item.kind() == kind;
    }

    private static double coveredItemShare(Collection<PolicyCoverageData> coverages,
            Predicate<CoverageItemHits> counted) {
        var items        = 0L;
        var coveredItems = 0L;
        for (val coverage : coverages) {
            for (val item : coverage.getItemHits()) {
                if (counted.test(item)) {
                    items++;
                    if (item.isFullyCovered()) {
                        coveredItems++;
                    }
                }
            }
        }
        return percentage(coveredItems, items);
    }

    private static double coveredBranchShare(Collection<PolicyCoverageData> coverages) {
        var totalBranches   = 0L;
        var coveredBranches = 0L;
        for (val coverage : coverages) {
            for (val item : coverage.getItemHits()) {
                totalBranches   += item.branchCount();
                coveredBranches += item.coveredBranchCount();
            }
        }
        return percentage(coveredBranches, totalBranches);
    }

    private static double percentage(long counted, long total) {
        if (total == 0) {
            return 100.0;
        }
        return counted * 100.0 / total;
    }
}
