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

import io.sapl.api.model.BooleanFormula;
import io.sapl.api.model.BooleanFormula.*;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.index.IndexSizeLimitExceededException;
import io.sapl.compiler.index.smtdd.SemanticVariableOrder.AnalysisResult;
import io.sapl.compiler.index.smtdd.SmtddNode.*;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.*;

import static io.sapl.compiler.index.smtdd.SmtddNode.*;

/**
 * Builds an SMTDD from the grouped and ungrouped predicates of the formulas.
 * <p>
 * Construction:
 * <ol>
 * <li>Build the formula diagram of each formula over its ungrouped
 * predicates.</li>
 * <li>For each constant comparison group, in the order of the groups, build a
 * grouped comparison node. Each child receives the candidate formulas that can
 * still be true for its constant. A formula without a grouped predicate of the
 * group is a candidate formula of every child.</li>
 * <li>After the last group, merge the formula diagrams of the candidate
 * formulas.</li>
 * </ol>
 */
@Slf4j
@UtilityClass
public class SmtddBuilder {

    static final String ERROR_GROUPED_COMPARISON_NODE_IN_MERGE = "A grouped comparison node was encountered in a merge of formula diagrams.";

    /**
     * Builds the SMTDD of the given formulas.
     *
     * @param analysis the constant comparison groups and the ungrouped predicates
     * of the formulas
     * @param formulas the formulas, at their formula index
     * @param maxIndexNodes maximum allowed nodes (0 = unlimited)
     * @param maxIndexDepth maximum number of predicates one decision diagram
     * decides
     * @return the root SMTDD node
     * @throws IndexSizeLimitExceededException if the node count exceeds its limit
     * or a diagram decides more predicates than the depth limit
     */
    public static SmtddNode build(AnalysisResult analysis, List<BooleanFormula> formulas, int maxIndexNodes,
            int maxIndexDepth) {

        val constantComparisonGroups = analysis.constantComparisonGroups();
        val formulaCount             = formulas.size();

        val binaryOrder = buildBinaryVariableOrder(analysis);
        val table       = new SmtddUniqueTable();

        log.debug("SMTDD: building {} formula diagrams ({} ungrouped predicates)", formulaCount, binaryOrder.size());
        val formulaDiagrams = new ArrayList<SmtddNode>(formulaCount);
        val formulaLevels   = new ArrayList<BitSet>(formulaCount);
        for (var i = 0; i < formulaCount; i++) {
            val levels = new BitSet();
            collectLevels(binaryOrder, formulas.get(i), levels);
            checkDepth(levels, maxIndexDepth);
            formulaLevels.add(levels);
            formulaDiagrams.add(buildFormulaDiagram(table, binaryOrder, formulas.get(i), i));
        }
        log.debug("SMTDD: formula diagrams built ({} nodes in table)", table.size());

        val allFormulas = new BitSet(formulaCount);
        allFormulas.set(0, formulaCount);

        val diagrams = new FormulaDiagrams(formulaDiagrams, formulaLevels, table);
        val root     = buildGroupedComparisonNodes(constantComparisonGroups, 0, allFormulas, diagrams, maxIndexNodes,
                maxIndexDepth);

        log.debug("SMTDD: construction complete ({} nodes in table)", table.size());
        return root;
    }

    /**
     * The formula diagram of each formula, the levels of the predicates each
     * formula diagram decides, and the table their nodes come from.
     */
    private record FormulaDiagrams(
            List<SmtddNode> formulaDiagrams,
            List<BitSet> formulaLevels,
            SmtddUniqueTable table) {}

