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
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.schema.SchemaLimits;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.libraries.SchemaValidationLibrary.isCompliant;
import static io.sapl.functions.libraries.SchemaValidationLibrary.validate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("The jsonschema library checks values against schemas of the SAPL profile of JSON Schema")
class SchemaValidationLibraryTests {

    private static final String PERSON = """
            {"type": "object", "required": ["name"],
             "properties": {"name": {"type": "string", "minLength": 1}, "age": {"type": "integer", "minimum": 0}}}
            """;

    private static final String TEXT_BEYOND_LIMIT = "a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1);

    @Test
    @DisplayName("The library loads into a function broker")
    void loadsIntoBroker() {
        val broker = new DefaultFunctionBroker();
        assertThatCode(() -> broker.load(new SchemaValidationLibrary())).doesNotThrowAnyException();
    }

    @Nested
    @DisplayName("Compliance")
    class ComplianceTests {

        static Stream<Arguments> valuesOfPerson() {
            return Stream.of(arguments("""
                    {"name": "Alice", "age": 30}""", true), arguments("""
                    {"name": "Alice"}""", true), arguments("""
                    {"age": 30}""", false), arguments("""
                    {"name": "", "age": 30}""", false), arguments("""
                    {"name": "Alice", "age": 2.5}""", false), arguments("""
                    "Alice\"""", false));
        }

        @MethodSource("valuesOfPerson")
        @ParameterizedTest(name = "{0} is compliant = {1}")
        @DisplayName("A value is compliant if the schema allows it")
        void answersWhetherValueIsCompliant(String value, boolean isCompliant) {
            assertThat(isCompliant(json(value), json(PERSON))).isEqualTo(Value.of(isCompliant));
        }

