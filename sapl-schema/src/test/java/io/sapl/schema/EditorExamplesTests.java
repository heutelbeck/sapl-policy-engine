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
import static io.sapl.schema.SchemaTestSupport.assertProposalPaths;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Schemas from the editor examples")
class EditorExamplesTests {
    private static final int    EDITOR_PATH_DEPTH_LEVELS = 5;
    private static final String NO_ID                    = "";
    private static final String EMPTY_ID                 = """
            "$id": "",""";
    private static final String PERSON_ID                = """
            "$id": "https://example.com/person.schema.json",""";
    private static final String LAST_NAME                = """
            "lastName": { "type": "string", "description": "The person's last name." }""";
    private static final String PARENT_AS_STRING         = """
            "parent": { "type": "string" }""";
    private static final String PARENT_AS_PERSON         = """
            "parent": { "$ref": "#" }""";

    private static String person(String idKeyword, String thirdField) {
        return """
                {\
                  %s\
                  "$schema": "https://json-schema.org/draft/2020-12/schema",\
                  "title": "Person",\
                  "type": "object",\
                  "properties": {\
                    "firstName": { "type": "string", "description": "The person's first name." },\
                    "age": {\
                      "description": "Age in years which must be equal to or greater than zero.",\
                      "type": "integer",\
                      "minimum": 0\
                    },\
                    %s\
                  }\
                }\
                """.formatted(idKeyword, thirdField);
    }

    private static String triangle(String triangleKeywords) {
        return """
                {\
                  "$id": "https://example.com/triangle.schema.json",\
                  "$schema": "https://json-schema.org/draft/2020-12/schema",\
                  "title": "Triangle",\
                  %s\
                }\
                """.formatted(triangleKeywords);
    }

    private static String triangleOfCorners(String firstCoordinate, String secondCoordinate, String thirdCoordinate) {
        return triangle("""
                "type": "object",\
                "properties": {\
                  "A": { "$ref": "#/$defs/coordinates" },\
                  "B": { "$ref": "#/$defs/coordinates" },\
                  "C": { "$ref": "#/$defs/coordinates" }\
                },\
                "$defs": {\
                  "coordinates": {\
                    "type": "object",\
                    "properties": {\
                      "%s": { "type": "integer" },\
                      "%s": { "type": "integer" },\
                      "%s": { "type": "integer" }\
                    }\
                  }\
                }""".formatted(firstCoordinate, secondCoordinate, thirdCoordinate));
    }

    static Stream<Arguments> editorExamples() {
        return Stream.of(arguments("An empty schema has no paths", "{}", List.of()),
                arguments("Each field of an object is a path", person(PERSON_ID, LAST_NAME),
                        List.of(".firstName", ".age", ".lastName")),
                arguments("Three fields reference the same definition", triangleOfCorners("x", "y", "z"),
                        List.of(".A", ".A.x", ".A.y", ".A.z", ".B", ".B.x", ".B.y", ".B.z", ".C", ".C.x", ".C.y",
                                ".C.z")),
                arguments("An object without properties has no paths", triangle("""
                        "type": "object\""""), List.of()),
                arguments("An array without items has the path of its elements", triangle("""
                        "type": "array\""""), List.of("[]")),
                arguments("A field name with a space is quoted",
                        triangleOfCorners("x coordinate", "y coordinate", "z coordinate"),
                        List.of(".A", ".A.'x coordinate'", ".A.'y coordinate'", ".A.'z coordinate'", ".B",
                                ".B.'x coordinate'", ".B.'y coordinate'", ".B.'z coordinate'", ".C",
                                ".C.'x coordinate'", ".C.'y coordinate'", ".C.'z coordinate'")),
                arguments("A quote, a backslash and a tab in a field name are escaped", triangle("""
                        "type": "object",
                        "properties": {
                          "a\\"b": { "type": "integer" },
                          "c\\\\d": { "type": "integer" },
                          "e\\tf": { "type": "integer" }
                        }"""), List.of(".a\\\"b", ".c\\\\d", ".e\\tf")),
                arguments("A field that references the root repeats the paths down to the requested levels",
                        person(PERSON_ID, PARENT_AS_PERSON),
                        List.of(".firstName", ".age", ".parent", ".parent.firstName", ".parent.age", ".parent.parent",
                                ".parent.parent.firstName", ".parent.parent.age", ".parent.parent.parent",
                                ".parent.parent.parent.firstName", ".parent.parent.parent.age",
                                ".parent.parent.parent.parent", ".parent.parent.parent.parent.firstName",
                                ".parent.parent.parent.parent.age", ".parent.parent.parent.parent.parent")),
                arguments("A schema needs no ID", person(NO_ID, PARENT_AS_STRING),
                        List.of(".firstName", ".age", ".parent")),
                arguments("A schema may have an empty ID", person(EMPTY_ID, PARENT_AS_STRING),
                        List.of(".firstName", ".age", ".parent")));
    }

    @MethodSource("editorExamples")
    @ParameterizedTest(name = "{0}")
    @DisplayName("The editor gets the paths of its examples in schema order")
    void listsPathsOfEditorExample(String requirement, String schema, List<String> expectedPaths) {
        val compiledSchema = Schema.compile(Value.ofJson(schema), NO_VARIABLES, SchemaLimits.defaults());
        assertProposalPaths(compiledSchema, "", EDITOR_PATH_DEPTH_LEVELS, expectedPaths.toArray(String[]::new));
    }
}
