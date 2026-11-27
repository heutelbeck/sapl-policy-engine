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

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.compiler.expressions.CompilerOptions.IndexingStrategy;
import lombok.val;

@DisplayName("Compiler options of a PDP configuration")
class CompilerOptionsTests {

    private static final String[] BOOLEAN_OPTIONS = { "lowLatencyMode", "unrollInOperator" };

    private static ObjectValue options(String key, String jsonValue) {
        return (ObjectValue) json("{\"%s\": %s}".formatted(key, jsonValue));
    }

    @Test
    @DisplayName("a configuration that sets no option has the defaults")
    void whenNoOptionIsSetThenEveryOptionHasItsDefault() {
        assertThat(CompilerOptions.of((ObjectValue) json("{}")))
                .isEqualTo(new CompilerOptions(IndexingStrategy.AUTO, true, false, 10, 10_000, 500_000, 10_000, 1024));
    }

    @Test
    @DisplayName("every option is read from its own key")
    void whenEveryOptionIsSetThenEachFieldHoldsItsValue() {
        val configured = (ObjectValue) json("""
                {
                  "indexing": "SMTDD",
                  "lowLatencyMode": false,
                  "unrollInOperator": true,
                  "minPoliciesForIndexing": 1,
                  "maxDnfClauses": 2,
                  "maxIndexNodes": 3,
                  "maxPolicyDocuments": 4,
                  "maxTotalSizeMegabytes": 5
                }
                """);

        assertThat(CompilerOptions.of(configured))
                .isEqualTo(new CompilerOptions(IndexingStrategy.SMTDD, false, true, 1, 2, 3, 4, 5));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("a key that names no option is rejected")
    @ValueSource(strings = { "indexng", "Indexing", "minPoliciesForCanonical", "" })
    void whenKeyNamesNoOptionThenConfigurationIsRejected(String key) {
        val configured = options(key, "true");

        assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                .hasMessage("The compiler option '%s' is not known.".formatted(key));
    }

    @Nested
    @DisplayName("integer options")
    class IntegerOptionTests {

        static Stream<Arguments> integerOptions() {
            return Stream.of(arguments("minPoliciesForIndexing", 0), arguments("maxDnfClauses", 1),
                    arguments("maxIndexNodes", 1), arguments("maxPolicyDocuments", 1),
                    arguments("maxTotalSizeMegabytes", 1));
        }

        private static int read(CompilerOptions options, String key) {
            return switch (key) {
            case "minPoliciesForIndexing" -> options.minPoliciesForIndexing();
            case "maxDnfClauses"          -> options.maxDnfClauses();
            case "maxIndexNodes"          -> options.maxIndexNodes();
            case "maxPolicyDocuments"     -> options.maxPolicyDocuments();
            default                       -> options.maxTotalSizeMegabytes();
            };
        }

        static Stream<Arguments> acceptedValues() {
            return integerOptions().flatMap(option -> {
                val key     = (String) option.get()[0];
                val minimum = (int) option.get()[1];
                return Stream.of(arguments(key, String.valueOf(minimum), minimum),
                        arguments(key, "2147483647", Integer.MAX_VALUE), arguments(key, "100", 100),
                        arguments(key, "100.0", 100), arguments(key, "1e2", 100));
            });
        }

        @MethodSource("acceptedValues")
        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("a whole number inside the range is accepted in every notation")
        void whenValueIsWholeNumberInRangeThenItIsAccepted(String key, String jsonValue, int expected) {
            assertThat(read(CompilerOptions.of(options(key, jsonValue)), key)).isEqualTo(expected);
        }

        static Stream<Arguments> rejectedValues() {
            return integerOptions().flatMap(option -> {
                val key     = (String) option.get()[0];
                val minimum = (int) option.get()[1];
                return Stream.of(String.valueOf(minimum - 1), "-5", "2147483648", "4294967297", "2.9", "\"100\"",
                        "true", "null", "[100]").map(jsonValue -> arguments(key, minimum, jsonValue));
            });
        }

        @MethodSource("rejectedValues")
        @ParameterizedTest(name = "{0} = {2}")
        @DisplayName("a value outside the range, a fraction and a non-number are rejected")
        void whenValueIsNotWholeNumberInRangeThenConfigurationIsRejected(String key, int minimum, String jsonValue) {
            val configured = options(key, jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage("The compiler option '%s' must be an integer from %d to 2147483647, but was: %s."
                            .formatted(key, minimum, configured.get(key)));
        }
    }

    @Nested
    @DisplayName("boolean options")
    class BooleanOptionTests {

        static Stream<Arguments> acceptedValues() {
            return Stream.of(BOOLEAN_OPTIONS)
                    .flatMap(key -> Stream.of(arguments(key, "true", true), arguments(key, "false", false)));
        }

        @MethodSource("acceptedValues")
        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("true and false are accepted")
        void whenValueIsBooleanThenItIsAccepted(String key, String jsonValue, boolean expected) {
            val options = CompilerOptions.of(options(key, jsonValue));

            assertThat("lowLatencyMode".equals(key) ? options.lowLatencyMode() : options.unrollInOperator())
                    .isEqualTo(expected);
        }

        static Stream<Arguments> rejectedValues() {
            return Stream.of(BOOLEAN_OPTIONS).flatMap(
                    key -> Stream.of("\"true\"", "1", "0", "null", "[true]").map(value -> arguments(key, value)));
        }

        @MethodSource("rejectedValues")
        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("anything but a boolean is rejected")
        void whenValueIsNotBooleanThenConfigurationIsRejected(String key, String jsonValue) {
            val configured = options(key, jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage("The compiler option '%s' must be true or false, but was: %s.".formatted(key,
                            configured.get(key)));
        }
    }

    @Nested
    @DisplayName("indexing strategy")
    class IndexingOptionTests {

        @DisplayName("every strategy name is accepted in any case")
        @ParameterizedTest(name = "indexing = {0}")
        @CsvSource({ "AUTO, AUTO", "auto, AUTO", "NAIVE, NAIVE", "Naive, NAIVE", "CANONICAL, CANONICAL",
                "canonical, CANONICAL", "SMTDD, SMTDD", "smtdd, SMTDD" })
        void whenStrategyNameIsKnownThenItIsAccepted(String name, IndexingStrategy expected) {
            assertThat(CompilerOptions.of(options("indexing", '"' + name + '"')).indexing()).isEqualTo(expected);
        }

        @Test
        @ResourceLock(Resources.LOCALE)
        @DisplayName("a strategy name is matched the same way under a Turkish default locale")
        void whenDefaultLocaleIsTurkishThenLowercaseNameIsStillAccepted() {
            val previous = Locale.getDefault();
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            try {
                assertThat(CompilerOptions.of(options("indexing", "\"naive\"")).indexing())
                        .isEqualTo(IndexingStrategy.NAIVE);
            } finally {
                Locale.setDefault(previous);
            }
        }

        @ParameterizedTest(name = "indexing = {0}")
        @DisplayName("an unknown strategy and a non-text value are rejected")
        @ValueSource(strings = { "\"BOGUS\"", "\"\"", "\" AUTO\"", "1", "true", "null", "[\"AUTO\"]" })
        void whenStrategyIsNotKnownThenConfigurationIsRejected(String jsonValue) {
            val configured = options("indexing", jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(
                            "The compiler option 'indexing' must be one of AUTO, NAIVE, CANONICAL or SMTDD, but was: %s."
                                    .formatted(configured.get("indexing")));
        }
    }
}
