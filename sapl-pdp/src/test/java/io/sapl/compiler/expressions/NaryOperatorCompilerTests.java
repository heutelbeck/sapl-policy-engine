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

import io.sapl.api.model.*;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Map;

import static io.sapl.api.model.Value.of;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for N-ary operator compilation: XOR (^), Sum (+), Product (*).
 * <p>
 * Verifies cost-stratified evaluation:
 * <ul>
 * <li>Values folded at compile time</li>
 * <li>Pures evaluated before stream subscription</li>
 * <li>Errors propagate early without unnecessary evaluation</li>
 * </ul>
 */
@DisplayName("NaryOperatorCompiler")
class NaryOperatorCompilerTests {

    @Nested
    @DisplayName("xor")
    class XorTests {

        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("when all values then fold at compile time")
        @CsvSource({ "true ^ true ^ true,   true", "true ^ true ^ false,  false", "true ^ false ^ true,  false",
                "true ^ false ^ false, true", "false ^ true ^ true,  false", "false ^ true ^ false, true",
                "false ^ false ^ true, true", "false ^ false ^ false, false" })
        void whenAllValuesThenFoldAtCompileTime(String expr, boolean expected) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(Value.class).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @Test
        @DisplayName("when four operands then correct result")
        void whenFourOperandsThenCorrectResult() {
            assertCompilesTo("true ^ true ^ true ^ true", Value.FALSE);
        }

        @Test
        @DisplayName("when value with subscription element then returns pure operator")
        void whenValueWithSubscriptionElementThenReturnsPureOperator() {
            assertThat(compileExpression("true ^ subject")).isInstanceOf(PureOperator.class);
        }

        @Test
        @DisplayName("when value with variable then evaluates correctly")
        void whenValueWithVariableThenEvaluatesCorrectly() {
            assertEvaluatesTo("true ^ flag ^ false", Map.of("flag", Value.TRUE), Value.FALSE);
        }

        @Test
        @DisplayName("when type mismatch in values then compile time error")
        void whenTypeMismatchInValuesThenCompileTimeError() {
            assertCompilesToError("true ^ 5 ^ false");
        }

        @Test
        @DisplayName("when type mismatch in pure then runtime error")
        void whenTypeMismatchInPureThenRuntimeError() {
            val result = evaluateExpression("true ^ notBoolean", testContext(Map.of("notBoolean", of("hello"))));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("sum")
    class SumTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(arguments("when all values then fold at compile time", "1 + 2 + 3", of(6)),
                    arguments("when many operands then correct result", "1 + 2 + 3 + 4 + 5", of(15)));
        }

        @Test
        @DisplayName("when decimals then correct result")
        void whenDecimalsThenCorrectResult() {
            val compiled = compileExpression("1.5 + 2.5 + 3.0");
            assertThat(compiled).isInstanceOf(NumberValue.class)
                    .satisfies(c -> assertThat(((NumberValue) c).value()).isEqualByComparingTo(new BigDecimal("7.0")));
        }