    private static SmtddNode buildGroupedComparisonNodes(List<ConstantComparisonGroup> groups, int groupIndex,
            BitSet candidateFormulas, FormulaDiagrams diagrams, int maxIndexNodes, int maxIndexDepth) {

        if (groupIndex >= groups.size()) {
            return mergeFormulaDiagrams(candidateFormulas, diagrams, maxIndexNodes, maxIndexDepth);
        }

        val group              = groups.get(groupIndex);
        val candidatesPerChild = group.candidatesPerChild(candidateFormulas);

        if (candidatesPerChild.doesNotSplit(candidateFormulas)) {
            return buildGroupedComparisonNodes(groups, groupIndex + 1, candidateFormulas, diagrams, maxIndexNodes,
                    maxIndexDepth);
        }

        log.debug("SMTDD: grouped comparison node (group {}/{}): {} constants", groupIndex + 1, groups.size(),
                candidatesPerChild.constantChildCandidates().size());

        val constantChildren = new HashMap<Value, SmtddNode>();
        for (val entry : candidatesPerChild.constantChildCandidates().entrySet()) {
            constantChildren.put(entry.getKey(), buildGroupedComparisonNodes(groups, groupIndex + 1, entry.getValue(),
                    diagrams, maxIndexNodes, maxIndexDepth));
        }

        val defaultChild = buildGroupedComparisonNodes(groups, groupIndex + 1,
                candidatesPerChild.defaultChildCandidates(), diagrams, maxIndexNodes, maxIndexDepth);

        return new GroupedComparisonNode(group.getOperand(), constantChildren, defaultChild, defaultChild,
                candidatesPerChild.errorFallbackFormulas(), candidatesPerChild.invalidKeyFallbackFormulas());
    }

    private static SmtddNode mergeFormulaDiagrams(BitSet candidateFormulas, FormulaDiagrams diagrams, int maxIndexNodes,
            int maxIndexDepth) {
        if (candidateFormulas.isEmpty()) {
            return SmtddUniqueTable.EMPTY;
        }

        log.debug("SMTDD: merging the formula diagrams of {} candidate formulas", candidateFormulas.cardinality());

        val levels = new BitSet();
        for (var formulaIndex = candidateFormulas.nextSetBit(0); formulaIndex >= 0; formulaIndex = candidateFormulas
                .nextSetBit(formulaIndex + 1)) {
            levels.or(diagrams.formulaLevels().get(formulaIndex));
        }
        checkDepth(levels, maxIndexDepth);

        val       table  = diagrams.table();
        val       cache  = new IdentityHashMap<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>>();
        SmtddNode merged = null;
        for (var formulaIndex = candidateFormulas.nextSetBit(0); formulaIndex >= 0; formulaIndex = candidateFormulas
                .nextSetBit(formulaIndex + 1)) {
            if (merged == null) {
                merged = diagrams.formulaDiagrams().get(formulaIndex);
            } else {
                merged = merge(table, merged, diagrams.formulaDiagrams().get(formulaIndex), cache);
                if (maxIndexNodes > 0 && table.size() > maxIndexNodes) {
                    throw new IndexSizeLimitExceededException(table.size(), maxIndexNodes);
                }
            }
        }
        return merged;
    }

    // A diagram decides each of its predicates at most once on an evaluation path, so its
    // depth is at most the number of predicates of its formulas. Building and merging it
    // take stack for every level.
    private static void checkDepth(BitSet levels, int maxIndexDepth) {
        val depth = levels.cardinality();
        if (depth > maxIndexDepth) {
            throw IndexSizeLimitExceededException.forDepth(depth, maxIndexDepth);
        }
    }

