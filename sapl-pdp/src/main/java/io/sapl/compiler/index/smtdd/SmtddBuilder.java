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
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.index.IndexSizeLimitExceededException;
import io.sapl.compiler.index.smtdd.ConstantComparisonGroup.CandidatesPerChild;
import io.sapl.compiler.index.smtdd.SmtddNode.*;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;

import static io.sapl.compiler.index.smtdd.SmtddNode.*;

/**
 * Builds an SMTDD from the formulas along an evaluation order.
 * <p>
 * Construction:
 * <ol>
 * <li>Build the formula diagram of each formula over its ungrouped
 * predicates.</li>
 * <li>For each level of an operand, in the evaluation order, build a grouped
 * comparison node. Each child receives the candidate formulas that can still
 * be true for its constant. A formula without a grouped predicate of the
 * group is a candidate formula of every child.</li>
 * <li>After the last operand, merge the formula diagrams of the candidate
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
     * @param order the evaluation order of the operands and the ungrouped
     * predicates of the formulas
     * @param formulas the formulas, at their formula index
     * @param maxIndexNodes maximum number of terminal nodes, predicate nodes and
     * grouped comparison nodes created while building (0 = unlimited)
     * @param maxIndexDepth maximum length of an evaluation path, counted as the
     * grouped comparison nodes on it plus the ungrouped predicates of the
     * candidate formulas below them
     * @return the root SMTDD node
     * @throws IndexSizeLimitExceededException if the node count exceeds its limit
     * or an evaluation path may be longer than the depth limit
     */
    public static SmtddNode build(EvaluationOrder order, List<BooleanFormula> formulas, int maxIndexNodes,
            int maxIndexDepth) {

        val formulaCount = formulas.size();
        val table        = new SmtddUniqueTable();

        log.debug("SMTDD: building {} formula diagrams ({} ungrouped predicates)", formulaCount,
                order.size() - order.operandCount());
        val formulaDiagrams = new ArrayList<SmtddNode>(formulaCount);
        val formulaLevels   = new ArrayList<BitSet>(formulaCount);
        for (var i = 0; i < formulaCount; i++) {
            val levels = new BitSet();
            collectLevels(order, formulas.get(i), levels);
            checkDepth(levels.cardinality(), maxIndexDepth);
            formulaLevels.add(levels);
            formulaDiagrams.add(buildFormulaDiagram(table, order, formulas.get(i), i));
        }
        log.debug("SMTDD: formula diagrams built ({} nodes in table)", table.size());

        val allFormulas = new BitSet(formulaCount);
        allFormulas.set(0, formulaCount);

        val diagrams = new FormulaDiagrams(formulaDiagrams, formulaLevels, table);
        val root     = buildGroupedComparisonNodes(order, allFormulas, diagrams, maxIndexNodes, maxIndexDepth);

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

    // The nodes whose children are still built are held in a list and not on the call
    // stack. The stack in use grows neither with the number of operands nor with the number
    // of grouped comparison nodes below each other.
    private static SmtddNode buildGroupedComparisonNodes(EvaluationOrder order, BitSet candidateFormulas,
            FormulaDiagrams diagrams, int maxIndexNodes, int maxIndexDepth) {
        val table     = diagrams.table();
        val openNodes = new ArrayDeque<OpenGroupedComparisonNode>();
        var built     = descendToMergedFormulaDiagrams(order, 0, candidateFormulas, openNodes, diagrams, maxIndexNodes,
                maxIndexDepth);
        while (!openNodes.isEmpty()) {
            val parent = openNodes.peek();
            if (parent.accept(built)) {
                built = descendToMergedFormulaDiagrams(order, parent.level + 1, parent.awaitedCandidateFormulas(),
                        openNodes, diagrams, maxIndexNodes, maxIndexDepth);
            } else {
                openNodes.pop();
                table.countGroupedComparisonNode();
                checkNodeCount(table, maxIndexNodes);
                built = parent.toNode();
            }
        }
        return built;
    }

    // Opens a grouped comparison node for every group from the level on that splits the
    // candidate formulas, continues each time with its first child, and merges the formula
    // diagrams of the candidate formulas that are left after the last group. The open nodes
    // are the grouped comparison nodes above the result.
    private static SmtddNode descendToMergedFormulaDiagrams(EvaluationOrder order, int fromLevel,
            BitSet fromCandidateFormulas, Deque<OpenGroupedComparisonNode> openNodes, FormulaDiagrams diagrams,
            int maxIndexNodes, int maxIndexDepth) {
        var candidateFormulas = fromCandidateFormulas;
        for (var level = fromLevel; level < order.operandCount(); level++) {
            val group              = order.groupAt(level);
            val candidatesPerChild = group.candidatesPerChild(candidateFormulas);
            if (!candidatesPerChild.doesNotSplit(candidateFormulas)) {
                // Every evaluation path through the node is at least this long, so a diagram
                // that is refused here would be refused below the node as well.
                checkDepth(openNodes.size() + 1, maxIndexDepth);
                log.debug("SMTDD: grouped comparison node (level {} of {} operands): {} constants", level,
                        order.operandCount(), candidatesPerChild.constantChildCandidates().size());
                val openNode = new OpenGroupedComparisonNode(level, group.getOperand(), candidatesPerChild);
                openNodes.push(openNode);
                candidateFormulas = openNode.awaitedCandidateFormulas();
            }
        }
        return mergeFormulaDiagrams(candidateFormulas, openNodes.size(), diagrams, maxIndexNodes, maxIndexDepth);
    }

    // A child that is not built yet, with the place its diagram goes to.
    private record PendingChild(BitSet candidateFormulas, Consumer<SmtddNode> place) {}

    // A grouped comparison node whose children are not all built. The children of the
    // constants are built first, then the default child, then the error child.
    private static final class OpenGroupedComparisonNode {

        private final int                   level;
        private final PureOperator          operand;
        private final CandidatesPerChild    candidatesPerChild;
        private final Deque<PendingChild>   remainingChildren;
        private final Map<Value, SmtddNode> constantChildren = new HashMap<>();
        private SmtddNode                   defaultChild     = SmtddUniqueTable.EMPTY;
        private SmtddNode                   errorChild       = SmtddUniqueTable.EMPTY;
        private PendingChild                awaitedChild;

        OpenGroupedComparisonNode(int level, PureOperator operand, CandidatesPerChild candidatesPerChild) {
            this.level              = level;
            this.operand            = operand;
            this.candidatesPerChild = candidatesPerChild;
            // One child per constant, the default child and possibly the error child.
            this.remainingChildren = new ArrayDeque<>(candidatesPerChild.constantChildCandidates().size() + 2);
            for (val entry : candidatesPerChild.constantChildCandidates().entrySet()) {
                remainingChildren
                        .add(new PendingChild(entry.getValue(), child -> constantChildren.put(entry.getKey(), child)));
            }
            remainingChildren.add(new PendingChild(candidatesPerChild.defaultChildCandidates(), child -> {
                defaultChild = child;
                errorChild   = child;
            }));
            // An error of the operand takes every formula that compares it out of the
            // diagram. The error child decides the formulas that do not compare it. A
            // formula that only excludes constants is a candidate of the default child
            // and none of the error child, so the two differ where such a formula exists.
            if (!candidatesPerChild.unconstrainedFormulas().equals(candidatesPerChild.defaultChildCandidates())) {
                remainingChildren
                        .add(new PendingChild(candidatesPerChild.unconstrainedFormulas(), child -> errorChild = child));
            }
            awaitedChild = remainingChildren.remove();
        }

        BitSet awaitedCandidateFormulas() {
            return awaitedChild.candidateFormulas();
        }

        // Takes the diagram of the child that was built. Returns whether a further child
        // is to be built, which is then the awaited one.
        boolean accept(SmtddNode child) {
            awaitedChild.place().accept(child);
            if (remainingChildren.isEmpty()) {
                return false;
            }
            awaitedChild = remainingChildren.remove();
            return true;
        }

        SmtddNode toNode() {
            return new GroupedComparisonNode(level, operand, constantChildren, defaultChild, errorChild,
                    candidatesPerChild.errorFallbackFormulas(), candidatesPerChild.invalidKeyFallbackFormulas());
        }
    }

    private static SmtddNode mergeFormulaDiagrams(BitSet candidateFormulas, int nodesOnPath, FormulaDiagrams diagrams,
            int maxIndexNodes, int maxIndexDepth) {
        val levels = new BitSet();
        for (var formulaIndex = candidateFormulas.nextSetBit(0); formulaIndex >= 0; formulaIndex = candidateFormulas
                .nextSetBit(formulaIndex + 1)) {
            levels.or(diagrams.formulaLevels().get(formulaIndex));
        }
        checkDepth(nodesOnPath + levels.cardinality(), maxIndexDepth);

        if (candidateFormulas.isEmpty()) {
            return SmtddUniqueTable.EMPTY;
        }

        log.debug("SMTDD: merging the formula diagrams of {} candidate formulas", candidateFormulas.cardinality());

        val       table  = diagrams.table();
        val       cache  = new IdentityHashMap<SmtddNode, IdentityHashMap<SmtddNode, SmtddNode>>();
        SmtddNode merged = null;
        for (var formulaIndex = candidateFormulas.nextSetBit(0); formulaIndex >= 0; formulaIndex = candidateFormulas
                .nextSetBit(formulaIndex + 1)) {
            if (merged == null) {
                merged = diagrams.formulaDiagrams().get(formulaIndex);
            } else {
                merged = merge(table, merged, diagrams.formulaDiagrams().get(formulaIndex), cache);
                checkNodeCount(table, maxIndexNodes);
            }
        }
        return merged;
    }

    // An evaluation path evaluates the grouped comparison nodes on it and then each ungrouped
    // predicate of the candidate formulas at most once, so it is at most as long as their sum.
    // The sum is an upper bound. A diagram within the limit has no longer evaluation path. A
    // refused diagram may have had only shorter ones. Building and merging a formula diagram
    // take stack for every level.
    private static void checkDepth(int depth, int maxIndexDepth) {
        if (depth > maxIndexDepth) {
            throw IndexSizeLimitExceededException.forDepth(depth, maxIndexDepth);
        }
    }

    // The table counts the nodes of intermediate results too, so its size is an upper bound
    // of the nodes of the finished diagram.
    private static void checkNodeCount(SmtddUniqueTable table, int maxIndexNodes) {
        if (maxIndexNodes > 0 && table.size() > maxIndexNodes) {
            throw new IndexSizeLimitExceededException(table.size(), maxIndexNodes);
        }
    }

    private static void collectLevels(EvaluationOrder order, BooleanFormula formula, BitSet levels) {
        switch (formula) {
        case Constant ignored    -> { /* decides no predicate */ }
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level != EvaluationOrder.NO_LEVEL) {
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

        val cached = cachedResult(cache, left, right);
        if (cached != null) {
            return cached;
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

    private static SmtddNode buildFormulaDiagram(SmtddUniqueTable table, EvaluationOrder order, BooleanFormula formula,
            int formulaIndex) {
        val formulaTag = new BitSet();
        formulaTag.set(formulaIndex);
        val matched = table.terminalNode(formulaTag);
        return buildDiagram(table, order, formula, matched);
    }

    private static SmtddNode buildDiagram(SmtddUniqueTable table, EvaluationOrder order, BooleanFormula formula,
            TerminalNode matched) {
        return switch (formula) {
        case Constant(var value) -> value ? matched : SmtddUniqueTable.EMPTY;
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level == EvaluationOrder.NO_LEVEL) {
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

    private static SmtddNode buildDiagramNot(SmtddUniqueTable table, EvaluationOrder order, BooleanFormula operand,
            TerminalNode matched) {
        return switch (operand) {
        case Constant(var value) -> value ? SmtddUniqueTable.EMPTY : matched;
        case Atom(var predicate) -> {
            val level = order.levelOf(predicate);
            if (level == EvaluationOrder.NO_LEVEL) {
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