        static Stream<Arguments> valuesThatAreNoJson() {
            val error = Value.error("The value failed.");
            return Stream.of(arguments("an undefined value is not compliant", Value.UNDEFINED, Value.FALSE),
                    arguments("an error as the value is the result", error, error));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("valuesThatAreNoJson")
        @DisplayName("An undefined value is not compliant and an error as the value is the result")
        void answersValueThatIsNoJson(String description, Value value, Value expected) {
            assertThat(isCompliant(value, json(PERSON))).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(booleans = { true, false })
        @DisplayName("A Boolean schema allows every value or none")
        void takesBooleanSchema(boolean schema) {
            assertThat(isCompliant(json("{\"a\": [1]}"), Value.of(schema))).isEqualTo(Value.of(schema));
        }
    }

    @Nested
    @DisplayName("Variable schemas")
    class VariableSchemaTests {

        private static final String ORDER = """
                {"type": "object", "properties": {"shipping": {"$ref": "sapl:variable:address"}}}
                """;

        private static final String ADDRESS = """
                {"type": "object", "required": ["city"], "properties": {"city": {"type": "string"}}}
                """;

        static Stream<Arguments> orders() {
            return Stream.of(arguments("""
                    {"shipping": {"city": "Berlin"}}""", true), arguments("""
                    {"shipping": {"zip": "10115"}}""", false));
        }

        @MethodSource("orders")
        @ParameterizedTest(name = "{0} is compliant = {1}")
        @DisplayName("A reference names a variable schema by its name in the object of variable schemas")
        void resolvesReferenceToVariableSchema(String order, boolean isCompliant) {
            val variableSchemas = ObjectValue.builder().put("address", json(ADDRESS)).build();
            assertThat(isCompliant(json(order), json(ORDER), variableSchemas)).isEqualTo(Value.of(isCompliant));
        }

        @Test
        @DisplayName("A reference to a variable schema that is not given is an error")
        void refusesReferenceToMissingVariableSchema() {
            assertThat(isCompliant(json("{}"), json(ORDER), Value.EMPTY_OBJECT)).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("A validation error in a variable schema names the variable and the reference that leads to it")
        void reportsErrorInVariableSchema() {
            val variableSchemas = ObjectValue.builder().put("address", json(ADDRESS)).build();
            assertThat(validate(json("""
                    {"shipping": {"city": 1}}"""), json(ORDER), variableSchemas)).isEqualTo(json("""
                    {"valid": false, "truncated": false, "errors": [{"valuePointer": "/shipping/city",
                     "schemaPointer": "/properties/city/type", "reason": "TYPE", "variable": "address",
                     "referencePointer": "/properties/shipping/$ref"}]}
                    """));
        }
    }

    @Nested
    @DisplayName("Schemas outside the profile")
    class RejectedSchemaTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("A schema outside the profile is an error in every function, whatever the value")
        @ValueSource(strings = { """
                {"not": true}""", """
                {"minLength": 1}""", """
                {"type": "nope"}""", """
                {"$ref": "https://example.com/schema.json"}""", """
                {"$ref": "file:///etc/passwd"}""", """
                {"type": "string", "pattern": "(?=a)"}""", "1" })
        void refusesSchemaOutsideProfile(String schema) {
            assertThat(Stream.of(isCompliant(json("\"a\""), json(schema)), validate(json("\"a\""), json(schema))))
                    .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
        }
    }

    @Nested
    @DisplayName("Values the limits keep from being checked")
    class LimitTests {

        static Stream<Arguments> valuesBeyondLimits() {
            return Stream.of(arguments("a text longer than a pattern may search", """
                    {"type": "string", "pattern": "^a+$"}""", Value.of(TEXT_BEYOND_LIMIT)),
                    arguments("a text that a pattern cannot search", """
                            {"type": "string", "pattern": "a"}""", Value.of(String.valueOf((char) 0xD800))),
                    arguments("a value deeper than the depth limit", "true", nestedArrays(300)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("valuesBeyondLimits")
        @DisplayName("A value that a limit keeps from being checked is an error, so that a negated check cannot let it through")
        void answersValueBeyondLimitsWithError(String description, String schema, Value value) {
            assertThat(Stream.of(isCompliant(value, json(schema)), validate(value, json(schema))))
                    .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
        }

        private static Value nestedArrays(int levels) {
            Value value = Value.ONE;
            for (var level = 0; level < levels; level++) {
                value = Value.ofArray(value);
            }
            return value;
        }
    }

    @Nested
    @DisplayName("Validation reports")
    class ValidationReportTests {

        static Stream<Arguments> reports() {
            return Stream.of(arguments("a valid value has a report without errors", json("""
                    {"name": "Alice"}"""), """
                    {"valid": true, "truncated": false, "errors": []}"""),
                    arguments("a report locates each error in the value and in the schema and names its reason",
                            json("""
                                    {"name": "", "age": -1}"""),
                            """
                                    {"valid": false, "truncated": false, "errors": [
                                     {"valuePointer": "/name", "schemaPointer": "/properties/name/minLength", "reason": "MIN_LENGTH"},
                                     {"valuePointer": "/age", "schemaPointer": "/properties/age/minimum", "reason": "MINIMUM"}]}
                                    """),
                    arguments("an undefined value has a report that names it as no JSON value", Value.UNDEFINED, """
                            {"valid": false, "truncated": false, "errors": [
                             {"valuePointer": "", "schemaPointer": "", "reason": "NON_JSON"}]}
                            """));
        }

        @MethodSource("reports")
        @ParameterizedTest(name = "{0}")
        @DisplayName("A report states whether the value is valid and locates each error with its reason")
        void reportsValidityAndErrors(String description, Value value, String report) {
            assertThat(validate(value, json(PERSON))).isEqualTo(json(report));
        }

        @Test
        @DisplayName("A report of a value with more errors than the limit is marked as truncated")
        void marksTruncatedReport() {
            val maxErrors = SchemaLimits.defaults().maxErrors();
            val elements  = Value.ofArray(Collections.nCopies(maxErrors + 1, Value.ONE));
            val result    = (ObjectValue) validate(elements, json("""
                    {"type": "array", "items": false}"""));
            assertThat(result).satisfies(report -> assertThat(report.get("truncated")).isEqualTo(Value.TRUE),
                    report -> assertThat((ArrayValue) report.get("errors")).hasSize(maxErrors));
        }
    }
}
