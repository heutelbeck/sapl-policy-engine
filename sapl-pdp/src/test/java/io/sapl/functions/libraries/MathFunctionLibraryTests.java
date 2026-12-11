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

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("MathFunctionLibrary")
class MathFunctionLibraryTests {

    // Builds a NumberValue from a finite test double.
    private static NumberValue num(double value) {
        return (NumberValue) Value.of(value);
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new MathFunctionLibrary())).doesNotThrowAnyException();
    }

    @MethodSource("errorCases")
    @ParameterizedTest(name = "{0}")
    void whenInvalidInputThenReturnsError(String description, Value result, String expectedMessage) {
        assertThat(result).isEqualTo(Value.error(expectedMessage));
    }

    private static Stream<Arguments> errorCases() {
        return Stream.of(
                // pow errors
                arguments("pow(-1, 0.5) - NaN result", MathFunctionLibrary.pow(num(-1.0), num(0.5)),
                        MathFunctionLibrary.ERROR_POWER_RESULTED_IN_NAN),
                // sqrt errors
                arguments("sqrt(-1) - negative value", MathFunctionLibrary.sqrt(num(-1.0)),
                        MathFunctionLibrary.ERROR_SQRT_NEGATIVE),
                // clamp errors
                arguments("clamp with min > max", MathFunctionLibrary.clamp(num(5.0), num(10.0), num(0.0)),
                        MathFunctionLibrary.ERROR_MIN_GREATER_THAN_MAX),
                // log errors
                arguments("log(0) - zero value", MathFunctionLibrary.log(num(0.0)),
                        MathFunctionLibrary.ERROR_LOG_REQUIRES_POSITIVE),
                arguments("log(-1) - negative value", MathFunctionLibrary.log(num(-1.0)),
                        MathFunctionLibrary.ERROR_LOG_REQUIRES_POSITIVE),
                arguments("log10(0) - zero value", MathFunctionLibrary.log10(num(0.0)),
                        MathFunctionLibrary.ERROR_LOG_REQUIRES_POSITIVE),
                arguments("log10(-1) - negative value", MathFunctionLibrary.log10(num(-1.0)),
                        MathFunctionLibrary.ERROR_LOG_REQUIRES_POSITIVE),
                arguments("logb(-1, 10) - negative value", MathFunctionLibrary.logb(num(-1.0), num(10.0)),
                        MathFunctionLibrary.ERROR_LOG_REQUIRES_POSITIVE),
                arguments("logb(10, 1) - base 1", MathFunctionLibrary.logb(num(10.0), num(1.0)),
                        MathFunctionLibrary.ERROR_BASE_INVALID),
                arguments("logb(10, -2) - negative base", MathFunctionLibrary.logb(num(10.0), num(-2.0)),
                        MathFunctionLibrary.ERROR_BASE_INVALID),
                arguments("logb(10, 0) - zero base", MathFunctionLibrary.logb(num(10.0), num(0.0)),
                        MathFunctionLibrary.ERROR_BASE_INVALID));
    }

}
