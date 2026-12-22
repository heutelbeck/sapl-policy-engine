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
package io.sapl.compiler.index.smtdd;

import io.sapl.api.model.IndexPredicate;
import lombok.val;

import java.util.*;

/**
 * The order in which the SMTDD decides the ungrouped predicates. They are
 * sorted by the number of formulas they occur in, descending.
 */
class BinaryVariableOrder {

    private final List<IndexPredicate>         predicates;
    private final Map<IndexPredicate, Integer> predicateToLevel;
    private final BitSet[]                     errorFallbackFormulasPerPredicate;

    /**
     * Creates the order of the ungrouped predicates. They are sorted by the
     * number of formulas they occur in, descending, so that the predicates that
     * decide the most formulas are near the root, which shortens the average
     * evaluation path. Ties are broken by semantic hash for a deterministic
     * order.
     *
     * @param ungroupedPredicates the predicates in no constant comparison group
     * @param formulasPerPredicate per predicate, the formulas it occurs in
     */
    BinaryVariableOrder(List<IndexPredicate> ungroupedPredicates,
            Map<IndexPredicate, List<Integer>> formulasPerPredicate) {
        val sorted = new ArrayList<>(ungroupedPredicates);
        sorted.sort(
                Comparator.comparingInt((IndexPredicate p) -> -formulasPerPredicate.getOrDefault(p, List.of()).size())
                        .thenComparingLong(IndexPredicate::semanticHash));

        this.predicates                        = sorted;
        this.predicateToLevel                  = new HashMap<>(sorted.size());
        this.errorFallbackFormulasPerPredicate = new BitSet[sorted.size()];

        for (var level = 0; level < sorted.size(); level++) {
            val predicate = sorted.get(level);
            predicateToLevel.put(predicate, level);
            val formulas = formulasPerPredicate.getOrDefault(predicate, List.of());
            val bits     = new BitSet();
            for (val formulaIndex : formulas) {
                bits.set(formulaIndex);
            }
            errorFallbackFormulasPerPredicate[level] = bits;
        }
    }

    /**
     * Returns the level of the given predicate, or -1 if it is not in this order
     * because it is a grouped predicate.
     */
    int levelOf(IndexPredicate predicate) {
        val level = predicateToLevel.get(predicate);
        return level != null ? level : -1;
    }

    IndexPredicate predicateAt(int level) {
        return predicates.get(level);
    }

    BitSet errorFallbackFormulas(int level) {
        return errorFallbackFormulasPerPredicate[level];
    }

    int size() {
        return predicates.size();
    }

}
