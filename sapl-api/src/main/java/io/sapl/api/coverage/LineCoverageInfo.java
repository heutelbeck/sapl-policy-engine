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
package io.sapl.api.coverage;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Coverage information for a single line of a document.
 *
 * @param line the 1-based line number
 * @param status the coverage status
 * @param coveredBranches the number of branches the items on this line took
 * @param totalBranches the number of branches of the items on this line
 * @param items the coverage items on this line
 */
public record LineCoverageInfo(
        int line,
        LineCoverageStatus status,
        int coveredBranches,
        int totalBranches,
        List<CoverageItemHits> items) {

    /**
     * Copies the items so that the record cannot change.
     */
    public LineCoverageInfo {
        items = List.copyOf(items);
    }

    /**
     * Creates coverage info for an irrelevant line (no coverage items).
     *
     * @param line the 1-based line number
     * @return coverage info with IRRELEVANT status
     */
    public static LineCoverageInfo irrelevant(int line) {
        return new LineCoverageInfo(line, LineCoverageStatus.IRRELEVANT, 0, 0, List.of());
    }

    /**
     * Creates coverage info for a line with coverage items. The line is fully
     * covered when its items took each of their branches, not covered when
     * they took none of them.
     *
     * @param line the 1-based line number
     * @param items the coverage items on the line
     * @return coverage info with the status of the items
     */
    public static LineCoverageInfo of(int line, List<CoverageItemHits> items) {
        var coveredBranches = 0;
        var totalBranches   = 0;
        for (var item : items) {
            coveredBranches += item.coveredBranchCount();
            totalBranches   += item.branchCount();
        }
        var status = LineCoverageStatus.IRRELEVANT;
        if (totalBranches > 0) {
            if (coveredBranches == 0) {
                status = LineCoverageStatus.NOT_COVERED;
            } else if (coveredBranches >= totalBranches) {
                status = LineCoverageStatus.FULLY_COVERED;
            } else {
                status = LineCoverageStatus.PARTIALLY_COVERED;
            }
        }
        return new LineCoverageInfo(line, status, coveredBranches, totalBranches, items);
    }

    /**
     * Returns the summaries of the items on the line, one line each, for
     * example
     * {@code "Condition, 1 of 2 branches: true 3, false 0, error 2"}.
     *
     * @return the summary, or null if the line is irrelevant
     */
    public String getSummary() {
        if (status == LineCoverageStatus.IRRELEVANT) {
            return null;
        }
        return items.stream().map(CoverageItemHits::summary).collect(Collectors.joining("\n"));
    }
}
