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

import io.sapl.api.model.Value;
import io.sapl.compiler.index.smtdd.SmtddNode.GroupedComparisonNode;
import io.sapl.compiler.index.smtdd.SmtddNode.PredicateNode;
import io.sapl.compiler.index.smtdd.SmtddNode.TerminalNode;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.HashMap;

import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.bitsetOf;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.stubOperand;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SMTDD node types and unique table")
class SmtddNodeAndUniqueTableTests {

    @Nested
    @DisplayName("TerminalNode")
    class TerminalNodeTests {

        @Test
        @DisplayName("empty terminal node reports isEmpty true")
        void whenEmptyThenIsEmpty() {
            assertThat(SmtddUniqueTable.EMPTY.isEmpty()).isTrue();
        }

        @Test
        @DisplayName("terminal node with matched formulas reports isEmpty false")
        void whenBitsSetThenNotEmpty() {
            val bits = new BitSet();
            bits.set(3);
            assertThat(new TerminalNode(bits).isEmpty()).isFalse();
        }

        @Test
        @DisplayName("terminal nodes with the same matched formulas are equal")
        void whenSameBitsThenEqual() {
            val bitsA = new BitSet();
            bitsA.set(1);
            val bitsB = new BitSet();
            bitsB.set(1);
            assertThat(new TerminalNode(bitsA)).isEqualTo(new TerminalNode(bitsB));
        }
    }

    @Nested
    @DisplayName("UniqueTable")
    class UniqueTableTests {

        @Test
        @DisplayName("empty terminal node interned to shared instance")
        void whenEmptyTerminalNodeThenSameInstance() {
            val table = new SmtddUniqueTable();
            assertThat(table.terminalNode(new BitSet())).isSameAs(SmtddUniqueTable.EMPTY);
        }

        @Test
        @DisplayName("terminal nodes with the same matched formulas interned to same instance")
        void whenSameBitsThenSameInstance() {
            val table = new SmtddUniqueTable();
            val bitsA = new BitSet();
            bitsA.set(5);
            val bitsB = new BitSet();
            bitsB.set(5);
            assertThat(table.terminalNode(bitsA)).isSameAs(table.terminalNode(bitsB));
        }

        @Test
        @DisplayName("predicate nodes with same structure interned")
        void whenSamePredicateNodeThenSameInstance() {
            val table   = new SmtddUniqueTable();
            val matched = table.terminalNode(bitsetOf(0));
            val empty   = SmtddUniqueTable.EMPTY;
            val first   = table.predicateNode(0, matched, empty, empty);
            val second  = table.predicateNode(0, matched, empty, empty);
            assertThat(first).isSameAs(second);
        }

        @Test
        @DisplayName("redundant predicate node collapses to child")
        void whenAllChildrenSameThenCollapsed() {
            val table   = new SmtddUniqueTable();
            val matched = table.terminalNode(bitsetOf(0));
            val result  = table.predicateNode(0, matched, matched, matched);
            assertThat(result).isSameAs(matched);
        }

        @Test
        @DisplayName("different children create a predicate node")
        void whenDifferentChildrenThenPredicateNode() {
            val table   = new SmtddUniqueTable();
            val matched = table.terminalNode(bitsetOf(0));
            val result  = table.predicateNode(0, matched, SmtddUniqueTable.EMPTY, SmtddUniqueTable.EMPTY);
            assertThat(result).isInstanceOf(PredicateNode.class);
        }

        @Test
        @DisplayName("size counts all interned nodes")
        void whenNodesCreatedThenSizeCorrect() {
            val table   = new SmtddUniqueTable();
            val matched = table.terminalNode(bitsetOf(0));
            table.predicateNode(0, matched, SmtddUniqueTable.EMPTY, SmtddUniqueTable.EMPTY);
            // 1 EMPTY (pre-loaded) + 1 terminal node + 1 predicate node = 3
            assertThat(table.size()).isEqualTo(3);
        }

        @Test
        @DisplayName("size includes a counted grouped comparison node, which is not interned")
        void whenGroupedComparisonNodeCountedThenSizeIncludesIt() {
            val table = new SmtddUniqueTable();
            table.countGroupedComparisonNode();
            // 1 EMPTY (pre-loaded) + 1 grouped comparison node = 2
            assertThat(table.size()).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("toTree rendering")
    class TreeRenderingTests {

        @Test
        @DisplayName("empty terminal node renders as EMPTY")
        void whenEmptyThenRendersEmpty() {
            assertThat(SmtddUniqueTable.EMPTY.toTree()).contains("EMPTY");
        }

        @Test
        @DisplayName("predicate node renders with edge labels")
        void whenPredicateNodeThenRendersEdges() {
            val table   = new SmtddUniqueTable();
            val matched = table.terminalNode(bitsetOf(0));
            val node    = table.predicateNode(0, matched, SmtddUniqueTable.EMPTY, SmtddUniqueTable.EMPTY);
            val tree    = node.toTree();
            assertThat(tree).contains("T:").contains("F:").contains("E:");
        }

        @Test
        @DisplayName("grouped comparison node renders constant labels, skips empty default child")
        void whenGroupedComparisonNodeEmptyDefaultChildThenNoDefaultLabel() {
            val table            = new SmtddUniqueTable();
            val matchedA         = table.terminalNode(bitsetOf(0));
            val matchedB         = table.terminalNode(bitsetOf(1));
            val constantChildren = new HashMap<Value, SmtddNode>();
            constantChildren.put(Value.of("alpha"), matchedA);
            constantChildren.put(Value.of("beta"), matchedB);
            val node = new GroupedComparisonNode(0, stubOperand(42L), constantChildren, SmtddUniqueTable.EMPTY,
                    SmtddUniqueTable.EMPTY, bitsetOf(0, 1), bitsetOf());
            val tree = node.toTree();
            assertThat(tree).contains("GROUP(").contains("alpha").contains("beta").doesNotContain("default:");
        }

        @Test
        @DisplayName("grouped comparison node with non-empty default child renders default label")
        void whenNonEmptyDefaultChildThenRendersDefaultLabel() {
            val table            = new SmtddUniqueTable();
            val matchedA         = table.terminalNode(bitsetOf(0));
            val matchedDefault   = table.terminalNode(bitsetOf(2));
            val constantChildren = new HashMap<Value, SmtddNode>();
            constantChildren.put(Value.of("x"), matchedA);
            constantChildren.put(Value.of("y"), SmtddUniqueTable.EMPTY);
            val node = new GroupedComparisonNode(0, stubOperand(42L), constantChildren, matchedDefault, matchedDefault,
                    bitsetOf(0), bitsetOf());
            assertThat(node.toTree()).contains("default:");
        }

        @Test
        @DisplayName("shared nodes render as back-references")
        void whenSharedNodesThenBackReferences() {
            val table  = new SmtddUniqueTable();
            val shared = table.terminalNode(bitsetOf(0));
            val node   = table.predicateNode(0, shared, shared, SmtddUniqueTable.EMPTY);
            val tree   = node.toTree();
            assertThat(tree).contains("-> #");
        }

        @Test
        @DisplayName("terminal node renders its matched formulas")
        void whenTerminalNodeThenRendersMatchedFormulas() {
            val table = new SmtddUniqueTable();
            val node  = table.terminalNode(bitsetOf(3, 7));
            assertThat(node.toTree()).contains("matched=").contains("3").contains("7");
        }
    }

}
