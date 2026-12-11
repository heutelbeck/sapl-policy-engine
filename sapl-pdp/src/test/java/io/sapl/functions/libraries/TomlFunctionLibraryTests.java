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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("toml library")
class TomlFunctionLibraryTests {

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedDocuments")
    @DisplayName("A text outside the contract is an error")
    void whenDocumentIsRejectedThenError(String rule, String toml) {
        assertThat(TomlFunctionLibrary.tomlToVal(Value.of(toml))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> rejectedDocuments() {
        return Stream.of(
                arguments("a float with too many decimal places",
                        "a = 1\n[t]\nb = [1e-" + (NumberValueLimits.MAX_SCALE + 1) + "]"),
                arguments("a float that is too large", "a = 1\nb = 1e" + (2 * NumberValueLimits.MAX_SCALE)),
                arguments("input beyond the limit", "a = '" + "x".repeat(TextParseLimits.MAX_INPUT_CHARS) + "'"));
    }

    @Test
    @DisplayName("A value with an undefined or error value, or beyond the output limit, cannot be written")
    void whenValueHoldsNoDataOrIsTooLargeThenWritingIsAnError() {
        val oversized = Value.ofObject(Map.of("a", Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS))));

        assertThat(Stream.of(Value.UNDEFINED, Value.error("failed"), oversized).map(TomlFunctionLibrary::valToToml))
                .hasOnlyElementsOfType(ErrorValue.class);
    }

}
