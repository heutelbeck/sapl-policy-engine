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
package io.sapl.compiler.expressions;

import io.sapl.api.model.Unbound;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.ast.BinaryOperatorType;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("StratifiedBooleanOperationCompiler")
class StratifiedBooleanOperationCompilerTests {

    @Nested
    @DisplayName("and constant folding")
    class AndConstantFolding {

        @DisplayName("truth table")
        @ParameterizedTest(name = "{0} && {1} = {2}")
        @CsvSource({ "true,  true,  true", "true,  false, false", "false, true,  false", "false, false, false" })
        void truthTable(boolean left, boolean right, boolean expected) {
            val result = evaluateExpression(left + " && " + right);
            assertThat(result).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @Test
        @DisplayName("when left short circuits then constant folded")
        void whenLeftShortCircuitsThenConstantFolded() {
            // false && anything = false (short-circuit at compile time)
            val compiled = compileExpression("false && true");
            assertThat(compiled).isEqualTo(Value.FALSE);
        }
    }

    @Nested
    @DisplayName("or constant folding")
    class OrConstantFolding {

        @DisplayName("truth table")
        @ParameterizedTest(name = "{0} || {1} = {2}")
        @CsvSource({ "true,  true,  true", "true,  false, true", "false, true,  true", "false, false, false" })
        void truthTable(boolean left, boolean right, boolean expected) {
            val result = evaluateExpression(left + " || " + right);
            assertThat(result).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @Test
        @DisplayName("when left short circuits then constant folded")
        void whenLeftShortCircuitsThenConstantFolded() {
            // true || anything = true (short-circuit at compile time)
            val compiled = compileExpression("true || false");
            assertThat(compiled).isEqualTo(Value.TRUE);
        }
    }

    @Nested
    @DisplayName("type errors")
    class TypeErrors {

        @ParameterizedTest(name = "{0}")
        @DisplayName("when non Boolean then error")
        @ValueSource(strings = { "1 && true", "true && 1", "\"text\" || false", "false || \"text\"" })
        void whenNonBooleanThenError(String expr) {
            val result = evaluateExpression(expr);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("unknown function error propagates through && instead of type mismatch")
        void whenUnknownFunctionInAndThenErrorMentionsFunctionName() {
            val result = evaluateExpression("nonexisting.fn(subject) && subject.x");
            assertThat(result).isInstanceOf(ErrorValue.class)
                    .satisfies(r -> assertThat(((ErrorValue) r).message()).contains("nonexisting.fn"));
        }

        @Test
        @DisplayName("unknown function error propagates through || instead of type mismatch")
        void whenUnknownFunctionInOrThenErrorMentionsFunctionName() {
            val result = evaluateExpression("nonexisting.fn(subject) || subject.x");
            assertThat(result).isInstanceOf(ErrorValue.class)
                    .satisfies(r -> assertThat(((ErrorValue) r).message()).contains("nonexisting.fn"));
        }
    }

    @Nested
    @DisplayName("pure operators")
    class PureOperators {

        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("when pure operands then evaluates correctly")
        @CsvSource({ "(1 == 1) && true,   true", "false || (2 > 1),   true", "(1 == 1) && (2 == 2), true",
                "(1 != 1) && (2 == 2), false", "(1 != 1) || (2 == 2), true", "(1 == 1) || (2 != 2), true" })
        void whenPureOperandsThenEvaluatesCorrectly(String expr, boolean expected) {
            val result = evaluateExpression(expr);
            assertThat(result).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }
    }

    @Nested
    @DisplayName("stream short circuit")
    class StreamShortCircuit {

        @Test
        @DisplayName("when and with stream on right and left false then short circuits at compile time")
        void whenAndWithStreamOnRightAndLeftFalseThenShortCircuitsAtCompileTime() {
            val compiled = compileExpression("false && <test.attr>");

            // false && stream should short-circuit at compile time
            assertThat(compiled).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("when or with stream on right and left true then short circuits at compile time")
        void whenOrWithStreamOnRightAndLeftTrueThenShortCircuitsAtCompileTime() {
            val compiled = compileExpression("true || <test.attr>");

            // true || stream should short-circuit at compile time
            assertThat(compiled).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when and with stream on right and left true then returns stream")
        void whenAndWithStreamOnRightAndLeftTrueThenReturnsStream() {
            val value = evaluate("true && <test.attr>").with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when or with stream on right and left false then returns stream")
        void whenOrWithStreamOnRightAndLeftFalseThenReturnsStream() {
            val value = evaluate("false || <test.attr>").with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when stream and stream left emits false then short circuits right")
        void whenStreamAndStreamLeftEmitsFalseThenShortCircuitsRight() {
            // Drives <test.left> && <test.right> through left transitions
            // FALSE -> TRUE -> FALSE, asserting that the right side is only
            // present in the dependency map when left is TRUE (lazy short-circuit
            // and lazy re-subscribe).
            val driver = evaluate("<test.left> && <test.right>");

            // Round 1: discover left.
            driver.step();

            // Round 2: left=FALSE. Lazy short-circuits. Right never inspected.
            driver.with("test.left", Value.FALSE);
            val r2 = driver.step();
            assertThat(r2).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("test.left"));

            // Round 3: left=TRUE. Right discovered. Not yet bound.
            driver.with("test.left", Value.TRUE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(Unbound.INSTANCE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("test.left", "test.right"));

            // Round 4: bind right=TRUE. Both resolve.
            driver.with("test.right", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);

            // Round 5: left flips back to FALSE. Right unsubscribed.
            driver.with("test.left", Value.FALSE);
            val r5 = driver.step();
            assertThat(r5).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("test.left"));
        }
    }

    @Nested
    @DisplayName("Eager stream operators")
    class EagerStreamOperators {

        @Test
        @DisplayName("& with two streams evaluates both sides")
        void whenEagerAndWithTwoStreamsThenBothSubscribed() {
            val value = evaluate("<test.left> & <test.right>").with("test.left", Value.TRUE)
                    .with("test.right", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("| with two streams evaluates both sides")
        void whenEagerOrWithTwoStreamsThenBothSubscribed() {
            val value = evaluate("<test.left> | <test.right>").with("test.left", Value.FALSE)
                    .with("test.right", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("& does not short-circuit when left is false")
        void whenEagerAndLeftFalseThenRightStillEvaluated() {
            val value = evaluate("<test.left> & <test.right>").with("test.left", Value.FALSE)
                    .with("test.right", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("| does not short-circuit when left is true")
        void whenEagerOrLeftTrueThenRightStillEvaluated() {
            val value = evaluate("<test.left> | <test.right>").with("test.left", Value.TRUE)
                    .with("test.right", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }
    }

    @DisplayName("an operator that is no conjunction and no disjunction is refused")
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = BinaryOperatorType.class, mode = EnumSource.Mode.EXCLUDE, names = { "LAZY_AND", "EAGER_AND",
            "LAZY_OR", "EAGER_OR" })
    void whenOperatorIsNoConjunctionAndNoDisjunctionThenCompilerRefuses(BinaryOperatorType operator) {
        assertThatThrownBy(() -> StratifiedBooleanOperationCompiler.compile(Value.TRUE, Value.TRUE, operator, null))
                .isInstanceOf(SaplCompilerException.class)
                .hasMessage(StratifiedBooleanOperationCompiler.ERROR_NOT_A_BOOLEAN_OPERATOR.formatted(operator));
    }

}
