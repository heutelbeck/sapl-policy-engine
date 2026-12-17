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
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import lombok.val;

/**
 * The hits of one coverage item of a document: an enforced schema, a
 * condition, a for-expression, a policy or a policy set. Each branch of the
 * item is a result that tests have to give at least once, such as true and
 * false of a condition. Every result the item gives is counted, also a result
 * that is no branch, such as an error.
 *
 * @param kind the kind of the item
 * @param startLine the line the item starts at, 1-based
 * @param endLine the line the item ends at, 1-based
 * @param startChar the character the item starts at in its first line,
 * 0-based
 * @param endChar the character the item ends at in its last line, 0-based
 * @param branches the results that are branches of the item
 * @param hits how often the item gave each result, results it never gave are
 * left out
 */
public record CoverageItemHits(
        CoverageItemKind kind,
        int startLine,
        int endLine,
        int startChar,
        int endChar,
        Set<CoverageResult> branches,
        Map<CoverageResult, Integer> hits) {

    static final String ERROR_CANNOT_MERGE_DIFFERENT_KINDS = "Cannot merge the hits of a %s with the hits of a %s.";

    /**
     * Copies the branches and the hits so that the record cannot change.
     */
    public CoverageItemHits {
        branches = branches.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(branches));
        hits     = hits.isEmpty() ? Map.of() : Collections.unmodifiableMap(new EnumMap<>(hits));
    }

    /**
     * An item before any evaluation: its branches, without hits.
     *
     * @param kind the kind of the item
     * @param startLine the line the item starts at
     * @param endLine the line the item ends at
     * @param startChar the character the item starts at
     * @param endChar the character the item ends at
     * @param branches the results that are branches of the item
     * @return the item without hits
     */
    public static CoverageItemHits registered(CoverageItemKind kind, int startLine, int endLine, int startChar,
            int endChar, Set<CoverageResult> branches) {
        return new CoverageItemHits(kind, startLine, endLine, startChar, endChar, branches, Map.of());
    }

    /**
     * One result of an item in one evaluation.
     *
     * @param kind the kind of the item
     * @param startLine the line the item starts at
     * @param endLine the line the item ends at
     * @param startChar the character the item starts at
     * @param endChar the character the item ends at
     * @param result the result the item gave
     * @return the item with one hit of the result
     */
    public static CoverageItemHits hit(CoverageItemKind kind, int startLine, int endLine, int startChar, int endChar,
            CoverageResult result) {
        return new CoverageItemHits(kind, startLine, endLine, startChar, endChar, Set.of(), Map.of(result, 1));
    }

    /**
     * Merges the hits of the same item: the branches of both and the
     * sum of the hits of each result.
     *
     * @param other the hits of the same item
     * @return the merged hits
     * @throws IllegalArgumentException if the other hits are of another kind
     */
    public CoverageItemHits merge(CoverageItemHits other) {
        if (kind != other.kind) {
            throw new IllegalArgumentException(ERROR_CANNOT_MERGE_DIFFERENT_KINDS.formatted(kind, other.kind));
        }
        val mergedBranches = EnumSet.noneOf(CoverageResult.class);
        mergedBranches.addAll(branches);
        mergedBranches.addAll(other.branches);
        val mergedHits = new EnumMap<CoverageResult, Integer>(CoverageResult.class);
        mergedHits.putAll(hits);
        other.hits.forEach((result, count) -> mergedHits.merge(result, count, Integer::sum));
        return new CoverageItemHits(kind, startLine, endLine, startChar, endChar, mergedBranches, mergedHits);
    }

    /**
     * @param result a result
     * @return how often the item gave the result
     */
    public int hitCount(CoverageResult result) {
        return hits.getOrDefault(result, 0);
    }

    /**
     * @return the number of branches of the item
     */
    public int branchCount() {
        return branches.size();
    }

    /**
     * @return the number of branches the tests took at least once
     */
    public int coveredBranchCount() {
        return (int) branches.stream().filter(hits::containsKey).count();
    }

    /**
     * @return whether the tests took each branch of the item
     */
    public boolean isFullyCovered() {
        return hits.keySet().containsAll(branches);
    }

    /**
     * @return whether the item gave one of its effects at least once, for a
     * document
     */
    public boolean returnedEffect() {
        return hits.keySet().stream().anyMatch(CoverageResult::isEffect);
    }

    /**
     * The kind, the branches taken out of all branches, the count of each branch
     * and then of each other result the item gave, for example
     * {@code "Condition, 1 of 2 branches: true 3, false 0, error 2"}.
     *
     * @return the hits as a report shows them
     */
    public String summary() {
        val counts = new ArrayList<String>();
        for (val result : branches) {
            counts.add(result.label() + " " + hitCount(result));
        }
        hits.forEach((result, count) -> {
            if (!branches.contains(result)) {
                counts.add(result.label() + " " + count);
            }
        });
        val branchWord = branchCount() == 1 ? "branch" : "branches";
        return "%s, %d of %d %s: %s".formatted(kind.label(), coveredBranchCount(), branchCount(), branchWord,
                String.join(", ", counts));
    }
}
