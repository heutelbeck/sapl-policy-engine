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

import io.sapl.compiler.index.smtdd.SmtddNode.PredicateNode;
import io.sapl.compiler.index.smtdd.SmtddNode.TerminalNode;
import lombok.val;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

import static java.lang.System.identityHashCode;

/**
 * Interns the terminal nodes and predicate nodes of an SMTDD for structural
 * sharing. Grouped comparison nodes are few and unique, so they are counted
 * here and not interned.
 */
class SmtddUniqueTable {

    private static final BitSet EMPTY_BITSET = new BitSet();

    static final TerminalNode EMPTY = new TerminalNode(EMPTY_BITSET);

    private final Map<TerminalNode, TerminalNode>      terminalNodes  = new HashMap<>();
    private final Map<PredicateNodeKey, PredicateNode> predicateNodes = new HashMap<>();
    private final BitSet                               positiveLevels = new BitSet();
    private final BitSet                               negativeLevels = new BitSet();

    private int groupedComparisonNodeCount;

    SmtddUniqueTable() {
        terminalNodes.put(EMPTY, EMPTY);
    }

    /**
     * Returns the canonical terminal node for the given matched formulas. Empty
     * bitsets always return the shared {@link #EMPTY} instance. Equal
     * bitsets are interned to the same object for identity-based caching.
     *
     * @param matchedFormulas the formulas that are true on the evaluation path
     * @return the interned terminal node
     */
    TerminalNode terminalNode(BitSet matchedFormulas) {
        if (matchedFormulas.isEmpty()) {
            return EMPTY;
        }
        val candidate = new TerminalNode(matchedFormulas);
        return terminalNodes.computeIfAbsent(candidate, k -> k);
    }

    /**
     * Returns the predicate node of a literal, which leads to {@code matched}
     * where its predicate is true, or where it is false if the literal is
     * negated. Both polarities route errors to EMPTY.
     *
     * @param level the level of the predicate in the evaluation order
     * @param matched terminal node reached when the literal holds
     * @param negated whether the literal is the negation of its predicate
     * @return the interned predicate node
     */
    SmtddNode literal(int level, TerminalNode matched, boolean negated) {
        if (negated) {
            negativeLevels.set(level);
            return predicateNode(level, EMPTY, matched, EMPTY);
        }
        positiveLevels.set(level);
        return predicateNode(level, matched, EMPTY, EMPTY);
    }

    /**
     * Returns the canonical predicate node for the given children.
     * Structurally equal predicate nodes are interned to the same instance. If
     * all three children are the same object, the redundant node is collapsed and
     * the shared child is returned directly, except at a level used in both
     * polarities. Both literal polarities route errors to EMPTY, so there even
     * identical children can hide an error. The evaluator records the error
     * fallback formulas for direct evaluation only when it visits the node.
     *
     * @param level the level of the predicate in the evaluation order
     * @param trueChild child when predicate is true
     * @param falseChild child when predicate is false
     * @param errorChild child when predicate errors
     * @return the interned predicate node, or the child if redundant
     */
    SmtddNode predicateNode(int level, SmtddNode trueChild, SmtddNode falseChild, SmtddNode errorChild) {
        if (trueChild == falseChild && falseChild == errorChild
                && !(positiveLevels.get(level) && negativeLevels.get(level))) {
            return trueChild;
        }
        return predicateNodes.computeIfAbsent(new PredicateNodeKey(level, trueChild, falseChild, errorChild),
                key -> new PredicateNode(level, trueChild, falseChild, errorChild));
    }

    /**
     * A predicate node by its level and the identity of its children. The children come
     * from this table, so equal children are the same node. Comparing them by
     * identity keeps a lookup from walking the whole diagram below them.
     */
    private record PredicateNodeKey(int level, SmtddNode trueChild, SmtddNode falseChild, SmtddNode errorChild) {

        @Override
        public boolean equals(Object other) {
            return other instanceof PredicateNodeKey(var otherLevel, var otherTrue, var otherFalse, var otherError)
                    && level == otherLevel && trueChild == otherTrue && falseChild == otherFalse
                    && errorChild == otherError;
        }

        @Override
        public int hashCode() {
            var hash = level;
            hash = 31 * hash + identityHashCode(trueChild);
            hash = 31 * hash + identityHashCode(falseChild);
            return 31 * hash + identityHashCode(errorChild);
        }
    }

    /**
     * Counts a grouped comparison node as a node of the diagram.
     */
    void countGroupedComparisonNode() {
        groupedComparisonNodeCount++;
    }

    /**
     * Returns the number of nodes of the diagram: the terminal nodes and
     * predicate nodes the table holds and the grouped comparison nodes it
     * counted. It includes the nodes of intermediate results that are in no
     * finished diagram.
     */
    int size() {
        return terminalNodes.size() + predicateNodes.size() + groupedComparisonNodeCount;
    }

}
