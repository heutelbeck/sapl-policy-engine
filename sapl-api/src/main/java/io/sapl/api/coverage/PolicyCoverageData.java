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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.val;

/**
 * Collects coverage data for a single SAPL policy or policy set.
 * <p>
 * Holds the hits of every coverage item of the document: its enforced
 * schemas, conditions, for-expression and the outcomes of the document and of
 * the policies it contains. Supports incremental accumulation from multiple
 * test executions.
 */
@Getter
public class PolicyCoverageData {

    static final String ERROR_CANNOT_MERGE_DIFFERENT_DOCUMENTS = "Cannot merge coverage for different documents: '%s' vs '%s'.";

    private static final String TYPE_SET = "set";

    private static final Comparator<CoverageItemHits> WRITTEN_ORDER = Comparator
            .comparingInt(CoverageItemHits::startLine).thenComparingInt(CoverageItemHits::startChar)
            .thenComparing(CoverageItemHits::kind);

    private final String                              documentName;
    private String                                    documentSource;
    private final String                              documentType;
    private String                                    filePath;
    private int                                       sourceHash;
    @Getter(AccessLevel.NONE)
    private final Map<ItemPosition, CoverageItemHits> itemHitsByPosition = new HashMap<>();

    /**
     * Creates coverage data for a policy document.
     *
     * @param documentName the policy or policy set name
     * @param documentSource the SAPL source code
     * @param documentType "policy" or "set"
     */
    public PolicyCoverageData(String documentName, String documentSource, String documentType) {
        this.documentName   = documentName;
        this.documentSource = documentSource;
        this.documentType   = documentType;
        this.sourceHash     = documentSource != null ? documentSource.hashCode() : 0;
    }

    /**
     * Registers a coverage item before any evaluation, so that a report shows
     * it as not covered until a hit at its position.
     *
     * @param kind the kind of the item
     * @param startLine the line the item starts at, 1-based
     * @param endLine the line the item ends at, 1-based
     * @param startChar the character the item starts at, 0-based
     * @param endChar the character the item ends at, 0-based
     * @param branches the results the item has to cover
     */
    public void registerItem(CoverageItemKind kind, int startLine, int endLine, int startChar, int endChar,
            Set<CoverageResult> branches) {
        addItemHits(CoverageItemHits.registered(kind, startLine, endLine, startChar, endChar, branches));
    }

    /**
     * Records one result of a coverage item.
     *
     * @param kind the kind of the item
     * @param startLine the line the item starts at, 1-based
     * @param endLine the line the item ends at, 1-based
     * @param startChar the character the item starts at, 0-based
     * @param endChar the character the item ends at, 0-based
     * @param result the result the item gave
     */
    public void recordHit(CoverageItemKind kind, int startLine, int endLine, int startChar, int endChar,
            CoverageResult result) {
        addItemHits(CoverageItemHits.hit(kind, startLine, endLine, startChar, endChar, result));
    }

    /**
     * Adds the hits of a coverage item to the hits already held for the item
     * of the same kind at the same position.
     *
     * @param itemHits the hits of the item
     */
    public void addItemHits(CoverageItemHits itemHits) {
        itemHitsByPosition.merge(ItemPosition.of(itemHits), itemHits, CoverageItemHits::merge);
    }

    /**
     * Merges coverage data from another instance for the same document.
     *
     * @param other coverage data to merge
     * @throws IllegalArgumentException if document names differ
     */
    public void merge(PolicyCoverageData other) {
        if (!this.documentName.equals(other.documentName)) {
            throw new IllegalArgumentException(
                    ERROR_CANNOT_MERGE_DIFFERENT_DOCUMENTS.formatted(documentName, other.documentName));
        }
        if (this.filePath == null && other.filePath != null) {
            this.filePath = other.filePath;
        }
        other.itemHitsByPosition.values().forEach(this::addItemHits);
    }

    /**
     * Sets the file path for this policy document.
     *
     * @param filePath the file path relative to the policy directory
     */
    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    /**
     * Sets the document source after construction.
     *
     * @param documentSource the SAPL source code
     */
    public void setDocumentSource(String documentSource) {
        this.documentSource = documentSource;
        if (this.sourceHash == 0 && documentSource != null) {
            this.sourceHash = documentSource.hashCode();
        }
    }

    /**
     * Sets the source hash for deduplication when the source is not available.
     *
     * @param sourceHash the hash of the document source
     */
    public void setSourceHash(int sourceHash) {
        this.sourceHash = sourceHash;
    }

    /**
     * Checks whether the document was hit: it returned one of its own effects
     * at least once. A policy set counts by its own outcome, not by the
     * outcomes of its policies.
     *
     * @return true if the document returned one of its effects
     */
    public boolean wasActivated() {
        val ownKind = TYPE_SET.equals(documentType) ? CoverageItemKind.POLICY_SET : CoverageItemKind.POLICY;
        return itemHitsByPosition.values().stream().filter(item -> item.kind() == ownKind)
                .anyMatch(CoverageItemHits::returnedEffect);
    }

    /**
     * @return the hits of the coverage items in the order they are written
     */
    public List<CoverageItemHits> getItemHits() {
        return itemHitsByPosition.values().stream().sorted(WRITTEN_ORDER).toList();
    }

    /**
     * Returns the number of lines in the document source.
     *
     * @return line count, or 0 if source is not available
     */
    public int getLineCount() {
        if (documentSource == null || documentSource.isEmpty()) {
            return 0;
        }
        return (int) documentSource.lines().count();
    }

    /**
     * Returns line-level coverage for every line of the document, for the
     * HTML report. Lines without coverage items are irrelevant.
     *
     * @return one entry for each line of the source, in line order
     */
    public List<LineCoverageInfo> getLineCoverage() {
        val lineCount = getLineCount();
        if (lineCount == 0) {
            return List.of();
        }
        val itemsByLine = itemsByLine();
        val result      = new ArrayList<LineCoverageInfo>(lineCount);
        for (int i = 1; i <= lineCount; i++) {
            val items = itemsByLine.get(i);
            result.add(items != null ? LineCoverageInfo.of(i, items) : LineCoverageInfo.irrelevant(i));
        }
        return result;
    }

    /**
     * Returns line-level coverage for the lines with coverage items only, for
     * reports without the source of the document such as the SonarQube report.
     *
     * @return one entry for each line with coverage items, in line order
     */
    public List<LineCoverageInfo> getLinesWithCoverageItems() {
        return itemsByLine().entrySet().stream().map(entry -> LineCoverageInfo.of(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Map<Integer, List<CoverageItemHits>> itemsByLine() {
        val itemsByLine = new TreeMap<Integer, List<CoverageItemHits>>();
        for (val item : getItemHits()) {
            for (int line = item.startLine(); line <= item.endLine(); line++) {
                itemsByLine.computeIfAbsent(line, ignoredLine -> new ArrayList<>()).add(item);
            }
        }
        return itemsByLine;
    }

    // The kind keeps items apart that start at the same position, such as a
    // policy set and the first schema it holds.
    private record ItemPosition(CoverageItemKind kind, int startLine, int startChar) {
        static ItemPosition of(CoverageItemHits item) {
            return new ItemPosition(item.kind(), item.startLine(), item.startChar());
        }
    }
}
