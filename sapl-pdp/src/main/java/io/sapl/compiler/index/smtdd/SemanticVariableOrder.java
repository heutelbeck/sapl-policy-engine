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

import io.sapl.api.model.*;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPureValue;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryValuePure;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.*;

/**
 * Analyzes predicates for semantic grouping opportunities.
 * <p>
 * Identifies the constant comparisons that share an operand (e.g.,
 * {@code subject.role == "doctor"}, {@code subject.role == "nurse"}). They
 * form a constant comparison group, which one grouped comparison node decides
 * by evaluating the operand once and looking up its value among the constants.
 * <p>
 * Every other predicate is an ungrouped predicate: a predicate that is no
 * constant comparison, a constant comparison whose group has fewer than two
 * constants, and a predicate that must not be grouped.
 */
@UtilityClass
public class SemanticVariableOrder {

    /**
     * The constant comparison groups and the ungrouped predicates of the
     * formulas.
     *
     * @param constantComparisonGroups the groups, sorted by their number of
     * constants descending
     * @param ungroupedPredicates the predicates in no group
     * @param formulasPerUngroupedPredicate per ungrouped predicate, the formulas
     * it occurs in
     */
    public record AnalysisResult(
            List<ConstantComparisonGroup> constantComparisonGroups,
            List<IndexPredicate> ungroupedPredicates,
            Map<IndexPredicate, List<Integer>> formulasPerUngroupedPredicate) {

        static final String REPORT_GROUPS_SUFFIX = " constant comparison groups";
        static final String REPORT_HEADER = "Predicate grouping: ";
        static final String REPORT_UNGROUPED = "Ungrouped predicates: ";

        /**
         * Renders a human-readable summary of the analysis for diagnostic logging.
         *
         * @return multi-line analysis report
         */
        String toAnalysisReport() {
            val report = new StringBuilder();
            report.append(REPORT_HEADER).append(constantComparisonGroups.size()).append(REPORT_GROUPS_SUFFIX)
                    .append('\n');
            for (var i = 0; i < constantComparisonGroups.size(); i++) {
                val group = constantComparisonGroups.get(i);
                report.append("  Group ").append(i).append(": hash=").append(group.getOperand().semanticHash())
                        .append(", ").append(group.getRequiringFormulas().size()).append(" required constants, ")
                        .append(group.getExcludingFormulas().size()).append(" excluded constants, ")
                        .append(group.constantCount()).append(" distinct constants\n");
            }
            report.append(REPORT_UNGROUPED).append(ungroupedPredicates.size()).append('\n');
            for (val pred : ungroupedPredicates) {
                val count     = formulasPerUngroupedPredicate.get(pred).size();
                val innerType = pred.operator().getClass().getSimpleName();
                report.append("  predicate hash=").append(pred.semanticHash()).append(" -> ").append(count)
                        .append(" formulas (").append(innerType).append(")\n");
            }
            return report.toString();
        }
    }

    /**
     * Groups the constant comparisons of all formulas by their operand. Every
     * predicate may be grouped.
     *
     * @param formulaPredicates for each formula index, the predicates it references
     * @return the constant comparison groups and the ungrouped predicates
     */
    public static AnalysisResult analyze(List<List<IndexPredicate>> formulaPredicates) {
        return analyze(formulaPredicates, Set.of());
    }

    /**
     * Groups the constant comparisons of all formulas by their operand.
     * <p>
     * Grouping treats a predicate as a conjunctive constraint of its formula: a
     * formula is a candidate formula only of the children whose constant
     * satisfies the predicate. That is sound only when the predicate sits in a
     * pure conjunctive position. A predicate listed in
     * {@code nonGroupablePredicates} also occurs under a disjunction or negation
     * somewhere and therefore stays an ungrouped predicate, where the formula
     * diagram represents the Boolean structure faithfully.
     *
     * @param formulaPredicates for each formula index, the predicates it references
     * @param nonGroupablePredicates predicates that must not be grouped
     * @return the constant comparison groups and the ungrouped predicates
     */
    public static AnalysisResult analyze(List<List<IndexPredicate>> formulaPredicates,
            Set<IndexPredicate> nonGroupablePredicates) {
        val groupsByOperandHash        = new HashMap<Long, ConstantComparisonGroup>();
        val ungroupedPredicateFormulas = new HashMap<IndexPredicate, List<Integer>>();

        // Put each predicate into its constant comparison group or keep it ungrouped.
        for (var formulaIndex = 0; formulaIndex < formulaPredicates.size(); formulaIndex++) {
            for (val predicate : formulaPredicates.get(formulaIndex)) {
                if (nonGroupablePredicates.contains(predicate)
                        || !classifyIntoGroup(predicate, formulaIndex, groupsByOperandHash)) {
                    ungroupedPredicateFormulas.computeIfAbsent(predicate, k -> new ArrayList<>()).add(formulaIndex);
                }
            }
        }

        // Keep groups with at least two distinct constants. The predicates of smaller
        // groups become ungrouped predicates.
        val constantComparisonGroups = pruneSmallGroups(groupsByOperandHash, formulaPredicates,
                ungroupedPredicateFormulas);
        constantComparisonGroups.sort(Comparator.comparingInt(ConstantComparisonGroup::constantCount).reversed());

        val ungroupedPredicates = new ArrayList<>(ungroupedPredicateFormulas.keySet());
        return new AnalysisResult(constantComparisonGroups, ungroupedPredicates, ungroupedPredicateFormulas);
    }

