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
package io.sapl.schema;

import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static io.sapl.schema.SchemaTestSupport.arrayOf;
import static io.sapl.schema.SchemaTestSupport.assertErrors;
import static io.sapl.schema.SchemaTestSupport.assertRejected;
import static io.sapl.schema.SchemaTestSupport.assertRejectedInVariable;
import static io.sapl.schema.SchemaTestSupport.assertReport;
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static io.sapl.schema.SchemaTestSupport.compile;
import static io.sapl.schema.SchemaTestSupport.error;
import static io.sapl.schema.SchemaTestSupport.json;
import static io.sapl.schema.SchemaTestSupport.nestedArrays;
import static io.sapl.schema.SchemaTestSupport.withMaxErrors;
import static io.sapl.schema.SchemaTestSupport.withMaxSchemaNodes;
import static io.sapl.schema.SchemaTestSupport.withMaxSchemaValues;
import static io.sapl.schema.SchemaTestSupport.withMaxValueDepthLevels;
import static io.sapl.schema.SchemaTestSupport.withRegexLimits;
import static java.util.Collections.nCopies;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Limits of a compiled schema and arguments at the public boundary")
class SchemaLimitsTests {
    private static final String STRING_WITH_PATTERN = "{'type':'string','pattern':'%s'}";

    @Nested
    @DisplayName("Errors and depth of a value")
    class ValueLimitTests {
        @ParameterizedTest(name = "A limit of {0} errors and {1} invalid elements")
        @CsvSource({ "0,0,false", "0,1,true", "2,1,false", "2,2,false", "2,3,true" })
        @DisplayName("The report is marked as truncated only if the error limit left an error out")
        void truncatesAtErrorLimit(int maxErrors, int invalidElements, boolean expectedTruncation) {
            val schema         = compile("{'type':'array','items':false}", withMaxErrors(maxErrors));
            val value          = Value.ofArray(nCopies(invalidElements, Value.NULL));
            val expectedErrors = IntStream.range(0, Math.min(invalidElements, maxErrors))
                    .mapToObj(index -> error("/" + index, "/items", ValidationReason.FALSE_SCHEMA)).toList();
            assertReport(schema, value, new ValidationReport(expectedErrors, expectedTruncation));
        }

        @ValueSource(ints = { 0, 1, 2 })
        @ParameterizedTest(name = "A limit of {0} levels")
        @DisplayName("A value deeper than the limit is invalid, also under a schema that allows every value")
        void enforcesDepthLimit(int maxValueDepthLevels) {
            val schema       = compile("true", withMaxValueDepthLevels(maxValueDepthLevels));
            val atTheLimit   = nestedArrays(maxValueDepthLevels, Value.ONE);
            val oneLevelMore = arrayOf(atTheLimit);
            assertValidity(schema, atTheLimit, true);
            assertErrors(schema, oneLevelMore, error("/0".repeat(maxValueDepthLevels + 1), "", ValidationReason.DEPTH));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', quoteCharacter = '"', value = { "[[0]]|/0/0", "{'a':{'b':0}}|/a/b" })
        @DisplayName("A value that is too deep is reported as too deep and not as different from the literal")
        void reportsDepthBeforeLiteralMismatch(String literal, String valuePointer) {
            val schema = compile("{'const':%s}".formatted(literal), withMaxValueDepthLevels(1));
            assertErrors(schema, json(literal), error(valuePointer, "", ValidationReason.DEPTH));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "[[]]", "{'a':{}}" })
        @DisplayName("An empty array or object at the deepest allowed level equals the literal")
        void comparesEmptyValueAtDepthLimit(String literal) {
            val schema = compile("{'const':%s}".formatted(literal), withMaxValueDepthLevels(1));
            assertValidity(schema, json(literal), true);
        }

