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
package io.sapl.functions.libraries;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Numbers computed by functions stay within the value model")
class NumberRangeOfFunctionsTests {

    private static final NumberValue LARGEST_POWER  = number("1E+1000");
    private static final NumberValue SMALLEST_POWER = number("1E-1000");

    private static NumberValue number(String literal) {
        return new NumberValue(new BigDecimal(literal));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("a result outside the value model is an error")
    void whenResultIsOutsideValueModelThenError(String expression, Value result) {
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> whenResultIsOutsideValueModelThenError() {
        return Stream.of(
                arguments("array.multiply of large numbers",
                        ArrayFunctionLibrary.multiply(Value.ofArray(LARGEST_POWER, LARGEST_POWER))),
                arguments("array.multiply of small numbers",
                        ArrayFunctionLibrary.multiply(Value.ofArray(SMALLEST_POWER, SMALLEST_POWER))),
                arguments("array.multiply leaving the limits on the way",
                        ArrayFunctionLibrary
                                .multiply(Value.ofArray(LARGEST_POWER, LARGEST_POWER, SMALLEST_POWER, SMALLEST_POWER))),
                arguments("array.sum with more digits than a number has",
                        ArrayFunctionLibrary.sum(Value.ofArray(LARGEST_POWER, SMALLEST_POWER))),
                arguments("units.parse of a number that is too large", UnitsFunctionLibrary.parse(Value.of("1E2000K"))),
                arguments("units.parse with an extreme exponent", UnitsFunctionLibrary.parse(Value.of("1E999999999K"))),
                arguments("units.parse without a unit", UnitsFunctionLibrary.parse(Value.of("1E2000"))),
                arguments("units.parse scaled below the limit", UnitsFunctionLibrary.parse(Value.of("1E-1000m"))),
                arguments("units.parseBytes of a number that is too large",
                        UnitsFunctionLibrary.parseBytes(Value.of("1E2000KB"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("a result the value model holds is a number within its limits")
    void whenValueModelHoldsResultThenNumberWithinLimits(String expression, Value result, String expected) {
        assertThat(result).isInstanceOfSatisfying(NumberValue.class,
                number -> assertThat(number.value()).isEqualByComparingTo(expected).satisfies(value -> {
                    assertThat(Math.abs(value.scale())).isLessThanOrEqualTo(NumberValueLimits.MAX_SCALE);
                    assertThat(value.precision()).isLessThanOrEqualTo(NumberValueLimits.MAX_DIGITS);
                }));
    }

    static Stream<Arguments> whenValueModelHoldsResultThenNumberWithinLimits() {
        return Stream.of(arguments("math.ceil(1E+1000)", MathFunctionLibrary.ceil(LARGEST_POWER), "1E+1000"),
                arguments("math.floor(1E+1000)", MathFunctionLibrary.floor(LARGEST_POWER), "1E+1000"),
                arguments("math.round(1E+1000)", MathFunctionLibrary.round(LARGEST_POWER), "1E+1000"),
                arguments("math.round(2.5)", MathFunctionLibrary.round(number("2.5")), "3"),
                arguments("math.ceil(1E-1000)", MathFunctionLibrary.ceil(SMALLEST_POWER), "1"),
                arguments("array.multiply up to the limit",
                        ArrayFunctionLibrary.multiply(Value.ofArray(number("1E+500"), number("1E+500"))), "1E+1000"),
                arguments("array.sum of large numbers",
                        ArrayFunctionLibrary.sum(Value.ofArray(LARGEST_POWER, LARGEST_POWER)), "2E+1000"),
                arguments("units.parse at the limit", UnitsFunctionLibrary.parse(Value.of("1E997K")), "1E+1000"));
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    @DisplayName("rounding the product of many large numbers is an error at once")
    void whenProductOfManyLargeNumbersIsRoundedThenErrorWithoutComputingIt() {
        val factors = new Value[20_000];
        Arrays.fill(factors, LARGEST_POWER);
        val round = (Function<Value, Value>) product -> product instanceof NumberValue number
                ? MathFunctionLibrary.round(number)
                : product;

        assertThat(round.apply(ArrayFunctionLibrary.multiply(new ArrayValue(factors)))).isInstanceOf(ErrorValue.class);
    }
}
