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
package io.sapl.compiler.operators;

import static io.sapl.util.SaplTesting.TEST_LOCATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.function.BinaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;

@DisplayName("Arithmetic results stay within the value model")
class ArithmeticOperatorsRangeTests {

    private static final BinaryOperator<Value> ADD = (a, b) -> ArithmeticOperators.add(a, b, TEST_LOCATION);
    private static final BinaryOperator<Value> SUB = (a, b) -> ArithmeticOperators.subtract(a, b, TEST_LOCATION);
    private static final BinaryOperator<Value> MUL = (a, b) -> ArithmeticOperators.multiply(a, b, TEST_LOCATION);
    private static final BinaryOperator<Value> DIV = (a, b) -> ArithmeticOperators.divide(a, b, TEST_LOCATION);
    private static final BinaryOperator<Value> MOD = (a, b) -> ArithmeticOperators.modulo(a, b, TEST_LOCATION);

    private static Value number(String literal) {
        return new NumberValue(new BigDecimal(literal));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a result outside the value model is an error at the operator")
    void whenResultIsOutsideValueModelThenErrorWithLocation(String expression, BinaryOperator<Value> operator,
            String left, String right) {
        assertThat(operator.apply(number(left), number(right))).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error).extracting(ErrorValue::message, ErrorValue::location)
                        .containsExactly(ArithmeticOperators.ERROR_NUMERIC_OVERFLOW, TEST_LOCATION));
    }

    static Stream<Arguments> whenResultIsOutsideValueModelThenErrorWithLocation() {
        return Stream.of(arguments("1E+1000 * 1E+1000", MUL, "1E+1000", "1E+1000"),
                arguments("1E-1000 * 1E-1000", MUL, "1E-1000", "1E-1000"),
                arguments("1E-1000 / 1E+1000", DIV, "1E-1000", "1E+1000"),
                arguments("1E+1000 / 1E-1000", DIV, "1E+1000", "1E-1000"),
                arguments("1 / 3E+1000", DIV, "1", "3E+1000"));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a result at the limits of the value model is a number within them")
    void whenResultIsAtTheLimitThenNumberWithinLimits(String expression, BinaryOperator<Value> operator, String left,
            String right, String expected) {
        assertThat(operator.apply(number(left), number(right))).isInstanceOfSatisfying(NumberValue.class,
                result -> assertThat(result.value()).isEqualByComparingTo(expected).satisfies(value -> {
                    assertThat(Math.abs(value.scale())).isLessThanOrEqualTo(NumberValueLimits.MAX_SCALE);
                    assertThat(value.precision()).isLessThanOrEqualTo(NumberValueLimits.MAX_DIGITS);
                }));
    }

    static Stream<Arguments> whenResultIsAtTheLimitThenNumberWithinLimits() {
        return Stream.of(arguments("1E+500 * 1E+500", MUL, "1E+500", "1E+500", "1E+1000"),
                arguments("1E-500 * 1E-500", MUL, "1E-500", "1E-500", "1E-1000"),
                arguments("1E+1000 * 10", MUL, "1E+1000", "10", "1E+1001"),
                arguments("1E+1000 * 1E+999", MUL, "1E+1000", "1E+999", "1E+1999"),
                arguments("1E-500 / 1E+500", DIV, "1E-500", "1E+500", "1E-1000"),
                arguments("9E+1000 + 9E+1000", ADD, "9E+1000", "9E+1000", "1.8E+1001"),
                arguments("1E+1000 - 1E-1000", SUB, "1E+1000", "1E-1000", "1E+1000"),
                arguments("7E+1000 % 4E+1000", MOD, "7E+1000", "4E+1000", "3E+1000"));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("ordinary results are exact, and a whole result has no scale")
    void whenResultIsOrdinaryThenItIsExact(String expression, BinaryOperator<Value> operator, String left, String right,
            String expected) {
        assertThat(operator.apply(number(left), number(right))).isInstanceOfSatisfying(NumberValue.class,
                result -> assertThat(result.value()).isEqualTo(new BigDecimal(expected)));
    }

    static Stream<Arguments> whenResultIsOrdinaryThenItIsExact() {
        return Stream.of(arguments("0.1 + 0.2", ADD, "0.1", "0.2", "0.3"),
                arguments("2.50 + 1.25", ADD, "2.50", "1.25", "3.75"), arguments("1.0 - 0.9", SUB, "1.0", "0.9", "0.1"),
                arguments("2.50 * 2", MUL, "2.50", "2", "5"), arguments("2.50 * 3", MUL, "2.50", "3", "7.50"),
                arguments("1.0 * 1.5", MUL, "1.0", "1.5", "1.5"),
                arguments("1 / 3", DIV, "1", "3", "0.3333333333333333333333333333333333"),
                arguments("7.5 % 2", MOD, "7.5", "2", "1.5"));
    }
}
