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

import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.model.ObjectValue;
import io.sapl.compiler.expressions.CompilerOptions.IndexingStrategy;
import io.sapl.compiler.util.LinearRegex;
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
        assertThat(CompilerOptions.of((ObjectValue) json("{}"))).isEqualTo(new CompilerOptions(IndexingStrategy.AUTO,
                true, false, 10, 10_000, 500_000, 1000, 10_000, 1024, LinearRegex.DEFAULT_MAX_PATTERN_BYTES,
                LinearRegex.DEFAULT_NEST_LIMIT, LinearRegex.DEFAULT_SIZE_LIMIT_KILOBYTES,
                LinearRegex.DEFAULT_DFA_SIZE_LIMIT_KILOBYTES, LinearRegex.DEFAULT_MAX_TEXT_BYTES));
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
                  "maxIndexDepth": 11,
                  "maxPolicyDocuments": 4,
                  "maxTotalSizeMegabytes": 5,
                  "regexMaxPatternBytes": 6,
                  "regexNestLimit": 9,
                  "regexSizeLimitKilobytes": 7,
                  "regexDfaSizeLimitKilobytes": 10,
                  "regexMaxTextBytes": 8
                }
                """);

        assertThat(CompilerOptions.of(configured))
                .isEqualTo(new CompilerOptions(IndexingStrategy.SMTDD, false, true, 1, 2, 3, 11, 4, 5, 6, 9, 7, 10, 8));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("a key that names no option is rejected")
    @ValueSource(strings = { "indexng", "Indexing", "minPoliciesForCanonical", "regexSizeLimitKibibytes", "" })
    void whenKeyNamesNoOptionThenConfigurationIsRejected(String key) {
        val configured = options(key, "true");

        assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                .hasMessage(CompilerOptions.ERROR_OPTION_UNKNOWN.formatted(key));
    }

    @Nested
    @DisplayName("size limit of compiled regular expressions")
    class RegexSizeLimitTests {

        @ParameterizedTest(name = "{0}")
        @CsvSource({ "1, 1", "256.0, 256", "1048576, 1048576" })
        @DisplayName("a whole number up to the maximum is accepted")
        void whenSizeLimitIsInRangeThenItIsAccepted(String jsonValue, int expected) {
            assertThat(CompilerOptions.of(options("regexSizeLimitKilobytes", jsonValue)).regexSizeLimitKilobytes())
                    .isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "0", "-1", "1048577", "1.5", "\"large\"", "null" })
        @DisplayName("a size limit outside the range, a fraction and a non-number are rejected")
        void whenSizeLimitIsNotInRangeThenConfigurationIsRejected(String jsonValue) {
            val configured = options("regexSizeLimitKilobytes", jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(CompilerOptions.ERROR_INTEGER_OPTION_INVALID.formatted("regexSizeLimitKilobytes", 1,
                            CompilerOptions.MAX_REGEX_SIZE_LIMIT_KILOBYTES, configured.get("regexSizeLimitKilobytes")));
        }

        @Test
        @DisplayName("the options yield the limits of the regular expression engine")
        void whenLimitsAreConfiguredThenRegexLimitsCarryThem() {
            val configured = (ObjectValue) json("""
                    { "regexMaxPatternBytes": 6, "regexNestLimit": 9, "regexSizeLimitKilobytes": 7,
                      "regexDfaSizeLimitKilobytes": 10, "regexMaxTextBytes": 8 }
                    """);

            assertThat(CompilerOptions.of(configured).regexLimits())
                    .isEqualTo(new RegexLimits(6, 9, 7L * 1024, 10L * 1024, 8));
        }

        @Test
        @DisplayName("a configuration that sets no limit has the limits of SAPL")
        void whenNoLimitIsConfiguredThenRegexLimitsAreTheDefaults() {
            assertThat(CompilerOptions.DEFAULTS.regexLimits()).isEqualTo(LinearRegex.LIMITS);
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a nesting limit up to the maximum is accepted")
        void whenNestLimitIsInRangeThenRegexLimitsCarryIt(int nestLimit) {
            assertThat(CompilerOptions.of(options("regexNestLimit", String.valueOf(nestLimit))).regexLimits())
                    .returns(nestLimit, RegexLimits::nestLimit);
        }

        static Stream<Arguments> whenNestLimitIsInRangeThenRegexLimitsCarryIt() {
            return Stream.of(arguments(1), arguments(LinearRegex.DEFAULT_NEST_LIMIT),
                    arguments(CompilerOptions.MAX_REGEX_NEST_LIMIT));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a size limit of the lazy DFA up to the maximum is accepted")
        void whenDfaSizeLimitIsInRangeThenRegexLimitsCarryIt(int kilobytes) {
            assertThat(
                    CompilerOptions.of(options("regexDfaSizeLimitKilobytes", String.valueOf(kilobytes))).regexLimits())
                    .returns(1024L * kilobytes, RegexLimits::dfaSizeLimit);
        }

        static Stream<Arguments> whenDfaSizeLimitIsInRangeThenRegexLimitsCarryIt() {
            return Stream.of(arguments(1), arguments(LinearRegex.DEFAULT_DFA_SIZE_LIMIT_KILOBYTES),
                    arguments(CompilerOptions.MAX_REGEX_SIZE_LIMIT_KILOBYTES));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}: {2}")
        @DisplayName("a nesting limit or a size limit of the lazy DFA outside its range is rejected")
        void whenNestingOrDfaLimitIsNotInRangeThenConfigurationIsRejected(String option, int maximum,
                String jsonValue) {
            val configured = options(option, jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(CompilerOptions.ERROR_INTEGER_OPTION_INVALID.formatted(option, 1, maximum,
                            configured.get(option)));
        }

        static Stream<Arguments> whenNestingOrDfaLimitIsNotInRangeThenConfigurationIsRejected() {
            val nest = CompilerOptions.MAX_REGEX_NEST_LIMIT;
            val size = CompilerOptions.MAX_REGEX_SIZE_LIMIT_KILOBYTES;
            return Stream.of(arguments("regexNestLimit", nest, "0"),
                    arguments("regexNestLimit", nest, String.valueOf(nest + 1)),
                    arguments("regexNestLimit", nest, "1.5"), arguments("regexNestLimit", nest, "null"),
                    arguments("regexDfaSizeLimitKilobytes", size, "0"),
                    arguments("regexDfaSizeLimitKilobytes", size, String.valueOf(size + 1)),
                    arguments("regexDfaSizeLimitKilobytes", size, "\"large\""));
        }
    }

    @Nested
    @DisplayName("depth limit of the SMTDD index")
    class IndexDepthLimitTests {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a depth limit up to the maximum is accepted")
        void whenDepthLimitIsInRangeThenItIsAccepted(int depthLimit) {
            assertThat(CompilerOptions.of(options("maxIndexDepth", String.valueOf(depthLimit))).maxIndexDepth())
                    .isEqualTo(depthLimit);
        }

        static Stream<Arguments> whenDepthLimitIsInRangeThenItIsAccepted() {
            return Stream.of(arguments(1), arguments(CompilerOptions.DEFAULTS.maxIndexDepth()),
                    arguments(CompilerOptions.MAX_INDEX_DEPTH_LIMIT));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a depth limit outside the range, a fraction and a non-number are rejected")
        void whenDepthLimitIsNotInRangeThenConfigurationIsRejected(String jsonValue) {
            val configured = options("maxIndexDepth", jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(CompilerOptions.ERROR_INTEGER_OPTION_INVALID.formatted("maxIndexDepth", 1,
                            CompilerOptions.MAX_INDEX_DEPTH_LIMIT, configured.get("maxIndexDepth")));
        }

        static Stream<Arguments> whenDepthLimitIsNotInRangeThenConfigurationIsRejected() {
            return Stream.of(arguments("0"), arguments("-1"),
                    arguments(String.valueOf(CompilerOptions.MAX_INDEX_DEPTH_LIMIT + 1)), arguments("1.5"),
                    arguments("\"deep\""), arguments("null"));
        }
    }

    @Nested
    @DisplayName("integer options")
    class IntegerOptionTests {

        static Stream<Arguments> integerOptions() {
            return Stream.of(arguments("minPoliciesForIndexing", 0), arguments("maxDnfClauses", 1),
                    arguments("maxIndexNodes", 1), arguments("maxPolicyDocuments", 1),
                    arguments("maxTotalSizeMegabytes", 1), arguments("regexMaxPatternBytes", 1),
                    arguments("regexMaxTextBytes", 1));
        }

        private static int read(CompilerOptions options, String key) {
            return switch (key) {
            case "minPoliciesForIndexing" -> options.minPoliciesForIndexing();
            case "maxDnfClauses"          -> options.maxDnfClauses();
            case "maxIndexNodes"          -> options.maxIndexNodes();
            case "maxPolicyDocuments"     -> options.maxPolicyDocuments();
            case "regexMaxPatternBytes"   -> options.regexMaxPatternBytes();
            case "regexMaxTextBytes"      -> options.regexMaxTextBytes();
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
                    .hasMessage(CompilerOptions.ERROR_INTEGER_OPTION_INVALID.formatted(key, minimum, Integer.MAX_VALUE,
                            configured.get(key)));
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
        @DisplayName("anything but a Boolean is rejected")
        void whenValueIsNotBooleanThenConfigurationIsRejected(String key, String jsonValue) {
            val configured = options(key, jsonValue);

            assertThatThrownBy(() -> CompilerOptions.of(configured)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(CompilerOptions.ERROR_BOOLEAN_OPTION_INVALID.formatted(key, configured.get(key)));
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
                    .hasMessage(CompilerOptions.ERROR_INDEXING_OPTION_INVALID.formatted("indexing",
                            configured.get("indexing")));
        }
    }
}
