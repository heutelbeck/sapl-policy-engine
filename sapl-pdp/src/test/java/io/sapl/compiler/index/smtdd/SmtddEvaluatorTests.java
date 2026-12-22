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
import io.sapl.api.model.BooleanFormula.And;
import io.sapl.api.model.BooleanFormula.Atom;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.CompilerOptions;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.sapl.compiler.index.IndexTestFixtures.PREDICATE_RESULTS;
import static io.sapl.compiler.index.IndexTestFixtures.configurablePredicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.*;
import static io.sapl.util.SaplTesting.evaluationContext;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SmtddEvaluator")
class SmtddEvaluatorTests {

    @AfterEach
    void clearResults() {
        PREDICATE_RESULTS.clear();
        OPERATOR_RESULTS.clear();
    }

    @Nested
    @DisplayName("grouped comparison node")
    class GroupedComparisonNodeRoutingTests {

        @Test
        @DisplayName("the value of the operand leads to the child of its constant")
        void whenOperandMatchesThenCorrectFormulaMatched() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val evaluator = buildEvaluator(formulas);

            OPERATOR_RESULTS.put(100L, Value.of("a"));
            val matchA = evaluate(evaluator);
            assertThat(matchA.matchedFormulas()).satisfies(m -> {
                assertThat(m.get(0)).isTrue();
                assertThat(m.get(1)).isFalse();
            });

            OPERATOR_RESULTS.put(100L, Value.of("b"));
            val matchB = evaluate(evaluator);
            assertThat(matchB.matchedFormulas()).satisfies(m -> {
                assertThat(m.get(0)).isFalse();
                assertThat(m.get(1)).isTrue();
            });
        }

        @Test
        @DisplayName("a value that is no constant leads to the default child and no formula matches")
        void whenUnknownValueThenNoMatch() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val evaluator = buildEvaluator(formulas);

            OPERATOR_RESULTS.put(100L, Value.of("unknown"));
            val result = evaluate(evaluator);
            assertThat(result.matchedFormulas().isEmpty()).isTrue();
        }

        @Test
        @DisplayName("an error of the operand makes all error fallback formulas fall back")
        void whenOperandErrorThenFormulasFallBack() {
            val operand  = stubOperand(100L);
            val formulas = List.<BooleanFormula>of(new Atom(eqPredicate(operand, Value.of("a"))),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val evaluator = buildEvaluator(formulas);

            OPERATOR_RESULTS.put(100L, new ErrorValue("broken"));
            val result = evaluate(evaluator);
            assertThat(result).satisfies(r -> {
                assertThat(r.matchedFormulas().isEmpty()).isTrue();
                assertThat(r.fallbackFormulas().get(0)).isTrue();
                assertThat(r.fallbackFormulas().get(1)).isTrue();
                assertThat(r.firstError()).isNotNull();
            });
        }
    }

    @Nested
    @DisplayName("grouped and ungrouped predicates")
    class GroupedAndUngroupedPredicateTests {

        @Test
        @DisplayName("a grouped comparison node is followed by a predicate node")
        void whenGroupedAndUngroupedPredicateThenBothEvaluated() {
            val operand            = stubOperand(100L);
            val ungroupedPredicate = configurablePredicate(1L);
            val formulas           = List.<BooleanFormula>of(
                    new And(new Atom(eqPredicate(operand, Value.of("a"))), new Atom(ungroupedPredicate)),
                    new Atom(eqPredicate(operand, Value.of("b"))));

            val evaluator = buildEvaluator(formulas);

            // The operand is "a" and the ungrouped predicate is true, so formula 0 matches.
            OPERATOR_RESULTS.put(100L, Value.of("a"));
            PREDICATE_RESULTS.put(1L, Value.TRUE);
            assertThat(evaluate(evaluator).matchedFormulas()).satisfies(m -> {
                assertThat(m.get(0)).isTrue();
                assertThat(m.get(1)).isFalse();
            });

            // The operand is "a" and the ungrouped predicate is false, so no formula matches.
            PREDICATE_RESULTS.put(1L, Value.FALSE);
            assertThat(evaluate(evaluator).matchedFormulas().isEmpty()).isTrue();
        }
    }

    record EvaluatorContext(SmtddNode root, BinaryVariableOrder binaryOrder) {}

    private static EvaluatorContext buildEvaluator(List<BooleanFormula> formulas) {
        val predicatesPerFormula = extractPredicates(formulas);
        val analysis             = SemanticVariableOrder.analyze(predicatesPerFormula);
        val root                 = SmtddBuilder.build(analysis, formulas, 0, CompilerOptions.DEFAULTS.maxIndexDepth());
        val binaryOrder          = new BinaryVariableOrder(analysis.ungroupedPredicates(),
                analysis.formulasPerUngroupedPredicate());
        return new EvaluatorContext(root, binaryOrder);
    }

    private static SmtddEvaluator.EvaluationResult evaluate(EvaluatorContext evaluator) {
        return SmtddEvaluator.evaluate(evaluator.root, evaluator.binaryOrder, evaluationContext());
    }

}
