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
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static io.sapl.schema.SchemaTestSupport.compile;
import static io.sapl.schema.SchemaTestSupport.error;
import static io.sapl.schema.SchemaTestSupport.nonJsonValues;
import static io.sapl.schema.SchemaTestSupport.objectWithNullName;
import static io.sapl.schema.SchemaTestSupport.requirement;
import static io.sapl.schema.ValidationReason.NON_JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Non-JSON values: undefined, errors, Java null and objects with a null name")
class NonJsonValueTests {
    private static final String KEYWORDS_BEFORE_A_NON_JSON_VALUE = "enum, examples, default, const, title, required, prefixItems, oneOf, properties, $ref, type";

    static Stream<Arguments> valuesHoldingNonJsonValue() {
        return nonJsonValues().flatMap(nonJson -> Stream.of(arguments(nonJson, ""), arguments(arrayOf(nonJson), "/0"),
                arguments(Value.ofObject(Map.of("x", arrayOf(nonJson))), "/x/0")));
    }

    @ParameterizedTest(name = "{0} at {1}")
    @MethodSource("valuesHoldingNonJsonValue")
    @DisplayName("A non-JSON value is invalid wherever it lies, also under a schema that allows every value")
    void reportsNonJsonValue(Value value, String valuePointer) {
        assertErrors(compile("true"), value, error(valuePointer, "", NON_JSON));
        assertValidity(compile("{}"), value, false);
    }

    @ParameterizedTest(name = "The non-JSON value {0}")
    @MethodSource("io.sapl.schema.SchemaTestSupport#nonJsonValues")
    @DisplayName("A non-JSON value is reported at each field and element that holds one, with the schema of that place")
    void reportsNonJsonValueAtEveryPlace(Value nonJson) {
        val value  = Value.ofObject(Map.of("a", arrayOf(nonJson, nonJson), "b", nonJson));
        val schema = compile(
                """
                        {'type':'object','properties':{'a':{'type':'array','prefixItems':[true],'items':{}}},'additionalProperties':true}
                        """);
        assertThat(schema.validate(value).errors())
                .containsExactlyInAnyOrder(error("/a/0", "/properties/a/prefixItems/0", NON_JSON),
                        error("/a/1", "/properties/a/items", NON_JSON), error("/b", "/additionalProperties", NON_JSON))
                .satisfies(errors -> assertThat(schema.isValid(value)).isFalse());
    }

    static Stream<Arguments> javaNullAndObjectWithNullName() {
        return Stream.of(arguments("Java null", "{}", null),
                arguments("An object with a null name", "true", objectWithNullName()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("javaNullAndObjectWithNullName")
    @DisplayName("Java null and an object with a null name are invalid as a value and are no schema")
    void rejectsNonJsonValueAsValueAndAsSchema(String description, String schema, Value nonJson) {
        assertErrors(compile(schema), nonJson, error("", "", NON_JSON));
        assertRejected(nonJson, NO_VARIABLES, SchemaLimits.defaults(), SchemaProblem.NON_JSON, "");
    }

    static Stream<Arguments> objectsWithNullNameUnderLiterals() {
        return requirement(
                "An object with a null name is reported as a non-JSON value and not as different from the literals",
                Stream.of("true", "{'const':1}", "{'enum':[1,2]}")
                        .map(schema -> arguments("Under " + schema, schema, objectWithNullName(), ""))
                        .toArray(Arguments[]::new));
    }

    static Stream<Arguments> arraysHoldingNonJsonValueUnderLiteral() {
        return requirement(
                "An array that holds a non-JSON value is reported at that value and not as different from the literals",
                nonJsonValues().map(
                        nonJson -> arguments("The non-JSON value " + nonJson, "{'const':[1]}", arrayOf(nonJson), "/0"))
                        .toArray(Arguments[]::new));
    }

    static Stream<Arguments> objectsWithNonJsonTagValue() {
        val schema = """
                {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}},
                {'type':'object','required':['k'],'properties':{'k':{'const':2}}}]}
                """;
        return requirement("A non-JSON tag value is reported as that and not as a tag value that no member has",
                arguments("The tag value is undefined", schema, Value.ofObject(Map.of("k", Value.UNDEFINED)), "/k"),
                arguments("The tag value is an object with a null name", schema,
                        Value.ofObject(Map.of("k", objectWithNullName())), "/k"),
                arguments("The tag value is Java null", schema, ObjectValue.builder().put("k", null).build(), "/k"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @DisplayName("A non-JSON value is reported once and as a non-JSON value")
    @MethodSource({ "objectsWithNullNameUnderLiterals", "arraysHoldingNonJsonValueUnderLiteral",
            "objectsWithNonJsonTagValue" })
    void reportsNonJsonValueOnce(String requirement, String description, String schema, Value value,
            String valuePointer) {
        assertErrors(compile(schema), value, error(valuePointer, "", NON_JSON));
    }

    static Stream<Arguments> schemasHoldingNonJsonValue() {
        return nonJsonValues().flatMap(nonJson -> Stream.concat(Stream.of(arguments("the schema", nonJson, ""),
                arguments("items", Value.ofObject(Map.of("type", Value.of("array"), "items", nonJson)), "/items"),
                arguments("a definition", Value.ofObject(Map.of("$defs", Value.ofObject(Map.of("t", nonJson)))),
                        "/$defs/t")),
                Stream.of(KEYWORDS_BEFORE_A_NON_JSON_VALUE.split(", "))
                        .map(keyword -> arguments("the value of " + keyword,
                                Value.ofObject(Map.of(keyword, arrayOf(Value.ofObject(Map.of("x", nonJson))))),
                                "/" + keyword + "/0/x"))));
    }

    @ParameterizedTest(name = "{1} in {0}")
    @MethodSource("schemasHoldingNonJsonValue")
    @DisplayName("A non-JSON value in a schema is found first, also in an annotation and in a malformed keyword value")
    void rejectsSchemaHoldingNonJsonValue(String place, Value schema, String schemaPointer) {
        assertRejected(schema, NO_VARIABLES, SchemaLimits.defaults(), SchemaProblem.NON_JSON, schemaPointer);
    }
}