    private static ArrayList<ConstantComparisonGroup> pruneSmallGroups(
            Map<Long, ConstantComparisonGroup> groupsByOperandHash, List<List<IndexPredicate>> formulaPredicates,
            Map<IndexPredicate, List<Integer>> ungrouped) {
        val constantComparisonGroups = new ArrayList<ConstantComparisonGroup>();
        for (val group : groupsByOperandHash.values()) {
            if (group.constantCount() >= 2) {
                constantComparisonGroups.add(group);
            } else {
                moveToUngrouped(group, formulaPredicates, ungrouped);
            }
        }
        return constantComparisonGroups;
    }

    private static void moveToUngrouped(ConstantComparisonGroup group, List<List<IndexPredicate>> formulaPredicates,
            Map<IndexPredicate, List<Integer>> ungrouped) {
        for (val predicate : group.getGroupedPredicates()) {
            for (var formulaIndex = 0; formulaIndex < formulaPredicates.size(); formulaIndex++) {
                if (formulaPredicates.get(formulaIndex).contains(predicate)) {
                    ungrouped.computeIfAbsent(predicate, k -> new ArrayList<>()).add(formulaIndex);
                }
            }
        }
    }

    /**
     * Attempts to put a predicate into a constant comparison group. Returns true
     * if the predicate was grouped, false if it stays an ungrouped predicate.
     */
    private static boolean classifyIntoGroup(IndexPredicate predicate, int formulaIndex,
            Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        val operator = predicate.operator();
        if (operator instanceof BinaryPureValue pv) {
            return classifyBinaryPureValue(pv, pv.lp(), pv.rv(), predicate, formulaIndex, groupsByOperandHash);
        }
        if (operator instanceof BinaryValuePure vp) {
            return classifyBinaryValuePure(vp, vp.rp(), vp.lv(), predicate, formulaIndex, groupsByOperandHash);
        }
        return false;
    }

    private static boolean classifyBinaryPureValue(BinaryPureValue op, PureOperator pureOperand, Value constant,
            IndexPredicate predicate, int formulaIndex, Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        return switch (op.opType()) {
        case EQ -> addSingleConstant(pureOperand, constant, false, predicate, formulaIndex, groupsByOperandHash);
        case NE -> addSingleConstant(pureOperand, constant, true, predicate, formulaIndex, groupsByOperandHash);
        case IN -> addInConstants(pureOperand, constant, predicate, formulaIndex, groupsByOperandHash);
        default -> false;
        };
    }

    private static boolean classifyBinaryValuePure(BinaryValuePure op, PureOperator pureOperand, Value constant,
            IndexPredicate predicate, int formulaIndex, Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        // Note: for ValuePure, pureOperand=rp and constant=lv (swapped from source
        // order)
        // IN: constant IN pureOperator means collection is dynamic, so it is not
        // groupable.
        // HAS_ONE: constant has pureOperator means "is pureOp's result a key of
        // constant?", so it is groupable.
        return switch (op.opType()) {
        case EQ      -> addSingleConstant(pureOperand, constant, false, predicate, formulaIndex, groupsByOperandHash);
        case NE      -> addSingleConstant(pureOperand, constant, true, predicate, formulaIndex, groupsByOperandHash);
        case HAS_ONE -> addHasConstants(pureOperand, constant, predicate, formulaIndex, groupsByOperandHash);
        default      -> false;
        };
    }

    private static boolean addSingleConstant(PureOperator pureOperand, Value constant, boolean negated,
            IndexPredicate predicate, int formulaIndex, Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        val group = groupsByOperandHash.computeIfAbsent(pureOperand.semanticHash(),
                k -> new ConstantComparisonGroup(pureOperand));
        if (!group.getOperand().semanticEquals(pureOperand)) {
            return false;
        }
        if (negated) {
            group.addExcluded(constant, formulaIndex, predicate);
        } else {
            group.addRequired(constant, formulaIndex, predicate);
        }
        return true;
    }

    private static boolean addHasConstants(PureOperator pureOperand, Value container, IndexPredicate predicate,
            int formulaIndex, Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        if (!(container instanceof ObjectValue object) || object.keySet().isEmpty()) {
            return false;
        }
        // CONST has PureOp: the operator evaluates to a key, check against constant's
        // keys
        val group = groupsByOperandHash.computeIfAbsent(pureOperand.semanticHash(),
                k -> new ConstantComparisonGroup(pureOperand));
        if (!group.getOperand().semanticEquals(pureOperand)) {
            return false;
        }
        group.addKeys(object.keySet(), formulaIndex, predicate);
        return true;
    }

    private static boolean addInConstants(PureOperator pureOperand, Value collection, IndexPredicate predicate,
            int formulaIndex, Map<Long, ConstantComparisonGroup> groupsByOperandHash) {
        if (collection instanceof ArrayValue array) {
            if (array.isEmpty()) {
                return false;
            }
            val group = groupsByOperandHash.computeIfAbsent(pureOperand.semanticHash(),
                    k -> new ConstantComparisonGroup(pureOperand));
            if (!group.getOperand().semanticEquals(pureOperand)) {
                return false;
            }
            for (var i = 0; i < array.size(); i++) {
                group.addRequired(array.get(i), formulaIndex, predicate);
            }
            return true;
        }
        if (collection instanceof ObjectValue object) {
            if (object.values().isEmpty()) {
                return false;
            }
            val group = groupsByOperandHash.computeIfAbsent(pureOperand.semanticHash(),
                    k -> new ConstantComparisonGroup(pureOperand));
            if (!group.getOperand().semanticEquals(pureOperand)) {
                return false;
            }
            for (val value : object.values()) {
                group.addRequired(value, formulaIndex, predicate);
            }
            return true;
        }
        return false;
    }

}
