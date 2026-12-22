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
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.sapl.compiler.index.IndexTestFixtures.configurablePredicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.bitsetOf;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.eqPredicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.extractPredicates;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.stubOperand;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("EvaluationOrder")
class EvaluationOrderTests {

    private static EvaluationOrder orderOf(List<BooleanFormula> formulas) {
        return EvaluationOrder.of(PredicateGrouping.of(extractPredicates(formulas)));
    }

    @Test
    @DisplayName("the operands come first, the operand compared with more constants at the lower level")
    void whenGroupsDifferInConstantsThenTheOperandWithMoreConstantsHasTheLowerLevel() {
        val role       = stubOperand(100L);
        val department = stubOperand(200L);
        val formulas   = List.<BooleanFormula>of(
                new And(new Atom(eqPredicate(department, Value.of("x"))), new Atom(eqPredicate(role, Value.of("a")))),
                new And(new Atom(eqPredicate(department, Value.of("y"))), new Atom(eqPredicate(role, Value.of("b")))),
                new Atom(eqPredicate(role, Value.of("c"))));

        val order = orderOf(formulas);

        assertThat(order).satisfies(o -> {
            assertThat(o.operandCount()).isEqualTo(2);
            assertThat(o.groupAt(0).getOperand()).isSameAs(role);
            assertThat(o.groupAt(1).getOperand()).isSameAs(department);
            assertThat(o.size()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("the ungrouped predicates follow the operands, the predicate in more formulas at the lower level")
    void whenUngroupedPredicatesDifferInFormulasThenThePredicateInMoreFormulasHasTheLowerLevel() {
        val role     = stubOperand(100L);
        val inOne    = configurablePredicate(1L);
        val inTwo    = configurablePredicate(2L);
        val formulas = List.<BooleanFormula>of(
                new And(new Atom(eqPredicate(role, Value.of("a"))), new Atom(inOne), new Atom(inTwo)),
                new And(new Atom(eqPredicate(role, Value.of("b"))), new Atom(inTwo)));

        val order = orderOf(formulas);

        assertThat(order).satisfies(o -> {
            assertThat(o.operandCount()).isEqualTo(1);
            assertThat(o.levelOf(inTwo)).isEqualTo(1);
            assertThat(o.levelOf(inOne)).isEqualTo(2);
            assertThat(o.predicateAt(1)).isEqualTo(inTwo);
            assertThat(o.predicateAt(2)).isEqualTo(inOne);
            assertThat(o.errorFallbackFormulas(1)).isEqualTo(bitsetOf(0, 1));
            assertThat(o.errorFallbackFormulas(2)).isEqualTo(bitsetOf(0));
            assertThat(o.size()).isEqualTo(3);
        });
    }

    @Test
    @DisplayName("ungrouped predicates in the same number of formulas are ordered by their semantic hash")
    void whenUngroupedPredicatesAreInTheSameNumberOfFormulasThenTheSemanticHashOrdersThem() {
        val higherHash = configurablePredicate(7L);
        val lowerHash  = configurablePredicate(3L);
        val formulas   = List.<BooleanFormula>of(new Atom(higherHash), new Atom(lowerHash));

        val order = orderOf(formulas);

        assertThat(order).satisfies(o -> {
            assertThat(o.levelOf(lowerHash)).isZero();
            assertThat(o.levelOf(higherHash)).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("a grouped predicate has no level, its operand has one")
    void whenAPredicateIsGroupedThenItHasNoLevel() {
        val role     = stubOperand(100L);
        val grouped  = eqPredicate(role, Value.of("a"));
        val formulas = List.<BooleanFormula>of(new Atom(grouped), new Atom(eqPredicate(role, Value.of("b"))));

        assertThat(orderOf(formulas).levelOf(grouped)).isEqualTo(EvaluationOrder.NO_LEVEL);
    }

}
