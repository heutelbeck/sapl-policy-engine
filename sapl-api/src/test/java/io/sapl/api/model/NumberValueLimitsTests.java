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
package io.sapl.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("NumberValueLimits")
class NumberValueLimitsTests {

    static Stream<Arguments> numbersWithinLimits() {
        return Stream.of(arguments("zero", BigDecimal.ZERO), arguments("small decimal", new BigDecimal("2.5")),
                arguments("large but bounded", new BigDecimal("1E1000")),
                arguments("negative scale at the bound", new BigDecimal("1E-1000")),
                arguments("the most digits", new BigDecimal("1".repeat(NumberValueLimits.MAX_DIGITS))));
    }

    static Stream<Arguments> numbersWithoutRepresentation() {
        return Stream.of(arguments("extreme negative scale", new BigDecimal("1E1000001")),
                arguments("extreme positive scale", new BigDecimal("1E-1000001")),
                arguments("one digit more than the model holds",
                        new BigDecimal("1".repeat(NumberValueLimits.MAX_DIGITS + 1))),
                arguments("the largest scale", new BigDecimal(BigInteger.ONE, Integer.MAX_VALUE)),
                arguments("the smallest scale", new BigDecimal(BigInteger.ONE, Integer.MIN_VALUE)),
                arguments("trailing zeros at the smallest scale",
                        new BigDecimal(BigInteger.valueOf(100), Integer.MIN_VALUE)),
                arguments("a scale that only more digits could reduce", new BigDecimal("1E2000")));
    }

    static Stream<Arguments> numbersToFit() {
        return Stream.of(
                arguments("trailing zeros beyond the digits",
                        new BigDecimal("1." + "0".repeat(NumberValueLimits.MAX_DIGITS + 500))),
                arguments("a scale beyond the bound that zeros absorb", new BigDecimal("1E1500")),
                arguments("zero with an extreme scale", new BigDecimal("0E-1000000")));
    }

    @Nested
    @DisplayName("boundedNumber")
    class BoundedNumber {

        @ParameterizedTest(name = "{0}")
        @DisplayName("admits a number within the precision and scale bounds")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithinLimits")
        void whenWithinBoundsThenNumberValue(String description, BigDecimal value) {
            assertThat(NumberValueLimits.boundedNumber(value)).isInstanceOf(NumberValue.class)
                    .isEqualTo(Value.of(value));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a number that has no representation within the bounds")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithoutRepresentation")
        void whenExceedsBoundsThenError(String description, BigDecimal value) {
            assertThat(NumberValueLimits.boundedNumber(value)).isInstanceOf(ErrorValue.class);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersToFit")
        @DisplayName("fits a number whose value has a representation within the bounds")
        void whenValueFitsThenSameValue(String description, BigDecimal value) {
            assertThat(NumberValueLimits.boundedNumber(value)).isInstanceOfSatisfying(NumberValue.class,
                    number -> assertThat(number.value()).isEqualByComparingTo(value));
        }

    }

    @Nested
    @DisplayName("fitted")
    class Fitted {

        @ParameterizedTest(name = "{0}")
        @DisplayName("keeps a number within the bounds as it is held")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithinLimits")
        void whenWithinBoundsThenSameNumber(String description, BigDecimal value) {
            assertThat(NumberValueLimits.fitted(value)).isSameAs(value);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersToFit")
        @DisplayName("gives the same value within the bounds for a number held beyond them")
        void whenValueFitsThenSameValueWithinBounds(String description, BigDecimal value) {
            assertThat(NumberValueLimits.fitted(value)).isEqualByComparingTo(value).satisfies(fitted -> {
                assertThat(fitted.precision()).isLessThanOrEqualTo(NumberValueLimits.MAX_DIGITS);
                assertThat(Math.abs(fitted.scale())).isLessThanOrEqualTo(NumberValueLimits.MAX_SCALE);
            });
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithoutRepresentation")
        @DisplayName("gives nothing for a number that has no representation within the bounds")
        void whenExceedsBoundsThenNull(String description, BigDecimal value) {
            assertThat(NumberValueLimits.fitted(value)).isNull();
        }
    }

    @Nested
    @DisplayName("parseBoundedNumber")
    class ParseBoundedNumber {

        @Test
        @DisplayName("parses a valid literal within the bounds")
        void whenValidLiteralThenNumberValue() {
            assertThat(NumberValueLimits.parseBoundedNumber("123.45")).isInstanceOf(NumberValue.class)
                    .isEqualTo(Value.of(new BigDecimal("123.45")));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("fails closed on an over-long, malformed, or out-of-bounds literal")
        void whenInvalidOrOutOfBoundsThenError(String description, String literal) {
            assertThat(NumberValueLimits.parseBoundedNumber(literal)).isInstanceOf(ErrorValue.class);
        }

        static Stream<Arguments> whenInvalidOrOutOfBoundsThenError() {
            return Stream.of(arguments("over-long literal", "1".repeat(1001)),
                    arguments("extreme exponent", "1E1000001"), arguments("not a number", "not-a-number"),
                    arguments("empty", ""), arguments("Arabic-Indic digits", "١٢"), arguments("fullwidth digits", "１２"),
                    arguments("an ASCII digit followed by a Devanagari digit", "1२"),
                    arguments("a fullwidth digit in the exponent", "1E２"));
        }
    }
}
