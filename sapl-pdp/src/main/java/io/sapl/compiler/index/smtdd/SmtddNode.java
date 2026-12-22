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

import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import lombok.val;

import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * A node in a Semantic Multi-Terminal Decision Diagram (SMTDD).
 * <p>
 * Three node types:
 * <ul>
 * <li>{@link TerminalNode}: ends an evaluation path and carries the matched
 * formulas</li>
 * <li>{@link GroupedComparisonNode}: decides a constant comparison group. It
 * evaluates the operand of the group once and selects the child by looking up
 * the value among the constants. This decides all grouped predicates of the
 * group with one evaluation and one lookup.</li>
 * <li>{@link PredicateNode}: decides one ungrouped predicate with a child for
 * true, false and error</li>
 * </ul>
 */
public sealed interface SmtddNode {

    int TRUE_CHILD  = 0;
    int FALSE_CHILD = 1;
    int ERROR_CHILD = 2;

    /**
     * Renders this SMTDD as an indented ASCII tree.
     *
     * @return multi-line tree representation
     */
    default String toTree() {
        return toTree(null);
    }

    /**
     * Renders this SMTDD as an indented ASCII tree with predicate labels
     * from the given evaluation order.
     *
     * @param order the evaluation order for the labels of the predicate nodes
     * (null uses level numbers)
     * @return multi-line tree representation
     */
    default String toTree(EvaluationOrder order) {
        val output  = new StringBuilder();
        val nodeIds = new IdentityHashMap<SmtddNode, Integer>();
        renderNode(this, "", true, "", output, nodeIds, order);
        return output.toString();
    }

    private static void renderNode(SmtddNode node, String prefix, boolean isLast, String edgeLabel,
            StringBuilder output, Map<SmtddNode, Integer> nodeIds, EvaluationOrder order) {
        val connector  = isLast ? "`-- " : "|-- ";
        val nextPrefix = prefix + (isLast ? "    " : "|   ");
        val label      = edgeLabel.isEmpty() ? "" : edgeLabel + " ";

        val existingId = nodeIds.get(node);
        if (existingId != null) {
            output.append(prefix).append(connector).append(label).append("-> #").append(existingId).append('\n');
            return;
        }

        val id = nodeIds.size();
        nodeIds.put(node, id);

        switch (node) {
        case TerminalNode(var matchedFormulas)                                                                                                                                     -> {
            if (matchedFormulas.isEmpty()) {
                output.append(prefix).append(connector).append(label).append('#').append(id).append(" EMPTY\n");
            } else {
                output.append(prefix).append(connector).append(label).append('#').append(id).append(" matched=")
                        .append(matchedFormulas).append('\n');
            }
        }
        case GroupedComparisonNode(int ignoredLevel, var operand, var constantChildren, var defaultChild, var errorChild, var ignoredErrorFallback, var ignoredInvalidKeyFallback) -> {
            output.append(prefix).append(connector).append(label).append('#').append(id).append(" GROUP(hash=")
                    .append(operand.semanticHash()).append(", ").append(constantChildren.size())
                    .append(" constants)\n");
            var childIndex = 0;
            for (val entry : constantChildren.entrySet()) {
                val childLabel  = "=" + entry.getKey() + ":";
                val childIsLast = childIndex == constantChildren.size() - 1 && defaultChild == errorChild;
                renderNode(entry.getValue(), nextPrefix, childIsLast && defaultChild == SmtddUniqueTable.EMPTY,
                        childLabel, output, nodeIds, order);
                childIndex++;
            }
            if (defaultChild != SmtddUniqueTable.EMPTY || defaultChild != errorChild) {
                renderNode(defaultChild, nextPrefix, defaultChild == errorChild, "default:", output, nodeIds, order);
            }
            if (defaultChild != errorChild) {
                renderNode(errorChild, nextPrefix, true, "error:", output, nodeIds, order);
            }
        }
        case PredicateNode(int level, var trueChild, var falseChild, var errorChild)                                                                                               -> {
            val predicateLabel = order != null ? "p" + order.predicateAt(level).semanticHash() : "level" + level;
            output.append(prefix).append(connector).append(label).append('#').append(id).append(' ')
                    .append(predicateLabel).append("?\n");
            renderNode(trueChild, nextPrefix, false, "T:", output, nodeIds, order);
            renderNode(falseChild, nextPrefix, false, "F:", output, nodeIds, order);
            renderNode(errorChild, nextPrefix, true, "E:", output, nodeIds, order);
        }
        }
    }

    /**
     * Ends an evaluation path.
     *
     * @param matchedFormulas the formulas that are true after the results on the
     * evaluation path to this node
     */
    record TerminalNode(BitSet matchedFormulas) implements SmtddNode {

        boolean isEmpty() {
            return matchedFormulas.isEmpty();
        }
    }

    /**
     * Decides a constant comparison group. Evaluates the operand of the group
     * once and selects the child by looking up the value among the constants.
     *
     * @param level the level of the operand in the evaluation order
     * @param operand the operand of the group, evaluated once
     * @param constantChildren the child for each constant
     * @param defaultChild child when the value of the operand equals no constant
     * @param errorChild child when the operand evaluates to an error. It decides
     * the formulas without a grouped predicate of this group.
     * @param errorFallbackFormulas the formulas with a grouped predicate of this
     * group. They fall back to direct evaluation when the operand evaluates to an
     * error.
     * @param invalidKeyFallbackFormulas the formulas that use the operand as an
     * object key. They fall back to direct evaluation when the value of the
     * operand cannot be a key.
     */
    record GroupedComparisonNode(
            int level,
            PureOperator operand,
            Map<Value, SmtddNode> constantChildren,
            SmtddNode defaultChild,
            SmtddNode errorChild,
            BitSet errorFallbackFormulas,
            BitSet invalidKeyFallbackFormulas) implements SmtddNode {}

    /**
     * Decides one ungrouped predicate.
     *
     * @param level the level of the predicate in the evaluation order
     * @param trueChild child when predicate is true
     * @param falseChild child when predicate is false
     * @param errorChild child when predicate errors
     */
    record PredicateNode(int level, SmtddNode trueChild, SmtddNode falseChild, SmtddNode errorChild)
            implements SmtddNode {}

}
