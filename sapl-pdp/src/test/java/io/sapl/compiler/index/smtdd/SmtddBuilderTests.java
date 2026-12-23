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
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.index.IndexSizeLimitExceededException;
import io.sapl.compiler.index.smtdd.SmtddNode.PredicateNode;
import io.sapl.compiler.index.smtdd.SmtddNode.GroupedComparisonNode;
import io.sapl.compiler.index.smtdd.SmtddNode.TerminalNode;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static io.sapl.compiler.index.IndexTestFixtures.configurablePredicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SmtddBuilder: diagram construction")
class SmtddBuilderTests {

    @Nested
    @DisplayName("grouped comparison nodes")
    class GroupedComparisonNodeTests {

        @Test
        @DisplayName("two == predicates on the same operand give a grouped comparison node as root")
        void whenTwoConstantComparisonsThenGroupedComparisonNodeRoot() {
            val operand  = stubOperand(100L);
            val formula0 = new And(new Atom(eqPredicate(operand, Value.of("a"))), new Atom(configurablePredicate(1L)));
            val formula1 = new And(new Atom(eqPredicate(operand, Value.of("b"))), new Atom(configurablePredicate(2L)));
            val formulas = List.<BooleanFormula>of(formula0, formula1);

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOf(GroupedComparisonNode.class)
                    .satisfies(n -> assertThat(((GroupedComparisonNode) n).constantChildren()).hasSize(2));
        }

        @Test
        @DisplayName("formulas of grouped predicates only give a grouped comparison node with terminal nodes as children")
        void whenOnlyGroupedPredicatesThenChildrenAreTerminalNodes() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOf(GroupedComparisonNode.class);
            // All constant children are terminal nodes (there is no ungrouped predicate)
            val groupNode = (GroupedComparisonNode) root;
            assertThat(groupNode.constantChildren().values())
                    .allSatisfy(child -> assertThat(child).isInstanceOf(TerminalNode.class));
        }