        static Stream<Arguments> valuesHoldingOneArrayAtTwoDepths() {
            val shared  = arrayOf(Value.of(0));
            val wrapped = arrayOf(shared);
            return Stream.of(arguments("The deeper occurrence comes first", arrayOf(wrapped, shared), "/0/0/0"),
                    arguments("The deeper occurrence comes last", arrayOf(shared, wrapped), "/1/0/0"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("valuesHoldingOneArrayAtTwoDepths")
        @DisplayName("An array that a value holds twice is too deep only where it lies too deep")
        void reportsDepthOfArrayHeldTwice(String description, Value value, String valuePointer) {
            val schema = compile("{'const':'unrelated'}", withMaxValueDepthLevels(2));
            assertErrors(schema, value, error(valuePointer, "", ValidationReason.DEPTH));
        }

        @Test
        @DisplayName("An array that a value holds twice is compared with a literal where it lies within the depth limit, after it lay too deep for that")
        void comparesArrayHeldTwiceWhereItLiesWithinDepth() {
            val shared = arrayOf(Value.of(0));
            val value  = arrayOf(arrayOf(shared), shared);
            val schema = compile(
                    "{'type':'array','prefixItems':[{'type':'array','items':{'const':[1]}},{'const':[1]}]}",
                    withMaxValueDepthLevels(2));
            assertErrors(schema, value, error("/0/0/0", "/prefixItems/0/items", ValidationReason.DEPTH),
                    error("/1", "/prefixItems/1/const", ValidationReason.CONST));
        }
    }

    @Nested
    @DisplayName("Size of a schema")
    class SchemaSizeLimitTests {
        @Test
        @DisplayName("A definition that no reference names counts as a schema node too")
        void countsUnreferencedDefinition() {
            val schema = "{'$defs':{'x':true}}";
            assertThat(compile(schema, withMaxSchemaNodes(2)).isValid(Value.ONE)).isTrue();
            assertRejected(json(schema), NO_VARIABLES, withMaxSchemaNodes(1), SchemaProblem.NODE_LIMIT, "/$defs/x");
        }

        static Stream<Arguments> schemasWithCountedValues() {
            return Stream.of(arguments("{'enum':[1,2,3]}", NO_VARIABLES, 5, "/enum/2", null, null),
                    arguments("{'examples':[{'a':null}],'default':[]}", NO_VARIABLES, 5, "/examples/0/a", null, null),
                    arguments("{'$ref':'sapl:variable:a'}", Map.of("a", json("{'const':[1,2]}")), 6, "/const/1", "a",
                            "/$ref"));
        }

        @MethodSource("schemasWithCountedValues")
        @ParameterizedTest(name = "{0} holds {2} values")
        @DisplayName("Literals, annotations and referenced variable schemas count as schema values")
        void countsEveryValue(String schema, Map<String, Value> variables, int values, String schemaPointer,
                String variable, String referencePointer) {
            assertThat(Schema.compile(json(schema), variables, withMaxSchemaValues(values))).isNotNull();
            assertRejectedInVariable(json(schema), variables, withMaxSchemaValues(values - 1),
                    SchemaProblem.VALUE_LIMIT, schemaPointer, variable, referencePointer);
        }

        @Test
        @DisplayName("A variable schema that no reference names counts nothing")
        void ignoresUnreferencedVariable() {
            val variables = Map.of("unused", json("{'enum':[1,2,3]}"));
            assertThat(Schema.compile(Value.TRUE, variables, withMaxSchemaValues(1)).isValid(Value.NULL)).isTrue();
        }
    }

    @Nested
    @DisplayName("Regex limits bound patterns and searched strings")
    class RegexLimitTests {
        private static final RegexLimits DEFAULT_REGEX_LIMITS = SchemaLimits.defaults().regexLimits();

        static Stream<Arguments> patternsWithinCompileLimits() {
            return Stream.of(
                    arguments("A pattern as deeply nested as the limit allows", DEFAULT_REGEX_LIMITS.withNestLimit(2),
                            "((a))"),
                    arguments("A pattern whose compiled form fits the limit of compiled bytes",
                            DEFAULT_REGEX_LIMITS.withSizeLimit(10_000), "a{100}"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("patternsWithinCompileLimits")
        @DisplayName("A pattern within the limits of nesting and compiled bytes checks strings")
        void compilesPatternWithinLimits(String description, RegexLimits regexLimits, String pattern) {
            val schema = compile(STRING_WITH_PATTERN.formatted(pattern), withRegexLimits(regexLimits));
            assertValidity(schema, Value.of("a".repeat(100)), true);
        }

        static Stream<Arguments> patternsBeyondCompileLimits() {
            return Stream.of(
                    arguments("A pattern nested one level deeper than the limit allows",
                            DEFAULT_REGEX_LIMITS.withNestLimit(2), "(((a)))"),
                    arguments("A pattern whose compiled form exceeds the limit of compiled bytes",
                            DEFAULT_REGEX_LIMITS.withSizeLimit(10_000), "a{1000}"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("patternsBeyondCompileLimits")
        @DisplayName("A pattern beyond the limits of nesting and compiled bytes is no valid pattern")
        void rejectsPatternBeyondLimits(String description, RegexLimits regexLimits, String pattern) {
            assertRejected(json(STRING_WITH_PATTERN.formatted(pattern)), NO_VARIABLES, withRegexLimits(regexLimits),
                    SchemaProblem.INVALID_PATTERN, "/pattern");
        }

        @Test
        @DisplayName("A pattern longer than the limit of pattern bytes is no valid pattern")
        void limitsPatternBytes() {
            val limits = withRegexLimits(SchemaLimits.defaults().regexLimits().withMaxPatternBytes(2));
            assertThat(compile(STRING_WITH_PATTERN.formatted("\u00E4"), limits).isValid(Value.of("\u00E4"))).isTrue();
            assertRejected(json(STRING_WITH_PATTERN.formatted("a\u00E4")), NO_VARIABLES, limits,
                    SchemaProblem.INVALID_PATTERN, "/pattern");
        }

        @Test
        @DisplayName("A string longer than the limit of searched bytes is invalid")
        void limitsSearchedTextBytes() {
            val limits = withRegexLimits(SchemaLimits.defaults().regexLimits().withMaxTextBytes(3));
            val schema = compile(STRING_WITH_PATTERN.formatted("\u00E4"), limits);
            assertValidity(schema, Value.of("a\u00E4"), true);
            assertErrors(schema, Value.of("aa\u00E4"), error("", "/pattern", ValidationReason.REGEX_LIMIT));
        }

        @Test
        @DisplayName("A string that is no well-formed Unicode text is invalid for another reason than its length")
        void reportsTextThatCannotBeSearched() {
            val unpairedSurrogate = String.valueOf((char) 0xD800);
            assertErrors(compile(STRING_WITH_PATTERN.formatted("a")), Value.of(unpairedSurrogate),
                    error("", "/pattern", ValidationReason.REGEX_FAILURE));
        }
    }

    @Nested
    @DisplayName("Arguments")
    class ArgumentTests {
        private static final int VALID_LIMIT = 1;

        private static SchemaLimits limitsOf(int levels, int nodes, int values, int errors, RegexLimits regexLimits) {
            return new SchemaLimits(levels, nodes, values, errors, regexLimits);
        }

        private static int limitNamed(String name, String nameOfInvalidLimit, int invalidLimit) {
            return name.equals(nameOfInvalidLimit) ? invalidLimit : VALID_LIMIT;
        }

        @ParameterizedTest(name = "{0} must be at least {1}")
        @DisplayName("A limit below its minimum is refused with the name of the limit")
        @CsvSource({ "maxValueDepthLevels,0", "maxSchemaNodes,1", "maxSchemaValues,1", "maxErrors,0" })
        void rejectsLimitBelowMinimum(String name, int minimum) {
            val belowMinimum = minimum - 1;
            val levels       = limitNamed("maxValueDepthLevels", name, belowMinimum);
            val nodes        = limitNamed("maxSchemaNodes", name, belowMinimum);
            val values       = limitNamed("maxSchemaValues", name, belowMinimum);
            val errors       = limitNamed("maxErrors", name, belowMinimum);
            val regexLimits  = SchemaLimits.defaults().regexLimits();
            assertThatThrownBy(() -> limitsOf(levels, nodes, values, errors, regexLimits))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(SchemaLimits.ERROR_LIMIT_BELOW_MINIMUM.formatted(name, minimum, belowMinimum));
        }

        static Stream<Arguments> argumentsOfCompileWithNull() {
            return Stream.of(arguments("the variables", null, SchemaLimits.defaults()),
                    arguments("the limits", NO_VARIABLES, null));
        }

        @ParameterizedTest(name = "Null for {0}")
        @MethodSource("argumentsOfCompileWithNull")
        @DisplayName("Compiling refuses null for the variables and for the limits")
        void rejectsNullArgumentOfCompile(String argument, Map<String, Value> variables, SchemaLimits limits) {
            assertThatThrownBy(() -> Schema.compile(Value.TRUE, variables, limits))
                    .isInstanceOf(NullPointerException.class);
        }

        @NullSource
        @ParameterizedTest(name = "Null for the regex limits")
        @DisplayName("Limits refuse null for the regex limits")
        void rejectsNullRegexLimits(RegexLimits regexLimits) {
            assertThatThrownBy(() -> limitsOf(VALID_LIMIT, VALID_LIMIT, VALID_LIMIT, VALID_LIMIT, regexLimits))
                    .isInstanceOf(NullPointerException.class);
        }

        @NullSource
        @ParameterizedTest(name = "Null for the path prefix")
        @DisplayName("Proposals refuse null for the path prefix")
        void rejectsNullPathPrefix(String pathPrefix) {
            val schema = compile("{'type':'array'}");
            assertThatThrownBy(() -> schema.proposals(pathPrefix, 1)).isInstanceOf(NullPointerException.class);
        }

        static Stream<Arguments> negativeArgumentsOfProposals() {
            val schema = compile("{'type':'array'}");
            return Stream.of(
                    arguments("path levels", (ThrowingCallable) () -> schema.proposals("", -1),
                            Schema.ERROR_NEGATIVE_MAX_PATH_DEPTH_LEVELS),
                    arguments("proposals", (ThrowingCallable) () -> schema.proposals("", 1, -1),
                            Schema.ERROR_NEGATIVE_MAX_PROPOSALS));
        }

        @MethodSource("negativeArgumentsOfProposals")
        @ParameterizedTest(name = "A negative number of {0}")
        @DisplayName("A negative number of path levels or of proposals is refused")
        void rejectsNegativeArgumentOfProposals(String argument, ThrowingCallable request, String errorTemplate) {
            assertThatThrownBy(request).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(errorTemplate.formatted(-1));
        }
    }
}
