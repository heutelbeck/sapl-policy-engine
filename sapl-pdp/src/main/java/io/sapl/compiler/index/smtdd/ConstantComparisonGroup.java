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
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;

import java.util.*;

/**
 * The constant comparisons of all formulas on one operand. It is filled while
 * the predicates are grouped. For given candidate formulas it then yields the
 * candidate formulas of each child of the grouped comparison node that decides
 * the group.
 */
@Getter
@RequiredArgsConstructor
public class ConstantComparisonGroup {

    private final PureOperator        operand;
    private final Map<Value, BitSet>  requiringFormulas = new HashMap<>();
    private final Map<Value, BitSet>  excludingFormulas = new HashMap<>();
    private final Set<IndexPredicate> groupedPredicates = new HashSet<>();

    @Getter(AccessLevel.NONE)
    private final BitSet formulasUsingKeys = new BitSet();

    @Getter(AccessLevel.NONE)
    private final Map<Integer, Map<IndexPredicate, Set<Value>>> requiredConstantsPerFormula = new HashMap<>();

    void addKeys(Set<String> keys, int formulaIndex, IndexPredicate predicate) {
        formulasUsingKeys.set(formulaIndex);
        for (val key : keys) {
            addRequired(Value.of(key), formulaIndex, predicate);
        }
    }

    void addRequired(Value constant, int formulaIndex, IndexPredicate predicate) {
        requiringFormulas.computeIfAbsent(constant, k -> new BitSet()).set(formulaIndex);
        requiredConstantsPerFormula.computeIfAbsent(formulaIndex, k -> new HashMap<>())
                .computeIfAbsent(predicate, k -> new HashSet<>()).add(constant);
        groupedPredicates.add(predicate);
    }

    void addExcluded(Value constant, int formulaIndex, IndexPredicate predicate) {
        excludingFormulas.computeIfAbsent(constant, k -> new BitSet()).set(formulaIndex);
        groupedPredicates.add(predicate);
    }

    int constantCount() {
        return requiringFormulas.size() + excludingFormulas.size();
    }

    /**
     * Yields the candidate formulas of each child of the grouped comparison node
     * that decides this group for the given candidate formulas.
     * <p>
     * A formula requires constants of this operand with {@code ==}, {@code in}
     * and {@code has} and excludes constants with {@code !=}. Grouped predicates
     * are conjuncts of their formula, so these constraints are intersected: a
     * formula is a candidate formula of the child for the constant {@code v} only
     * when {@code v} satisfies each of its requiring predicates (it has none, or
     * {@code v} is a constant of every one of them) and {@code v} is not one of
     * its excluded constants. A formula whose requiring predicates admit no common
     * value is a candidate formula of no child. A formula that requires a constant
     * is never a candidate formula of the default child, since the default child
     * stands for a value of the operand that is none of the constants.
     *
     * @param candidateFormulas the candidate formulas at the grouped comparison
     * node
     * @return the candidate formulas of each constant child and of the default
     * child, with the fallback formulas of the node
     */
    CandidatesPerChild candidatesPerChild(BitSet candidateFormulas) {
        val requiringCandidates = admittedCandidates(candidateFormulas);
        val excludingCandidates = restrictToCandidates(excludingFormulas, candidateFormulas);

        val requiring = formulasRequiringConstants(candidateFormulas);
        val excluding = union(excludingCandidates.values());

        // Formulas that require no constant of this operand can be true for any
        // value, including a value that is none of the constants.
        val notRequiring = (BitSet) candidateFormulas.clone();
        notRequiring.andNot(requiring);

        val constants = new HashSet<Value>();
        constants.addAll(requiringCandidates.keySet());
        constants.addAll(excludingCandidates.keySet());

        val constantChildCandidates = new HashMap<Value, BitSet>();
        for (val constant : constants) {
            val members       = (BitSet) notRequiring.clone();
            val requiringHere = requiringCandidates.get(constant);
            if (requiringHere != null) {
                members.or(requiringHere);
            }
            val excludingHere = excludingCandidates.get(constant);
            if (excludingHere != null) {
                members.andNot(excludingHere);
            }
            // An excluded constant must own a child even when that child has no
            // candidate formulas, so the value leads there instead of to the default
            // child, where the formula with != would wrongly count as matching.
            if (!members.isEmpty() || excludingCandidates.containsKey(constant)) {
                constantChildCandidates.put(constant, members);
            }
        }

        // Default child: only formulas that require no constant can still be true.
        // Their exclusions hold for a value that is none of the constants.
        // notRequiring is not read after this point, so it is used directly.
        val defaultChildCandidates = notRequiring;

        // A formula is unconstrained only when it neither requires nor excludes a
        // constant of this operand. These formulas are the candidates of the error
        // child, and doesNotSplit compares them with all candidates.
        val unconstrainedFormulas = (BitSet) candidateFormulas.clone();
        unconstrainedFormulas.andNot(requiring);
        unconstrainedFormulas.andNot(excluding);

        // Every candidate formula with a grouped predicate of this group falls back
        // when the operand evaluates to an error. requiring is not read after this
        // point, so it is consumed in place.
        requiring.or(excluding);
        val errorFallbackFormulas = requiring;

        val invalidKeyFallbackFormulas = (BitSet) formulasUsingKeys.clone();
        invalidKeyFallbackFormulas.and(candidateFormulas);
        return new CandidatesPerChild(constantChildCandidates, defaultChildCandidates, unconstrainedFormulas,
                errorFallbackFormulas, invalidKeyFallbackFormulas);
    }

