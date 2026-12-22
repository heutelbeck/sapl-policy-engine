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

import io.sapl.api.model.BooleanExpression;
import io.sapl.api.model.BooleanExpression.*;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.index.IndexSizeLimitExceededException;
import io.sapl.compiler.index.smtdd.SmtddNode.BinaryDecision;
import io.sapl.compiler.index.smtdd.SmtddNode.EqualityBranch;
import io.sapl.compiler.index.smtdd.SmtddNode.Terminal;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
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
    @DisplayName("equality branch structure")
    class EqualityBranchTests {

        @Test
        @DisplayName("two EQ predicates on same operand produce EqualityBranch root")
        void whenTwoEqualitiesThenEqualityBranchRoot() {
            val operand     = stubOperand(100L);
            val formula0    = new And(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(configurablePredicate(1L)));
            val formula1    = new And(new Atom(eqPredicate(operand, Value.of("b"))),
                    new Atom(configurablePredicate(2L)));
            val expressions = List.<BooleanExpression>of(formula0, formula1);

            val root = buildSmtdd(expressions);

            assertThat(root).isInstanceOf(EqualityBranch.class)
                    .satisfies(n -> assertThat(((EqualityBranch) n).branches()).hasSize(2));
        }

        @Test
        @DisplayName("pure EQ predicates produce EqualityBranch with terminal leaves")
        void whenPureEqualitiesThenTerminalLeaves() {
            val operand     = stubOperand(100L);
            val expressions = List.<BooleanExpression>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val root = buildSmtdd(expressions);

            assertThat(root).isInstanceOf(EqualityBranch.class);
            // All branch children should be terminals (no binary predicates)
            val branch = (EqualityBranch) root;
            assertThat(branch.branches().values()).allSatisfy(child -> assertThat(child).isInstanceOf(Terminal.class));
        }

        @Test
        @DisplayName("multiple equality groups produce nested EqualityBranch levels")
        void whenMultipleGroupsThenNestedBranches() {
            val operandA    = stubOperand(100L);
            val operandB    = stubOperand(200L);
            val expressions = List.<BooleanExpression>of(
                    new And(new Atom(eqPredicate(operandA, Value.of("a"))),
                            new Atom(eqPredicate(operandB, Value.of("x")))),
                    new And(new Atom(eqPredicate(operandA, Value.of("b"))),
                            new Atom(eqPredicate(operandB, Value.of("y")))));

            val root = buildSmtdd(expressions);

            assertThat(root).isInstanceOf(EqualityBranch.class);
            // At least one child branch should be another EqualityBranch (nested)
            val outerBranch = (EqualityBranch) root;
            assertThat(outerBranch.branches().values()).anyMatch(EqualityBranch.class::isInstance);
        }
    }

    @Nested
    @DisplayName("binary subtree fallback")
    class BinarySubtreeTests {

        @Test
        @DisplayName("single formula without equality group produces binary BDD")
        void whenSingleFormulaThenBinaryBdd() {
            val expressions = List.<BooleanExpression>of(new Atom(configurablePredicate(1L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isInstanceOf(BinaryDecision.class);
        }

        @Test
        @DisplayName("formulas without groupable predicates merge as binary BDD")
        void whenNoEqualityPredicatesThenBinaryMerge() {
            val expressions = List.<BooleanExpression>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isNotInstanceOf(EqualityBranch.class);
        }
    }

    @Nested
    @DisplayName("NE (!=) compaction")
    class NeCompactionTests {

        @Test
        @DisplayName("NE formula routed to all branches except excluded constant")
        void whenNePredicateThenExcludedFromOneBranch() {
            val operand = stubOperand(100L);
            // f0: == "a", f1: != "a" (should appear in "b" branch but not "a")
            val expressions = List.<BooleanExpression>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(nePredicate(operand, Value.of("a"))), new Atom(eqPredicate(operand, Value.of("b"))));

            val root = buildSmtdd(expressions);

            assertThat(root).isInstanceOf(EqualityBranch.class);
        }
    }

    @Nested
    @DisplayName("boolean expression variants")
    class BooleanExpressionTests {

        @Test
        @DisplayName("NOT expression produces negated binary BDD")
        void whenNotExpressionThenNegatedBdd() {
            val expressions = List.<BooleanExpression>of(new Not(new Atom(configurablePredicate(1L))),
                    new Atom(configurablePredicate(2L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isNotInstanceOf(Terminal.class);
        }

        @Test
        @DisplayName("OR expression merges branches")
        void whenOrExpressionThenMerged() {
            val expressions = List.<BooleanExpression>of(
                    new Or(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isNotInstanceOf(Terminal.class);
        }

        @Test
        @DisplayName("constant TRUE formula produces matched terminal")
        void whenConstantTrueThenMatched() {
            val expressions = List.<BooleanExpression>of(new Constant(true));

            val root = buildSmtdd(expressions);
            assertThat(root).isInstanceOf(Terminal.class)
                    .satisfies(r -> assertThat(((Terminal) r).matched().get(0)).isTrue());
        }

        @Test
        @DisplayName("De Morgan: NOT(a AND b) builds correctly")
        void whenNotAndThenDeMorgan() {
            val expressions = List.<BooleanExpression>of(
                    new Not(new And(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L)))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isNotInstanceOf(Terminal.class);
        }

        @Test
        @DisplayName("De Morgan: NOT(a OR b) builds correctly")
        void whenNotOrThenDeMorgan() {
            val expressions = List.<BooleanExpression>of(
                    new Not(new Or(new Atom(configurablePredicate(1L)), new Atom(configurablePredicate(2L)))),
                    new Atom(configurablePredicate(3L)));

            val root = buildSmtdd(expressions);

            assertThat(root).isNotInstanceOf(Terminal.class);
        }
    }

    @Nested
    @DisplayName("node limit enforcement")
    class NodeLimitTests {

        @Test
        @DisplayName("exceeding maxIndexNodes throws IndexSizeLimitExceededException")
        void whenNodeLimitExceededThenThrows() {
            // Two formulas with distinct binary predicates forces merge, creating
            // new nodes. A limit of 1 is immediately exceeded.
            val expressions          = List.<BooleanExpression>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));
            val predicatesPerFormula = extractPredicates(expressions);
            val analysis             = SemanticVariableOrder.analyze(predicatesPerFormula);

            assertThatThrownBy(() -> SmtddBuilder.build(analysis, expressions, 1, DEPTH_LIMIT))
                    .isInstanceOf(IndexSizeLimitExceededException.class);
        }
    }

    @Nested
    @DisplayName("depth limit")
    class DepthLimitTests {

        private static final int LIMIT = 3;

        private static SmtddNode buildWithinDepth(List<BooleanExpression> expressions) {
            val analysis = SemanticVariableOrder.analyze(extractPredicates(expressions));
            return SmtddBuilder.build(analysis, expressions, 0, LIMIT);
        }

        private static BooleanExpression conjunctionOf(long... hashes) {
            return new And(LongStream.of(hashes).mapToObj(SmtddBuilderTests::atom).toList());
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a diagram that decides more predicates than the limit is refused")
        void whenADiagramDecidesMorePredicatesThanTheLimitThenItIsRefused(String name,
                List<BooleanExpression> expressions) {
            assertThatThrownBy(() -> buildWithinDepth(expressions)).isInstanceOf(IndexSizeLimitExceededException.class);
        }

        static Stream<Arguments> whenADiagramDecidesMorePredicatesThanTheLimitThenItIsRefused() {
            return Stream.of(arguments("one formula over four predicates", List.of(conjunctionOf(1L, 2L, 3L, 4L))),
                    arguments("a negated formula over four predicates",
                            List.<BooleanExpression>of(new Not(new Or(atom(1L), atom(2L), atom(3L), atom(4L))))),
                    arguments("two formulas that share no predicate and have four together",
                            List.of(conjunctionOf(1L, 2L), conjunctionOf(3L, 4L))));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a diagram that decides as many predicates as the limit is built")
        void whenNoDiagramDecidesMorePredicatesThanTheLimitThenTheIndexIsBuilt(String name,
                List<BooleanExpression> expressions) {
            assertThat(buildWithinDepth(expressions)).isNotSameAs(SmtddUniqueTable.EMPTY);
        }

        static Stream<Arguments> whenNoDiagramDecidesMorePredicatesThanTheLimitThenTheIndexIsBuilt() {
            val operand = stubOperand(100L);
            return Stream.of(arguments("one formula over three predicates", List.of(conjunctionOf(1L, 2L, 3L))),
                    arguments("a formula that repeats its three predicates",
                            List.<BooleanExpression>of(new And(atom(1L), atom(2L), atom(3L), new Not(atom(1L)),
                                    new Or(atom(2L), atom(3L))))),
                    arguments("two formulas that share their three predicates",
                            List.of(conjunctionOf(1L, 2L, 3L), conjunctionOf(3L, 2L))),
                    arguments("four predicates split over the branches of an equality",
                            List.<BooleanExpression>of(
                                    new And(new Atom(eqPredicate(operand, Value.of("a"))), atom(1L), atom(2L)),
                                    new And(new Atom(eqPredicate(operand, Value.of("b"))), atom(3L), atom(4L)))));
        }
    }

    @Nested
    @DisplayName("formulas over many predicates")
    class WideFormulaTests {

        private static final int WIDTH = 64;

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a formula over many predicates gets one decision per predicate")
        void whenAFormulaCombinesManyPredicatesThenTheDiagramHasOneDecisionPerPredicate(String name,
                BooleanExpression formula) {
            val root = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> buildSmtdd(List.of(formula)));

            assertThat(decisionsBelow(root)).hasSize(WIDTH);
        }

        static Stream<Arguments> whenAFormulaCombinesManyPredicatesThenTheDiagramHasOneDecisionPerPredicate() {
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

    private static BooleanExpression atom(long hash) {
        return new Atom(configurablePredicate(hash));
    }

    private static Set<BinaryDecision> decisionsBelow(SmtddNode root) {
        val decisions = Collections.<BinaryDecision>newSetFromMap(new IdentityHashMap<>());
        val pending   = new ArrayDeque<SmtddNode>(List.of(root));
        while (!pending.isEmpty()) {
            if (pending.pop() instanceof BinaryDecision decision && decisions.add(decision)) {
                pending.addAll(List.of(decision.trueChild(), decision.falseChild(), decision.errorChild()));
            }
        }
        return decisions;
    }

    private static SmtddNode buildSmtdd(List<BooleanExpression> expressions) {
        val predicatesPerFormula = extractPredicates(expressions);
        val analysis             = SemanticVariableOrder.analyze(predicatesPerFormula);
        return SmtddBuilder.build(analysis, expressions, 0, DEPTH_LIMIT);
    }

}
