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
package io.sapl.playground.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("PlaygroundJson")
class PlaygroundJsonTests {

    @Nested
    @DisplayName("variables")
    class Variables {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
                "123456789012345678901234567890", "1E+30" })
        @DisplayName("a number is kept exactly as written")
        void whenVariableHoldsNumberThenItIsExact(String literal) {
            val variables = PlaygroundJson
                    .variablesOf("{\"limit\":%s,\"nested\":{\"limits\":[%s]}}".formatted(literal, literal));

            assertThat(variables).containsOnlyKeys("limit", "nested").satisfies(
                    read -> assertThat(read.get("limit")).isInstanceOfSatisfying(NumberValue.class,
                            number -> assertThat(number.value()).isEqualTo(new BigDecimal(literal))),
                    read -> assertThat(read.get("nested"))
                            .isEqualTo(Value.ofJson("{\"limits\":[%s]}".formatted(literal))));
        }

        @Test
        @DisplayName("a variable with an invalid name is left out")
        void whenNameIsInvalidThenVariableIsLeftOut() {
            assertThat(PlaygroundJson.variablesOf("{\"valid_name\":1,\"not valid\":2,\"3rd\":3}"))
                    .containsOnlyKeys("valid_name").containsEntry("valid_name", Value.of(1));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a text that is no JSON object of values sets no variables")
        void whenTextIsNoObjectOfValuesThenNoVariables(String description, String json) {
            assertThat(PlaygroundJson.variablesOf(json)).isEmpty();
        }

        static Stream<Arguments> whenTextIsNoObjectOfValuesThenNoVariables() {
            return Stream.of(arguments("malformed", "{\"a\":"), arguments("empty", ""), arguments("array", "[1]"),
                    arguments("number outside the value model", "{\"a\":1,\"b\":[1E-1001]}"),
                    arguments("unpaired surrogate", "{\"a\":1,\"b\":\"\\uD83D\"}"));
        }
    }

    @Nested
    @DisplayName("formatting")
    class Formatting {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
                "123456789012345678901234567890", "1e3", "1.0E+5", "-0.0", "100" })
        @DisplayName("a number keeps the characters it was written with")
        void whenFormattedThenNumberKeepsItsCharacters(String literal) {
            val formatted = PlaygroundJson
                    .formatted("{\"subject\":{\"limit\":%s},\"limits\":[%s]}".formatted(literal, literal));

            assertThat(formatted).hasValueSatisfying(json -> assertThat(json.replaceAll("\\s", ""))
                    .isEqualTo("{\"subject\":{\"limit\":%s},\"limits\":[%s]}".formatted(literal, literal)));
        }

        @Test
        @DisplayName("JSON is indented")
        void whenFormattedThenJsonIsIndented() {
            assertThat(PlaygroundJson.formatted("{\"action\":\"read\",\"limits\":[1,2]}")).hasValueSatisfying(
                    json -> assertThat(json.lines()).hasSizeGreaterThan(1).contains("  \"action\" : \"read\","));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a text that is no JSON is not formatted")
        void whenTextIsNoJsonThenNothing(String description, String json) {
            assertThat(PlaygroundJson.formatted(json)).isEmpty();
        }

        static Stream<Arguments> whenTextIsNoJsonThenNothing() {
            return Stream.of(arguments("malformed", "{\"a\":"), arguments("empty", ""), arguments("blank", "  \n"),
                    arguments("unquoted text", "hello"));
        }
    }
}