        @Test
        @DisplayName("when value with subscription element then returns pure operator")
        void whenValueWithSubscriptionElementThenReturnsPureOperator() {
            assertThat(compileExpression("1 + subject + 3")).isInstanceOf(PureOperator.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates to the expected value")
        @MethodSource("whenEvaluatedThenYieldsExpectedValueCases")
        void whenEvaluatedThenYieldsExpectedValue(String description, String source, Map<String, Value> variables,
                Value expected) {
            assertEvaluatesTo(source, variables, expected);
        }

        static Stream<Arguments> whenEvaluatedThenYieldsExpectedValueCases() {
            return Stream.of(
                    arguments("when value with variable then evaluates correctly", "1 + x + 3", Map.of("x", of(10)),
                            of(14)),
                    arguments("when multiple variables then evaluates correctly", "a + b + c",
                            Map.of("a", of(1), "b", of(2), "c", of(3)), of(6)));
        }

        @Test
        @DisplayName("when type mismatch in values then compile time error")
        void whenTypeMismatchInValuesThenCompileTimeError() {
            assertCompilesToError("1 + \"hello\" + 3");
        }

        @Test
        @DisplayName("when type mismatch in pure then runtime error")
        void whenTypeMismatchInPureThenRuntimeError() {
            val result = evaluateExpression("1 + notNumber + 3", testContext(Map.of("notNumber", of("text"))));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when error in values then compile time error")
        void whenErrorInValuesThenCompileTimeError() {
            assertThat(compileExpression("undefined + 1 + 2")).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("product")
    class ProductTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(arguments("when all values then fold at compile time", "2 * 3 * 4", of(24)),
                    arguments("when many operands then correct result", "1 * 2 * 3 * 4 * 5", of(120)),
                    arguments("when includes zero then result is zero", "5 * 0 * 100", of(0)));
        }

        @Test
        @DisplayName("when decimals then correct result")
        void whenDecimalsThenCorrectResult() {
            val compiled = compileExpression("1.5 * 2.0 * 3.0");
            assertThat(compiled).isInstanceOf(NumberValue.class)
                    .satisfies(c -> assertThat(((NumberValue) c).value()).isEqualByComparingTo(new BigDecimal("9.0")));
        }

        @Test
        @DisplayName("when value with subscription element then returns pure operator")
        void whenValueWithSubscriptionElementThenReturnsPureOperator() {
            assertThat(compileExpression("2 * subject * 3")).isInstanceOf(PureOperator.class);
        }

        @Test
        @DisplayName("when value with variable then evaluates correctly")
        void whenValueWithVariableThenEvaluatesCorrectly() {
            assertEvaluatesTo("2 * x * 3", Map.of("x", of(5)), of(30));
        }

        @Test
        @DisplayName("when type mismatch in values then compile time error")
        void whenTypeMismatchInValuesThenCompileTimeError() {
            assertThat(compileExpression("2 * true * 3")).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when type mismatch in pure then runtime error")
        void whenTypeMismatchInPureThenRuntimeError() {
            val array  = ArrayValue.builder().add(of(1)).add(of(2)).add(of(3)).build();
            val result = evaluateExpression("2 * notNumber", testContext(Map.of("notNumber", array)));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when zero times error then error not zero")
        void whenZeroTimesErrorThenErrorNotZero() {
            // 0 * undefined should be ERROR, not 0
            assertThat(compileExpression("0 * undefined")).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when zero times pure error then error not zero")
        void whenZeroTimesPureErrorThenErrorNotZero() {
            val result = evaluateExpression("0 * broken",
                    testContext(Map.of("broken", Value.error("variable is broken"))));
            assertThat(result).isInstanceOf(ErrorValue.class)
                    .satisfies(r -> assertThat(((ErrorValue) r).message()).contains("broken"));
        }

        @Test
        @DisplayName("when zero in middle still evaluates rest")
        void whenZeroInMiddleStillEvaluatesRest() {
            val result = evaluateExpression("5 * 0 * broken", testContext(Map.of("broken", Value.error("broken"))));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("strata")
    class StrataTests {

        @ParameterizedTest(name = "{0} -> {1}")
        @DisplayName("when expression then returns expected type")
        @CsvSource({ "1 + 2 + 3,   Value", "1 + subject + 3,   PureOperator",
                "subject + action + resource,   PureOperator" })
        void whenExpressionThenReturnsExpectedType(String expr, String expectedType) {
            val compiled = compileExpression(expr);
            if ("Value".equals(expectedType)) {
                assertThat(compiled).isInstanceOf(Value.class);
            } else {
                assertThat(compiled).isInstanceOf(PureOperator.class);
            }
        }

        @Test
        @DisplayName("when value error first then no further evaluation")
        void whenValueErrorFirstThenNoFurtherEvaluation() {
            assertThat(compileExpression("undefined + 1 + 2")).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when value error middle then stops at error")
        void whenValueErrorMiddleThenStopsAtError() {
            assertThat(compileExpression("1 + undefined + 2")).isInstanceOf(ErrorValue.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when a known operand failed then its error is the result wherever it stands")
        @ValueSource(strings = { "broken ^ true ^ true", "true ^ broken ^ true", "true ^ true ^ broken",
                "5 ^ broken ^ true", "subject ^ true ^ broken", "broken * 2 * 2", "2 * broken * 2", "2 * 2 * broken",
                "2 * subject * broken" })
        void whenKnownOperandFailedThenItsErrorIsTheResult(String source) {
            val broken   = Value.error("The directory is not reachable.");
            val compiled = compileExpression(source, testContext(Map.of("broken", broken)).compilationContext());
            assertThat(compiled).isEqualTo(broken);
        }
    }

    @Nested
    @DisplayName("depends on subscription")
    class DependsOnSubscriptionTests {

        @Test
        @DisplayName("when subscription element then result depends on subscription")
        void whenSubscriptionElementThenResultDependsOnSubscription() {
            val compiled = compileExpression("1 + subject + 2");
            assertThat(compiled).isInstanceOf(PureOperator.class)
                    .satisfies(c -> assertThat(((PureOperator) c).isDependingOnSubscription()).isTrue());
        }
    }

    @Nested
    @DisplayName("evaluation")
    class EvaluationTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates to the expected value")
        @MethodSource("whenEvaluatedThenYieldsExpectedValueCases")
        void whenEvaluatedThenYieldsExpectedValue(String description, String source, Map<String, Value> variables,
                Value expected) {
            assertEvaluatesTo(source, variables, expected);
        }

        static Stream<Arguments> whenEvaluatedThenYieldsExpectedValueCases() {
            return Stream.of(
                    arguments("xor variable evaluates to true", "false ^ flag", Map.of("flag", Value.TRUE), Value.TRUE),
                    arguments("xor multiple variables", "a ^ b ^ c",
                            Map.of("a", Value.TRUE, "b", Value.FALSE, "c", Value.TRUE), Value.FALSE),
                    arguments("sum single variable", "x + 5", Map.of("x", of(10)), of(15)),
                    arguments("sum multiple variables", "a + b + c + 10", Map.of("a", of(1), "b", of(2), "c", of(3)),
                            of(16)),
                    arguments("product single variable", "x * 4", Map.of("x", of(7)), of(28)),
                    arguments("product multiple variables", "a * b * c * 2", Map.of("a", of(2), "b", of(3), "c", of(4)),
                            of(48)));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates to an error")
        @MethodSource("whenEvaluatedThenYieldsErrorCases")
        void whenEvaluatedThenYieldsError(String description, String source, Map<String, Value> variables) {
            assertEvaluatesToError(source, variables);
        }

        static Stream<Arguments> whenEvaluatedThenYieldsErrorCases() {
            return Stream.of(arguments("xor variable type mismatch error", "true ^ x", Map.of("x", of(123))),
                    arguments("sum variable type mismatch error", "1 + x", Map.of("x", of("not a number"))),
                    arguments("product variable type mismatch error", "2 * x", Map.of("x", Value.TRUE)));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(arguments("xor compile time folding", "true ^ false ^ true", Value.FALSE),
                    arguments("sum compile time folding", "10 + 20 + 30", of(60)),
                    arguments("product compile time folding", "2 * 3 * 4 * 5", of(120)));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to an error")
        @MethodSource("whenCompiledThenYieldsErrorCases")
        void whenCompiledThenYieldsError(String description, String source) {
            assertCompilesToError(source);
        }

        static Stream<Arguments> whenCompiledThenYieldsErrorCases() {
            return Stream.of(arguments("xor compile time error", "true ^ \"string\" ^ false"),
                    arguments("sum compile time error", "1 + true + 3"),
                    arguments("product compile time error", "2 * \"text\" * 4"));
        }

    }

    @Nested
    @DisplayName("key step dependent")
    class KeyStepDependentTests {

        @Test
        @DisplayName("when value with pure property access then returns pure operator")
        void whenValueWithPurePropertyAccessThenReturnsPureOperator() {
            assertThat(compileExpression("1 + (subject.x) + 3")).isInstanceOf(PureOperator.class);
        }

        @Test
        @DisplayName("when multiple subscription element property access then evaluates correctly")
        void whenMultipleSubscriptionElementPropertyAccessThenEvaluatesCorrectly() {
            val subjectValue = ObjectValue.builder().put("a", of(1)).put("b", of(2)).put("c", of(3)).build();
            assertPureEvaluatesToWithSubject("(subject.a) + (subject.b) + (subject.c)", subjectValue, of(6));
        }
    }

    @Nested
    @DisplayName("stream operator")
    class StreamOperatorTests {

        @Test
        @DisplayName("when values and stream then returns stream operator")
        void whenValuesAndStreamThenReturnsStreamOperator() {
            val compiled = compileExpression("1 + <test.attr> + 2");
            assertThat(compiled).isInstanceOf(StreamOperator.class);
        }

        @Test
        @DisplayName("when stream emits value then combines with values")
        void whenStreamEmitsValueThenCombinesWithValues() {
            val value = evaluate("1 + <test.attr> + 2").with("test.attr", of(10)).value();
            assertThat(value).isEqualTo(of(13));
        }

        @Test
        @DisplayName("when multiple streams then combine latest")
        void whenMultipleStreamsThenCombineLatest() {
            val value = evaluate("<a.attr> + <b.attr>").with("a.attr", of(5)).with("b.attr", of(3)).value();
            assertThat(value).isEqualTo(of(8));
        }

        @Test
        @DisplayName("when stream with product then multiplies correctly")
        void whenStreamWithProductThenMultipliesCorrectly() {
            val value = evaluate("2 * <test.attr> * 3").with("test.attr", of(7)).value();
            assertThat(value).isEqualTo(of(42));
        }

        @Test
        @DisplayName("when stream with xor then xors correctly")
        void whenStreamWithXorThenXorsCorrectly() {
            val value = evaluate("true ^ <test.attr> ^ false").with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("when stream emits error then propagates error")
        void whenStreamEmitsErrorThenPropagatesError() {
            val value = evaluate("1 + <test.attr> + 2").with("test.attr", Value.error("Stream errors")).value();
            assertThat(value).isInstanceOf(ErrorValue.class)
                    .satisfies(v -> assertThat(((ErrorValue) v).message()).contains("Stream errors"));
        }

        @Test
        @DisplayName("when stream with type mismatch then returns error")
        void whenStreamWithTypeMismatchThenReturnsError() {
            val value = evaluate("1 + <test.attr> + 2").with("test.attr", of("not a number")).value();
            assertThat(value).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when values and pures and stream then all combined")
        void whenValuesAndPuresAndStreamThenAllCombined() {
            val value = evaluate("1 + x + <test.attr>").withVariables(Map.of("x", of(10))).with("test.attr", of(100))
                    .value();
            assertThat(value).isEqualTo(of(111));
        }

        @Test
        @DisplayName("when zero times error stream then error not zero")
        void whenZeroTimesErrorStreamThenErrorNotZero() {
            val value = evaluate("0 * <test.attr>").with("test.attr", Value.error("attribute failed")).value();
            assertThat(value).isInstanceOf(ErrorValue.class)
                    .satisfies(v -> assertThat(((ErrorValue) v).message()).contains("attribute failed"));
        }
    }

}