        @Test
        @DisplayName("several constant comparison groups give nested grouped comparison nodes")
        void whenSeveralGroupsThenNestedGroupedComparisonNodes() {
            val operandA = stubOperand(100L);
            val operandB = stubOperand(200L);
            val formulas = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(operandA, Value.of("a"))),
                            new Atom(eqPredicate(operandB, Value.of("x")))),
                    new And(new Atom(eqPredicate(operandA, Value.of("b"))),
                            new Atom(eqPredicate(operandB, Value.of("y")))));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOf(GroupedComparisonNode.class);
            // At least one constant child is another grouped comparison node
            val outerGroupNode = (GroupedComparisonNode) root;
            assertThat(outerGroupNode.constantChildren().values()).anyMatch(GroupedComparisonNode.class::isInstance);
        }

        @Test
        @DisplayName("the error child decides only the formulas that do not compare the operand")
        void whenAFormulaExcludesAConstantThenTheErrorChildDecidesOnlyTheUntouchedFormulas() {
            val operand   = stubOperand(100L);
            val excluding = configurablePredicate(1L);
            val untouched = configurablePredicate(2L);
            val formulas  = List.<BooleanFormula>of(
                    new And(new Atom(nePredicate(operand, Value.of("a"))), new Atom(excluding)),
                    new Atom(eqPredicate(operand, Value.of("b"))), new Atom(untouched));
            val order     = orderOf(formulas);

            val root = SmtddBuilder.build(order, formulas, 0, DEPTH_LIMIT);

            assertThat(root).isInstanceOfSatisfying(GroupedComparisonNode.class,
                    node -> assertThat(predicateNodesBelow(node.errorChild())).extracting(PredicateNode::level)
                            .containsExactly(order.levelOf(untouched)));
        }

        @Test
        @DisplayName("without an excluded constant the error child is the default child")
        void whenNoFormulaExcludesAConstantThenTheErrorChildIsTheDefaultChild() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(operand, Value.of("a"))), new Atom(configurablePredicate(1L))),
                    new Atom(eqPredicate(operand, Value.of("b"))), new Atom(configurablePredicate(2L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOfSatisfying(GroupedComparisonNode.class,
                    node -> assertThat(node.errorChild()).isSameAs(node.defaultChild()));
        }
    }

    @Nested
    @DisplayName("levels")
    class LevelTests {

        @Test
        @DisplayName("every node carries the level of what it evaluates")
        void whenOperandsAndUngroupedPredicatesThenEveryNodeCarriesItsLevelInTheEvaluationOrder() {
            val role       = stubOperand(100L);
            val department = stubOperand(200L);
            val ungrouped  = new Atom(configurablePredicate(1L));
            val formulas   = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(role, Value.of("a"))),
                            new Atom(eqPredicate(department, Value.of("x"))), ungrouped),
                    new And(new Atom(eqPredicate(role, Value.of("b"))),
                            new Atom(eqPredicate(department, Value.of("y")))),
                    new And(new Atom(eqPredicate(role, Value.of("c"))), ungrouped));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOfSatisfying(GroupedComparisonNode.class, roleNode -> {
                assertThat(roleNode.level()).isZero();
                assertThat(roleNode.constantChildren().get(Value.of("a")))
                        .isInstanceOfSatisfying(GroupedComparisonNode.class, departmentNode -> {
                            assertThat(departmentNode.level()).isEqualTo(1);
                            assertThat(departmentNode.constantChildren().get(Value.of("x"))).isInstanceOfSatisfying(
                                    PredicateNode.class,
                                    predicateNode -> assertThat(predicateNode.level()).isEqualTo(2));
                        });
                // No formula with role "c" compares the department, so no node of level 1
                // is on this evaluation path.
                assertThat(roleNode.constantChildren().get(Value.of("c"))).isInstanceOfSatisfying(PredicateNode.class,
                        predicateNode -> assertThat(predicateNode.level()).isEqualTo(2));
            });
        }
    }

    @Nested
    @DisplayName("formula diagrams without a group")
    class UngroupedPredicateTests {

        @Test
        @DisplayName("a single formula without a group gives its formula diagram")
        void whenSingleFormulaThenFormulaDiagram() {
            val formulas = List.<BooleanFormula>of(new Atom(configurablePredicate(1L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOf(PredicateNode.class);
        }

        @Test
        @DisplayName("the formula diagrams of formulas without constant comparisons are merged")
        void whenNoConstantComparisonsThenFormulaDiagramsMerged() {
            val formulas = List.<BooleanFormula>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isNotInstanceOf(GroupedComparisonNode.class);
        }
    }

    @Nested
    @DisplayName("!= predicates")
    class NePredicateTests {

        @Test
        @DisplayName("a formula with != is a candidate formula of every child except that of its excluded constant")
        void whenNePredicateThenNoCandidateOfTheChildOfItsConstant() {
            val operand = stubOperand(100L);
            // f0: == "a", f1: != "a" (a candidate formula of child "b" but not of child "a")
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(nePredicate(operand, Value.of("a"))), new Atom(eqPredicate(operand, Value.of("b"))));

            val root = buildSmtdd(formulas);

            assertThat(root).isInstanceOf(GroupedComparisonNode.class);
        }
    }

    @Nested
    @DisplayName("boolean formula variants")
    class BooleanFormulaTests {

        @Test
        @DisplayName("a NOT formula gives the negated formula diagram")
        void whenNotFormulaThenNegatedFormulaDiagram() {
            val formulas = List.<BooleanFormula>of(new Not(new Atom(configurablePredicate(1L))),
                    new Atom(configurablePredicate(2L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isNotInstanceOf(TerminalNode.class);
        }

        @Test
        @DisplayName("an OR formula gives one formula diagram over its operands")
        void whenOrFormulaThenOneFormulaDiagram() {
            val formulas = List.<BooleanFormula>of(
                    new Or(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isNotInstanceOf(TerminalNode.class);
        }

        @Test
        @DisplayName("a constant TRUE formula gives a terminal node with the formula matched")
        void whenConstantTrueThenMatched() {
            val formulas = List.<BooleanFormula>of(new Constant(true));

            val root = buildSmtdd(formulas);
            assertThat(root).isInstanceOf(TerminalNode.class)
                    .satisfies(r -> assertThat(((TerminalNode) r).matchedFormulas().get(0)).isTrue());
        }

        @Test
        @DisplayName("De Morgan: NOT(a AND b) builds correctly")
        void whenNotAndThenDeMorgan() {
            val formulas = List.<BooleanFormula>of(
                    new Not(new And(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L)))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isNotInstanceOf(TerminalNode.class);
        }

        @Test
        @DisplayName("De Morgan: NOT(a OR b) builds correctly")
        void whenNotOrThenDeMorgan() {
            val formulas = List.<BooleanFormula>of(
                    new Not(new Or(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L)))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(formulas);

            assertThat(root).isNotInstanceOf(TerminalNode.class);
        }
    }

    @Nested
    @DisplayName("node limit enforcement")
    class NodeLimitTests {

        @Test
        @DisplayName("exceeding maxIndexNodes throws IndexSizeLimitExceededException")
        void whenNodeLimitExceededThenThrows() {
            // Two formulas with distinct ungrouped predicates force a merge, which
            // creates new nodes. A limit of 1 is immediately exceeded.
            val formulas = List.<BooleanFormula>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));
            val order    = orderOf(formulas);

            assertThatThrownBy(() -> SmtddBuilder.build(order, formulas, 1, DEPTH_LIMIT))
                    .isInstanceOf(IndexSizeLimitExceededException.class);
        }

        // Two constant comparisons of one operand give the empty terminal node, one
        // terminal node per formula and one grouped comparison node.
        private static final int NODES_OF_ONE_GROUP = 4;

        private static List<BooleanFormula> oneGroup() {
            val operand = stubOperand(100L);
            return List.of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));
        }

        @Test
        @DisplayName("a grouped comparison node counts as a node, so one node less than the diagram has is refused")
        void whenTheGroupedComparisonNodeExceedsTheNodeLimitThenThrows() {
            val formulas = oneGroup();
            val order    = orderOf(formulas);

            assertThatThrownBy(() -> SmtddBuilder.build(order, formulas, NODES_OF_ONE_GROUP - 1, DEPTH_LIMIT))
                    .isInstanceOf(IndexSizeLimitExceededException.class);
        }

        @Test
        @DisplayName("a diagram with as many nodes of all three kinds as the limit is built")
        void whenTheNodesOfAllKindsAreAsManyAsTheLimitThenTheDiagramIsBuilt() {
            val formulas = oneGroup();

            assertThat(SmtddBuilder.build(orderOf(formulas), formulas, NODES_OF_ONE_GROUP, DEPTH_LIMIT))
                    .isInstanceOf(GroupedComparisonNode.class);
        }
    }

    @Nested
    @DisplayName("depth limit")
    class DepthLimitTests {

        private static final int LIMIT = 3;

        private static SmtddNode buildWithinDepth(List<BooleanFormula> formulas) {
            return SmtddBuilder.build(orderOf(formulas), formulas, 0, LIMIT);
        }

        private static BooleanFormula conjunctionOf(long... hashes) {
            return new And(LongStream.of(hashes).mapToObj(SmtddBuilderTests::atom).toList());
        }

        // One formula per constant. Each compares every operand with its constant and
        // then requires the ungrouped predicates.
        private static List<BooleanFormula> comparisonsOf(int operands, long... ungroupedHashes) {
            return Stream.of("a", "b").<BooleanFormula>map(constant -> {
                val conjuncts = new ArrayList<BooleanFormula>();
                for (var operand = 1; operand <= operands; operand++) {
                    conjuncts.add(new Atom(eqPredicate(stubOperand(100L * operand), Value.of(constant))));
                }
                LongStream.of(ungroupedHashes).mapToObj(SmtddBuilderTests::atom).forEach(conjuncts::add);
                return new And(conjuncts);
            }).toList();
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a diagram in which an evaluation path may be longer than the limit is refused")
        void whenAnEvaluationPathMayBeLongerThanTheLimitThenTheDiagramIsRefused(String name,
                List<BooleanFormula> formulas) {
            assertThatThrownBy(() -> buildWithinDepth(formulas)).isInstanceOf(IndexSizeLimitExceededException.class);
        }

        static Stream<Arguments> whenAnEvaluationPathMayBeLongerThanTheLimitThenTheDiagramIsRefused() {
            return Stream.of(arguments("one formula over four predicates", List.of(conjunctionOf(1L, 2L, 3L, 4L))),
                    arguments("a negated formula over four predicates",
                            List.<BooleanFormula>of(new Not(new Or(atom(1L), atom(2L), atom(3L), atom(4L))))),
                    arguments("two formulas that share no predicate and have four together",
                            List.of(conjunctionOf(1L, 2L), conjunctionOf(3L, 4L))),
                    arguments("a grouped comparison node above three predicates", comparisonsOf(1, 1L, 2L, 3L)),
                    arguments("four grouped comparison nodes below each other", comparisonsOf(4)));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a diagram in which no evaluation path can be longer than the limit is built")
        void whenNoEvaluationPathCanBeLongerThanTheLimitThenTheIndexIsBuilt(String name,
                List<BooleanFormula> formulas) {
            assertThat(buildWithinDepth(formulas)).isNotSameAs(SmtddUniqueTable.EMPTY);
        }

        static Stream<Arguments> whenNoEvaluationPathCanBeLongerThanTheLimitThenTheIndexIsBuilt() {
            val operand = stubOperand(100L);
            return Stream.of(arguments("one formula over three predicates", List.of(conjunctionOf(1L, 2L, 3L))),
                    arguments("a grouped comparison node above two predicates", comparisonsOf(1, 1L, 2L)),
                    arguments("three grouped comparison nodes below each other", comparisonsOf(3)),
                    arguments("a formula that repeats its three predicates",
                            List.<BooleanFormula>of(new And(atom(1L), atom(2L), atom(3L), new Not(atom(1L)),
                                    new Or(atom(2L), atom(3L))))),
                    arguments("two formulas that share their three predicates",
                            List.of(conjunctionOf(1L, 2L, 3L), conjunctionOf(3L, 2L))),
                    arguments("four predicates split over the children of a grouped comparison node",
                            List.<BooleanFormula>of(
                                    new And(new Atom(eqPredicate(operand, Value.of("a"))), atom(1L), atom(2L)),
                                    new And(new Atom(eqPredicate(operand, Value.of("b"))), atom(3L), atom(4L)))));
        }

        private static final int ONE_MEBIBYTE = 1024 * 1024;

        // What building the diagram threw on a thread with a stack of this size.
        private static Throwable thrownOnAStackOf(int stackBytes, List<BooleanFormula> formulas, int maxIndexDepth)
                throws InterruptedException {
            val order  = orderOf(formulas);
            val thrown = new AtomicReference<Throwable>();
            val thread = new Thread(null, () -> SmtddBuilder.build(order, formulas, 0, maxIndexDepth), "smtdd-build",
                    stackBytes);
            thread.setUncaughtExceptionHandler((failedThread, throwable) -> thrown.set(throwable));
            thread.start();
            thread.join();
            return thrown.get();
        }

        // Two formulas per operand below one constant of a root operand. Below every other
        // constant the operand splits no candidate formulas.
        private static List<BooleanFormula> operandsThatSplitBelowOneConstantOnly(int operands) {
            val root     = stubOperand(7L);
            val formulas = new ArrayList<BooleanFormula>();
            for (var operand = 1; operand <= operands; operand++) {
                val belowConstant = new Atom(eqPredicate(root, Value.of("v" + operand)));
                for (val constant : List.of("a", "b")) {
                    formulas.add(new And(belowConstant,
                            new Atom(eqPredicate(stubOperand(100L * operand), Value.of(constant)))));
                }
            }
            return formulas;
        }

        @Test
        @DisplayName("grouped comparison nodes nested as deep as the largest limit are built on a stack of 1 MiB")
        void whenGroupedComparisonNodesAreNestedAsDeepAsTheLargestLimitThenTheDiagramIsBuiltOnASmallStack()
                throws InterruptedException {
            val depth = CompilerOptions.MAX_INDEX_DEPTH_LIMIT;
            assertThat(thrownOnAStackOf(ONE_MEBIBYTE, comparisonsOf(depth), depth)).isNull();
        }

        @Test
        @DisplayName("grouped comparison nodes nested far deeper than the limit are refused on a stack of 1 MiB")
        void whenGroupedComparisonNodesAreNestedFarDeeperThanTheLimitThenTheDiagramIsRefusedOnASmallStack()
                throws InterruptedException {
            val limit = CompilerOptions.DEFAULTS.maxIndexDepth();
            assertThat(thrownOnAStackOf(ONE_MEBIBYTE, comparisonsOf(20 * limit), limit))
                    .isInstanceOf(IndexSizeLimitExceededException.class);
        }

        @Test
        @DisplayName("operands that split no candidate formulas take no stack")
        void whenMostOperandsSplitNoCandidateFormulasThenTheDiagramIsBuiltOnASmallStack() throws InterruptedException {
            val formulas = operandsThatSplitBelowOneConstantOnly(2000);
            assertThat(thrownOnAStackOf(ONE_MEBIBYTE / 4, formulas, CompilerOptions.DEFAULTS.maxIndexDepth())).isNull();
        }
    }

    @Nested
    @DisplayName("formulas over many predicates")
    class WideFormulaTests {

        private static final int WIDTH = 64;

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a formula over many predicates gets one predicate node per predicate")
        void whenAFormulaCombinesManyPredicatesThenTheDiagramHasOnePredicateNodePerPredicate(String name,
                BooleanFormula formula) {
            val root = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> buildSmtdd(List.of(formula)));

            assertThat(predicateNodesBelow(root)).hasSize(WIDTH);
        }

        static Stream<Arguments> whenAFormulaCombinesManyPredicatesThenTheDiagramHasOnePredicateNodePerPredicate() {
            val rising  = LongStream.rangeClosed(1, WIDTH).mapToObj(SmtddBuilderTests::atom).toList();
            val falling = rising.reversed();
            return Stream.of(arguments("alternatives in the order of their levels", new Or(rising)),
                    arguments("alternatives against the order of their levels", new Or(falling)),
                    arguments("conditions in the order of their levels", new And(rising)),
                    arguments("conditions against the order of their levels", new And(falling)),
                    arguments("a negated conjunction in the order of its levels", new Not(new And(rising))),
                    arguments("a negated conjunction against the order of its levels", new Not(new And(falling))),
                    arguments("a negated disjunction in the order of its levels", new Not(new Or(rising))),
                    arguments("a negated disjunction against the order of its levels", new Not(new Or(falling))));
        }
    }

    private static final int DEPTH_LIMIT = CompilerOptions.DEFAULTS.maxIndexDepth();

    private static BooleanFormula atom(long hash) {
        return new Atom(configurablePredicate(hash));
    }

    private static Set<PredicateNode> predicateNodesBelow(SmtddNode root) {
        val predicateNodes = Collections.<PredicateNode>newSetFromMap(new IdentityHashMap<>());
        val pending        = new ArrayDeque<SmtddNode>(List.of(root));
        while (!pending.isEmpty()) {
            if (pending.pop() instanceof PredicateNode predicateNode && predicateNodes.add(predicateNode)) {
                pending.addAll(
                        List.of(predicateNode.trueChild(), predicateNode.falseChild(), predicateNode.errorChild()));
            }
        }
        return predicateNodes;
    }

    private static EvaluationOrder orderOf(List<BooleanFormula> formulas) {
        return EvaluationOrder.of(PredicateGrouping.of(extractPredicates(formulas)));
    }

    private static SmtddNode buildSmtdd(List<BooleanFormula> formulas) {
        return SmtddBuilder.build(orderOf(formulas), formulas, 0, DEPTH_LIMIT);
    }

}
