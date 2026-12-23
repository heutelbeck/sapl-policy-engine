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

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The one order over everything the SMTDD evaluates: the operands of the
 * constant comparison groups and the ungrouped predicates. The position in
 * this order is the level. A grouped comparison node carries the level of its
 * operand, a predicate node the level of its ungrouped predicate. On every
 * evaluation path the levels rise.
 * <p>
 * The operands come first, sorted by the number of constants of their group,
 * descending. The ungrouped predicates follow, sorted by the number of
 * formulas they occur in, descending, so that the predicates that decide the
 * most formulas are near the root, which shortens the average evaluation
 * path. Ties between ungrouped predicates are broken by semantic hash for a
 * deterministic order.
 */
public final class EvaluationOrder {

    static final int NO_LEVEL = -1;

    private final List<ConstantComparisonGroup> groups;
    private final List<IndexPredicate>          predicates;
    private final Map<IndexPredicate, Integer>  predicateToLevel;
    private final BitSet[]                      errorFallbackFormulasPerPredicate;

    private EvaluationOrder(List<ConstantComparisonGroup> groups,
            List<IndexPredicate> predicates,
            Map<IndexPredicate, List<Integer>> formulasPerPredicate) {
        this.groups                            = groups;
        this.predicates                        = predicates;
        this.predicateToLevel                  = HashMap.newHashMap(predicates.size());
        this.errorFallbackFormulasPerPredicate = new BitSet[predicates.size()];

        for (var i = 0; i < predicates.size(); i++) {
            val predicate = predicates.get(i);
            predicateToLevel.put(predicate, groups.size() + i);
            val bits = new BitSet();
            for (val formulaIndex : formulasPerPredicate.getOrDefault(predicate, List.of())) {
                bits.set(formulaIndex);
            }
            errorFallbackFormulasPerPredicate[i] = bits;
        }
    }

    /**
     * Creates the evaluation order of a predicate grouping.
     *
     * @param grouping the constant comparison groups and the ungrouped predicates
     * of the formulas
     * @return the order of the operands of the groups and the ungrouped
     * predicates
     */
    public static EvaluationOrder of(PredicateGrouping grouping) {
        val groups = new ArrayList<>(grouping.constantComparisonGroups());
        groups.sort(Comparator.comparingInt(ConstantComparisonGroup::constantCount).reversed());

        val formulasPerPredicate = grouping.formulasPerUngroupedPredicate();
        val predicates           = new ArrayList<>(grouping.ungroupedPredicates());
        predicates.sort(
                Comparator.comparingInt((IndexPredicate p) -> -formulasPerPredicate.getOrDefault(p, List.of()).size())
                        .thenComparingLong(IndexPredicate::semanticHash));

        return new EvaluationOrder(groups, predicates, formulasPerPredicate);
    }

    /**
     * Returns the number of levels that evaluate the operand of a constant
     * comparison group. They are the levels from zero up to this number.
     */
    int operandCount() {
        return groups.size();
    }

    /**
     * Returns the constant comparison group whose operand is evaluated at the
     * given level.
     */
    ConstantComparisonGroup groupAt(int level) {
        return groups.get(level);
    }

    /**
     * Returns the level of the given ungrouped predicate, or {@link #NO_LEVEL} for
     * a grouped predicate. A grouped predicate has no level, its operand has one.
     */
    int levelOf(IndexPredicate predicate) {
        val level = predicateToLevel.get(predicate);
        return level != null ? level : NO_LEVEL;
    }

    /**
     * Returns the ungrouped predicate evaluated at the given level.
     */
    IndexPredicate predicateAt(int level) {
        return predicates.get(level - groups.size());
    }

    /**
     * Returns the formulas the ungrouped predicate at the given level occurs in.
     * They fall back to direct evaluation when the predicate evaluates to an
     * error.
     */
    BitSet errorFallbackFormulas(int level) {
        return errorFallbackFormulasPerPredicate[level - groups.size()];
    }

    /**
     * Returns the number of levels.
     */
    int size() {
        return groups.size() + predicates.size();
    }

}
