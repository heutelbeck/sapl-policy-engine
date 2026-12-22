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
package io.sapl.benchmark.sapl4;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.api.model.BooleanExpression;
import io.sapl.api.model.BooleanExpression.And;
import io.sapl.api.model.BooleanExpression.Atom;
import io.sapl.api.model.BooleanExpression.Constant;
import io.sapl.api.model.BooleanExpression.Not;
import io.sapl.api.model.BooleanExpression.Or;
import io.sapl.api.model.IndexPredicate;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.index.smtdd.SemanticVariableOrder;
import io.sapl.compiler.index.smtdd.SmtddBuilder;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("Semantic analysis diagnostic for hospital scenarios")
class SemanticAnalysisDiagnosticTests {

    private static final int[] HOSPITAL_SCALES = { 1, 5, 50, 300 };

    // Smoke runs keep only small scales (<= this). The full scaled range runs
    // under the it profile (-Dsapl.fullTests=true).
    private static final int SMOKE_MAX_SCALE = 10;

    @MethodSource("hospitalScales")
    @ParameterizedTest(name = "hospital-{0}")
    @DisplayName("analyze predicate grouping in hospital scenario")
    void whenHospitalThenAnalyzeGrouping(int departments) {
        val scenario = ScenarioFactory.create("hospital-" + departments, 42L);
        val flags    = ObjectValue.builder().put("indexing", Value.of("NAIVE")).build();

        // Build the PDP to get the function and attribute brokers, then compile the
        // documents directly.
        val components = scenario.buildPdp(flags);
        val pdpData    = new PdpData(scenario.variables(), Value.EMPTY_OBJECT);
        val ctx        = new CompilationContext(pdpData, components.functionBroker());
        ctx.setCompilerOptions(CompilerOptions.of(flags));

        val policies  = scenario.policies().get();
        val documents = new ArrayList<CompiledDocument>();
        for (val source : policies) {
            documents.add(DocumentCompiler.compileDocument(source, ctx));
        }
        components.close();

        val allPredicatesPerFormula = new ArrayList<List<IndexPredicate>>();
        var formulaCount            = 0;

        for (val document : documents) {
            val expression = document.isApplicable();
            if (expression instanceof PureOperator pureOp) {
                val predicates = new ArrayList<IndexPredicate>();
                collectPredicates(pureOp.booleanExpression(), predicates);
                allPredicatesPerFormula.add(predicates);
                formulaCount++;
            }
        }

        val result = SemanticVariableOrder.analyze(allPredicatesPerFormula);

        // Extract the Boolean expressions for the BDD construction.
        val booleanExpressions = new ArrayList<BooleanExpression>();
        for (val document : documents) {
            if (document.isApplicable() instanceof PureOperator pureOp) {
                booleanExpressions.add(pureOp.booleanExpression());
            }
        }

        // The scenario must yield indexable formulas. Otherwise the build below is
        // vacuous.
        assertThat(formulaCount).isPositive();

        // The SMTDD must build for the hospital scenario without exceeding the
        // node limit.
        assertThatCode(
                () -> SmtddBuilder.build(result, booleanExpressions, 0, CompilerOptions.DEFAULTS.maxIndexDepth()))
                .doesNotThrowAnyException();
    }

    static IntStream hospitalScales() {
        val full = Boolean.getBoolean("sapl.fullTests");
        return IntStream.of(HOSPITAL_SCALES).filter(scale -> full || scale <= SMOKE_MAX_SCALE);
    }

    private static void collectPredicates(BooleanExpression expression, List<IndexPredicate> result) {
        switch (expression) {
        case Constant ignored    -> {}
        case Atom(var predicate) -> {
            if (!result.contains(predicate)) {
                result.add(predicate);
            }
        }
        case Not(var operand)    -> collectPredicates(operand, result);
        case Or(var operands)    -> operands.forEach(op -> collectPredicates(op, result));
        case And(var operands)   -> operands.forEach(op -> collectPredicates(op, result));
        }
    }

}
