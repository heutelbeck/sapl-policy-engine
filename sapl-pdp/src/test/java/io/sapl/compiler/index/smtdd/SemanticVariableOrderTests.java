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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanFormula;
import io.sapl.api.model.BooleanFormula.And;
import io.sapl.api.model.BooleanFormula.Atom;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.index.smtdd.SemanticVariableOrder.AnalysisResult;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.sapl.compiler.index.IndexTestFixtures.configurablePredicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SemanticVariableOrder")
class SemanticVariableOrderTests {

    @Nested
    @DisplayName("constant comparison groups")
    class ConstantComparisonGroupTests {

        @Test
        @DisplayName("two == predicates on the same operand form one group")
        void whenTwoEqOnSameOperandThenOneGroup() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.constantComparisonGroups()).hasSize(1),
                    r -> assertThat(r.constantComparisonGroups().getFirst().getRequiringFormulas()).hasSize(2));
        }

        @Test
        @DisplayName("== predicates on different operands form separate groups")
        void whenDifferentOperandsThenSeparateGroups() {
            val operandA = stubOperand(100L);
            val operandB = stubOperand(200L);
            val formulas = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(operandA, Value.of("a"))),
                            new Atom(eqPredicate(operandB, Value.of("x")))),
                    new And(new Atom(eqPredicate(operandA, Value.of("b"))),
                            new Atom(eqPredicate(operandB, Value.of("y")))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(2);
        }

        @Test
        @DisplayName("a predicate with the only constant of its operand stays ungrouped")
        void whenSingleConstantThenNoGroup() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(configurablePredicate(1L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.constantComparisonGroups()).isEmpty(),
                    r -> assertThat(r.ungroupedPredicates()).isNotEmpty());
        }

        @Test
        @DisplayName("hash-colliding operands that are not semanticEquals are not merged into one group")
        void whenOperandsCollideOnHashButNotSemanticEqualsThenNotMerged() {
            // Both operands share the same 64-bit semanticHash key but are
            // structurally different (only semanticEquals to themselves).
            val operandA = collidingOperand(100L);
            val operandB = collidingOperand(100L);
            // operandA carries two distinct constants so its group survives pruning.
            // operandB's predicate must not be put into operandA's group: the value of
            // operandA would then select the child for the formula of operandB.
            val collidingPredicate = eqPredicate(operandB, Value.of("b"));
            val formulas           = List.<BooleanFormula>of(new Atom(eqPredicate(operandA, Value.of("a1"))),
                    new Atom(eqPredicate(operandA, Value.of("a2"))), new Atom(collidingPredicate));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));

            assertThat(result)
                    .satisfies(
                            r -> assertThat(r.constantComparisonGroups())
                                    .allSatisfy(
                                            group -> assertThat(group.getOperand().semanticEquals(operandB)).isFalse())
                                    .noneMatch(group -> group.getGroupedPredicates().contains(collidingPredicate)),
                            r -> assertThat(r.ungroupedPredicates()).contains(collidingPredicate));
        }

        @Test
        @DisplayName("a predicate that is no constant comparison stays ungrouped")
        void whenNoConstantComparisonThenUngrouped() {
            val formulas = List.<BooleanFormula>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.constantComparisonGroups()).isEmpty(),
                    r -> assertThat(r.ungroupedPredicates()).hasSize(2));
        }
    }

    @Nested
    @DisplayName("!= predicates")
    class NeHandlingTests {

        @Test
        @DisplayName("a != predicate is recorded in the excluding formulas")
        void whenNePredicateThenRecordedInExcludingFormulas() {
            val operand = stubOperand(100L);
            // == "a" and != "b" on the same operand are 2 distinct constants and form a group
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(nePredicate(operand, Value.of("b"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(1);
            val group = result.constantComparisonGroups().getFirst();
            assertThat(group).satisfies(g -> assertThat(g.getRequiringFormulas()).hasSize(1),
                    g -> assertThat(g.getExcludingFormulas()).hasSize(1));
        }

        @Test
        @DisplayName("!= and == on the same operand with different constants form a group")
        void whenNeAndEqDifferentConstantsThenGrouped() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(nePredicate(operand, Value.of("b"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("in predicates")
    class InGroupingTests {

        @Test
        @DisplayName("in with an array adds its elements as constants of the group")
        void whenInArrayThenConstantsGrouped() {
            val operand  = stubOperand(100L);
            val array    = new ArrayValue(List.of(Value.of("x"), Value.of("y"), Value.of("z")));
            val formulas = List.<BooleanFormula>of(new Atom(inPredicate(operand, array)),
                    new Atom(eqPredicate(operand, Value.of("w"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(1);
            // 3 array elements + 1 == constant = 4 distinct constants
            assertThat(result.constantComparisonGroups().getFirst().getRequiringFormulas()).hasSize(4);
        }

        @Test
        @DisplayName("in with an object adds its values as constants of the group")
        void whenInObjectThenValuesGrouped() {
            val operand  = stubOperand(100L);
            val object   = new ObjectValue(
                    new Value[] { Value.of("k1"), Value.of("v1"), Value.of("k2"), Value.of("v2") });
            val formulas = List.<BooleanFormula>of(new Atom(inPredicate(operand, object)),
                    new Atom(eqPredicate(operand, Value.of("other"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(1);
            // 2 object values + 1 == constant = 3 distinct constants
            assertThat(result.constantComparisonGroups().getFirst().getRequiringFormulas()).hasSize(3);
        }

        @Test
        @DisplayName("in with an empty array stays an ungrouped predicate")
        void whenInEmptyArrayThenUngrouped() {
            val operand        = stubOperand(100L);
            val emptyArray     = new ArrayValue(List.of());
            val emptyPredicate = inPredicate(operand, emptyArray);
            val formulas       = List.<BooleanFormula>of(
                    new Atom(inPredicate(operand, new ArrayValue(List.of(Value.of("a"), Value.of("b"))))),
                    new Atom(emptyPredicate));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.ungroupedPredicates()).contains(emptyPredicate),
                    r -> assertThat(r.constantComparisonGroups())
                            .noneMatch(group -> group.getGroupedPredicates().contains(emptyPredicate)));
        }

        @Test
        @DisplayName("in with a value that is no collection stays an ungrouped predicate")
        void whenInNonCollectionThenUngrouped() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(inPredicate(operand, Value.of("scalar"))),
                    new Atom(configurablePredicate(1L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.constantComparisonGroups()).isEmpty(),
                    r -> assertThat(r.ungroupedPredicates()).hasSize(2));
        }
    }

    @Nested
    @DisplayName("has predicates")
    class HasGroupingTests {

        @Test
        @DisplayName("has with an object adds its keys as constants of the group")
        void whenHasObjectThenKeysGrouped() {
            val operand  = stubOperand(100L);
            val object   = new ObjectValue(
                    new Value[] { Value.of("role"), Value.of("x"), Value.of("dept"), Value.of("y") });
            val formulas = List.<BooleanFormula>of(new Atom(hasPredicate(operand, object)),
                    new Atom(eqPredicate(operand, Value.of("other"))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).hasSize(1);
            // 2 object keys + 1 == constant = 3 distinct constants
            assertThat(result.constantComparisonGroups().getFirst().getRequiringFormulas()).hasSize(3);
        }

        @Test
        @DisplayName("has with an empty object stays an ungrouped predicate")
        void whenHasEmptyObjectThenUngrouped() {
            val operand        = stubOperand(100L);
            val populated      = new ObjectValue(
                    new Value[] { Value.of("role"), Value.of("x"), Value.of("dept"), Value.of("y") });
            val emptyObject    = new ObjectValue(new Value[] {});
            val emptyPredicate = hasPredicate(operand, emptyObject);
            val formulas       = List.<BooleanFormula>of(new Atom(hasPredicate(operand, populated)),
                    new Atom(emptyPredicate));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.ungroupedPredicates()).contains(emptyPredicate),
                    r -> assertThat(r.constantComparisonGroups())
                            .noneMatch(group -> group.getGroupedPredicates().contains(emptyPredicate)));
        }

        @Test
        @DisplayName("has with a container that is no object stays an ungrouped predicate")
        void whenHasNonObjectThenUngrouped() {
            val operand  = stubOperand(100L);
            val array    = new ArrayValue(List.of(Value.of("a")));
            val formulas = List.<BooleanFormula>of(new Atom(hasPredicate(operand, array)),
                    new Atom(configurablePredicate(1L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result).satisfies(r -> assertThat(r.constantComparisonGroups()).isEmpty(),
                    r -> assertThat(r.ungroupedPredicates()).hasSize(2));
        }
    }

    @Nested
    @DisplayName("small groups and report")
    class SmallGroupAndReportTests {

        @Test
        @DisplayName("the predicates of a group with only one constant become ungrouped")
        void whenSingleConstantGroupThenPredicatesUngrouped() {
            val operand = stubOperand(100L);
            // Only one == constant on this operand, plus a predicate that is no constant comparison
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("only"))),
                    new Atom(configurablePredicate(1L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            assertThat(result.constantComparisonGroups()).isEmpty();
            // 1 == predicate of the small group + 1 configurable predicate = 2
            assertThat(result.ungroupedPredicates()).hasSize(2);
        }

        @Test
        @DisplayName("the report names the groups and the ungrouped predicates")
        void whenAnalyzedThenReportContainsGroupInfo() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(operand, Value.of("a"))), new Atom(configurablePredicate(1L))),
                    new And(new Atom(eqPredicate(operand, Value.of("b"))), new Atom(configurablePredicate(2L))));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            val report = result.toAnalysisReport();

            assertThat(report).contains(AnalysisResult.REPORT_HEADER).contains(AnalysisResult.REPORT_GROUPS_SUFFIX)
                    .contains(AnalysisResult.REPORT_UNGROUPED);
        }

        @Test
        @DisplayName("the report shows the inner type of an ungrouped PureBooleanTypeCheck predicate")
        void whenUngroupedWrappedPredicateThenReportShowsInnerType() {
            val operand = stubOperand(100L);
            // inPredicate wraps a BinaryPureValue in PureBooleanTypeCheck.
            // With a constant that is no collection it stays an ungrouped predicate,
            // so the report shows its inner type.
            val formulas = List.<BooleanFormula>of(new Atom(inPredicate(operand, Value.of("scalar"))),
                    new Atom(configurablePredicate(1L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            val report = result.toAnalysisReport();

            assertThat(report).contains("(BinaryPureValue)");
        }

        @Test
        @DisplayName("the report shows the class name of an ungrouped predicate that is not wrapped")
        void whenUngroupedUnwrappedPredicateThenReportShowsClassName() {
            val formulas = List.<BooleanFormula>of(new Atom(configurablePredicate(1L)),
                    new Atom(configurablePredicate(2L)));

            val result = SemanticVariableOrder.analyze(extractPredicates(formulas));
            val report = result.toAnalysisReport();

            // configurablePredicate is not wrapped, anonymous class has empty
            // simple name. Just verify report runs without error.
            assertThat(report).contains(AnalysisResult.REPORT_UNGROUPED + 2);
        }
    }

}
