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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("yaml library")
class YamlFunctionLibraryTests {

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedDocuments")
    @DisplayName("A text outside the contract is an error")
    void whenDocumentIsRejectedThenError(String rule, String yaml) {
        assertThat(YamlFunctionLibrary.yamlToVal(Value.of(yaml))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> rejectedDocuments() {
        return Stream.of(
                arguments("a decimal with too many decimal places",
                        "a: [1, 1E-" + (NumberValueLimits.MAX_SCALE + 1) + "]"),
                arguments("a decimal that is too large", "a: {b: 1E" + (2 * NumberValueLimits.MAX_SCALE) + "}"),
                arguments("a hexadecimal integer with too many digits",
                        "a: 0x" + "f".repeat(NumberValueLimits.MAX_DIGITS - 100)),
                arguments("more aliases to collections than allowed",
                        aliasesToOneList(YamlFunctionLibrary.MAX_COLLECTION_ALIASES + 1)),
                arguments("nesting beyond the limit",
                        "[".repeat(YamlFunctionLibrary.MAX_NESTING_DEPTH + 1)
                                + "]".repeat(YamlFunctionLibrary.MAX_NESTING_DEPTH + 1)),
                arguments("input beyond the limit", "a: " + "x".repeat(TextParseLimits.MAX_INPUT_CHARS)));
    }

    private static String aliasesToOneList(int count) {
        return "a: &l [1]\nb: [" + "*l, ".repeat(count) + "]";
    }

    @Test
    @DisplayName("The allowed number of aliases to collections resolves")
    void whenAliasesStayWithinTheLimitThenTheyResolve() {
        val yaml = Value.of(aliasesToOneList(YamlFunctionLibrary.MAX_COLLECTION_ALIASES));

        assertThat(YamlFunctionLibrary.yamlToVal(yaml)).isNotInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("A value with an undefined or error value cannot be written")
    void whenValueHoldsNoDataThenWritingIsAnError() {
        assertThat(Stream.of(Value.UNDEFINED, Value.error("failed"), ArrayValue.builder().add(Value.UNDEFINED).build())
                .map(YamlFunctionLibrary::valToYaml)).hasOnlyElementsOfType(ErrorValue.class);
    }

    @Test
    @DisplayName("Output beyond the limit is an error")
    void whenOutputExceedsTheLimitThenError() {
        val oversized = Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS));

        assertThat(YamlFunctionLibrary.valToYaml(oversized)).isInstanceOf(ErrorValue.class);
    }

}