    private Map<Value, BitSet> admittedCandidates(BitSet candidateFormulas) {
        val admitted = restrictToCandidates(requiringFormulas, candidateFormulas);
        for (val entry : admitted.entrySet()) {
            val formulas = entry.getValue();
            for (var formula = formulas.nextSetBit(0); formula >= 0; formula = formulas.nextSetBit(formula + 1)) {
                if (!admits(formula, entry.getKey())) {
                    formulas.clear(formula);
                }
            }
        }
        admitted.values().removeIf(BitSet::isEmpty);
        return admitted;
    }

    private boolean admits(int formula, Value value) {
        for (val constants : requiredConstantsPerFormula.get(formula).values()) {
            if (!constants.contains(value)) {
                return false;
            }
        }
        return true;
    }

    private BitSet formulasRequiringConstants(BitSet candidateFormulas) {
        val result = new BitSet();
        for (val formula : requiredConstantsPerFormula.keySet()) {
            if (candidateFormulas.get(formula)) {
                result.set(formula);
            }
        }
        return result;
    }

    private static Map<Value, BitSet> restrictToCandidates(Map<Value, BitSet> source, BitSet candidateFormulas) {
        val restricted = new HashMap<Value, BitSet>();
        for (val entry : source.entrySet()) {
            val bits = (BitSet) entry.getValue().clone();
            bits.and(candidateFormulas);
            if (!bits.isEmpty()) {
                restricted.put(entry.getKey(), bits);
            }
        }
        return restricted;
    }

    private static BitSet union(Collection<BitSet> sets) {
        val result = new BitSet();
        for (val bits : sets) {
            result.or(bits);
        }
        return result;
    }

    /**
     * The candidate formulas of each child of a grouped comparison node, for the
     * candidate formulas at that node.
     *
     * @param constantChildCandidates per constant, the candidate formulas of its
     * child
     * @param defaultChildCandidates the candidate formulas of the default child
     * @param unconstrainedFormulas the candidate formulas without a grouped
     * predicate of this group, which are the candidate formulas of the error
     * child
     * @param errorFallbackFormulas the candidate formulas with a grouped predicate
     * of this group
     * @param invalidKeyFallbackFormulas the candidate formulas that use the operand
     * as an object key
     */
    record CandidatesPerChild(
            Map<Value, BitSet> constantChildCandidates,
            BitSet defaultChildCandidates,
            BitSet unconstrainedFormulas,
            BitSet errorFallbackFormulas,
            BitSet invalidKeyFallbackFormulas) {

        boolean doesNotSplit(BitSet candidateFormulas) {
            return constantChildCandidates.size() <= 1 && unconstrainedFormulas.equals(candidateFormulas);
        }
    }

}