    private static void collectLevels(BinaryVariableOrder order, BooleanFormula formula, BitSet levels) {
        switch (formula) {
        case Constant ignored    -> { /* decides no predicate */ }
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level >= 0) {
                levels.set(level);
            }
        }
        case Not(var operand)    -> collectLevels(order, operand, levels);
        case Or(var operands)    -> operands.forEach(operand -> collectLevels(order, operand, levels));
        case And(var operands)   -> operands.forEach(operand -> collectLevels(order, operand, levels));
        }
    }

    private static SmtddNode merge(SmtddUniqueTable table, SmtddNode left, SmtddNode right,
            Map<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>> cache) {
        if (left == right) {
            return left;
        }
        if (left == SmtddUniqueTable.EMPTY) {
            return right;
        }
        if (right == SmtddUniqueTable.EMPTY) {
            return left;
        }

        val innerMap = cache.get(left);
        if (innerMap != null) {
            val cached = innerMap.get(right);
            if (cached != null) {
                return cached;
            }
        }

        val result = computeMerge(table, left, right, cache);
        cache.computeIfAbsent(left, k -> new IdentityHashMap<>()).put(right, result);
        return result;
    }

    private static SmtddNode computeMerge(SmtddUniqueTable table, SmtddNode left, SmtddNode right,
            Map<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>> cache) {
        if (left instanceof TerminalNode(BitSet matchedLeft) && right instanceof TerminalNode(BitSet matchedRight)) {
            val combined = (BitSet) matchedLeft.clone();
            combined.or(matchedRight);
            return table.terminalNode(combined);
        }

        val topLevel      = Math.min(levelOf(left), levelOf(right));
        val leftChildren  = childrenAt(left, topLevel);
        val rightChildren = childrenAt(right, topLevel);

        val trueChild  = merge(table, leftChildren[TRUE_CHILD], rightChildren[TRUE_CHILD], cache);
        val falseChild = merge(table, leftChildren[FALSE_CHILD], rightChildren[FALSE_CHILD], cache);
        val errorChild = merge(table, leftChildren[ERROR_CHILD], rightChildren[ERROR_CHILD], cache);

        return table.predicateNode(topLevel, trueChild, falseChild, errorChild);
    }

    private static SmtddNode buildFormulaDiagram(SmtddUniqueTable table, BinaryVariableOrder order,
            BooleanFormula formula, int formulaIndex) {
        val formulaTag = new BitSet();
        formulaTag.set(formulaIndex);
        val matched = table.terminalNode(formulaTag);
        return buildDiagram(table, order, formula, matched);
    }

    private static SmtddNode buildDiagram(SmtddUniqueTable table, BinaryVariableOrder order, BooleanFormula formula,
            TerminalNode matched) {
        return switch (formula) {
        case Constant(var value) -> value ? matched : SmtddUniqueTable.EMPTY;
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level < 0) {
                // A grouped predicate has no level. Its grouped comparison node decides it,
                // and below the child for its constant it is true.
                yield matched;
            }
            yield table.literal(level, matched, false);
        }
        case Not(var operand)    -> buildDiagramNot(table, order, operand, matched);
        case Or(var operands)    -> {
            var result = buildDiagram(table, order, operands.getFirst(), matched);
            for (var i = 1; i < operands.size(); i++) {
                result = or(table, result, buildDiagram(table, order, operands.get(i), matched));
            }
            yield result;
        }
        case And(var operands)   -> {
            var result = buildDiagram(table, order, operands.getFirst(), matched);
            for (var i = 1; i < operands.size(); i++) {
                result = and(table, result, buildDiagram(table, order, operands.get(i), matched));
            }
            yield result;
        }
        };
    }

    private static SmtddNode buildDiagramNot(SmtddUniqueTable table, BinaryVariableOrder order, BooleanFormula operand,
            TerminalNode matched) {
        return switch (operand) {
        case Constant(var value) -> value ? SmtddUniqueTable.EMPTY : matched;
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level < 0) {
                // A negated grouped predicate is false below the child for its constant.
                yield SmtddUniqueTable.EMPTY;
            }
            yield table.literal(level, matched, true);
        }
        case Not(var inner)      -> buildDiagram(table, order, inner, matched);
        case Or(var operands)    -> {
            var result = buildDiagramNot(table, order, operands.getFirst(), matched);
            for (var i = 1; i < operands.size(); i++) {
                result = and(table, result, buildDiagramNot(table, order, operands.get(i), matched));
            }
            yield result;
        }
        case And(var operands)   -> {
            var result = buildDiagramNot(table, order, operands.getFirst(), matched);
            for (var i = 1; i < operands.size(); i++) {
                result = or(table, result, buildDiagramNot(table, order, operands.get(i), matched));
            }
            yield result;
        }
        };
    }

    private static SmtddNode or(SmtddUniqueTable table, SmtddNode left, SmtddNode right) {
        return or(table, left, right, new IdentityHashMap<>());
    }

    // Both operands share subdiagrams, for example where the false and the error child of a
    // predicate node are the same node. The cache answers a pair that was already combined, so the
    // work grows with the number of distinct pairs and not with the number of paths.
    private static SmtddNode or(SmtddUniqueTable table, SmtddNode left, SmtddNode right,
            Map<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>> cache) {
        if (left == right) {
            return left;
        }
        if (left == SmtddUniqueTable.EMPTY) {
            return right;
        }
        if (right == SmtddUniqueTable.EMPTY) {
            return left;
        }
        if (left instanceof TerminalNode t && !t.isEmpty()) {
            return left;
        }
        if (right instanceof TerminalNode t && !t.isEmpty()) {
            return right;
        }
        val cached = cachedResult(cache, left, right);
        if (cached != null) {
            return cached;
        }

        val topLevel      = Math.min(levelOf(left), levelOf(right));
        val leftChildren  = childrenAt(left, topLevel);
        val rightChildren = childrenAt(right, topLevel);

        val result = table.predicateNode(topLevel,
                or(table, leftChildren[TRUE_CHILD], rightChildren[TRUE_CHILD], cache),
                or(table, leftChildren[FALSE_CHILD], rightChildren[FALSE_CHILD], cache),
                or(table, leftChildren[ERROR_CHILD], rightChildren[ERROR_CHILD], cache));
        cache.computeIfAbsent(left, k -> new IdentityHashMap<>()).put(right, result);
        return result;
    }

    private static SmtddNode and(SmtddUniqueTable table, SmtddNode left, SmtddNode right) {
        return and(table, left, right, new IdentityHashMap<>());
    }

    private static SmtddNode and(SmtddUniqueTable table, SmtddNode left, SmtddNode right,
            Map<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>> cache) {
        if (left == right) {
            return left;
        }
        if (left == SmtddUniqueTable.EMPTY || right == SmtddUniqueTable.EMPTY) {
            return SmtddUniqueTable.EMPTY;
        }
        if (left instanceof TerminalNode t && !t.isEmpty()) {
            return right;
        }
        if (right instanceof TerminalNode t && !t.isEmpty()) {
            return left;
        }
        val cached = cachedResult(cache, left, right);
        if (cached != null) {
            return cached;
        }

        val topLevel      = Math.min(levelOf(left), levelOf(right));
        val leftChildren  = childrenAt(left, topLevel);
        val rightChildren = childrenAt(right, topLevel);

        val result = table.predicateNode(topLevel,
                and(table, leftChildren[TRUE_CHILD], rightChildren[TRUE_CHILD], cache),
                and(table, leftChildren[FALSE_CHILD], rightChildren[FALSE_CHILD], cache),
                and(table, leftChildren[ERROR_CHILD], rightChildren[ERROR_CHILD], cache));
        cache.computeIfAbsent(left, k -> new IdentityHashMap<>()).put(right, result);
        return result;
    }

    private static @Nullable SmtddNode cachedResult(Map<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>> cache,
            SmtddNode left, SmtddNode right) {
        val resultsOfLeft = cache.get(left);
        return resultsOfLeft == null ? null : resultsOfLeft.get(right);
    }

    private static BinaryVariableOrder buildBinaryVariableOrder(AnalysisResult analysis) {
        val predicates           = analysis.ungroupedPredicates();
        val formulasPerPredicate = analysis.formulasPerUngroupedPredicate();
        return new BinaryVariableOrder(predicates, formulasPerPredicate);
    }

    private static int levelOf(SmtddNode node) {
        return switch (node) {
        case TerminalNode ignored          -> Integer.MAX_VALUE;
        case PredicateNode predicateNode   -> predicateNode.level();
        case GroupedComparisonNode ignored -> throw new SaplCompilerException(ERROR_GROUPED_COMPARISON_NODE_IN_MERGE);
        };
    }

    private static SmtddNode[] childrenAt(SmtddNode node, int level) {
        if (node instanceof PredicateNode(int nodeLevel, SmtddNode trueChild, SmtddNode falseChild, SmtddNode errorChild)
                && nodeLevel == level) {
            return new SmtddNode[] { trueChild, falseChild, errorChild };
        }
        return new SmtddNode[] { node, node, node };
    }

}
