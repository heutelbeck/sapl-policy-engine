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

import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("ReflectionFunctionLibrary")
class ReflectionFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new ReflectionFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void whenIsArrayThenReturnsExpectedResult(String description, Value input, boolean expected) {
        val actual = ReflectionFunctionLibrary.isArray(input);
        assertThat(actual).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> whenIsArrayThenReturnsExpectedResult() {
        return Stream.of(arguments("Error returns false", Value.error("test"), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void whenIsUndefinedThenReturnsExpectedResult(String description, Value input, boolean expected) {
        val actual = ReflectionFunctionLibrary.isUndefined(input);
        assertThat(actual).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> whenIsUndefinedThenReturnsExpectedResult() {
        return Stream.of(arguments("Error returns false", Value.error("test"), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void whenIsDefinedThenReturnsExpectedResult(String description, Value input, boolean expected) {
        val actual = ReflectionFunctionLibrary.isDefined(input);
        assertThat(actual).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> whenIsDefinedThenReturnsExpectedResult() {
        return Stream.of(arguments("Error returns false", Value.error("test"), false));
    }

    @Test
    void isErrorWhenErrorReturnsTrue() {
        val errorVal = Value.error("test error");
        val actual   = ReflectionFunctionLibrary.isError(errorVal);
        assertThat(actual).isEqualTo(Value.TRUE);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void whenTypeOfThenReturnsExpectedType(String description, Value input, String expectedType) {
        val actual = ReflectionFunctionLibrary.typeOf(input);
        assertThat(actual).isEqualTo(Value.of(expectedType));
    }

    private static Stream<Arguments> whenTypeOfThenReturnsExpectedType() {
        return Stream.of(arguments("Error returns ERROR", Value.error("test"), "ERROR"));
    }

}
