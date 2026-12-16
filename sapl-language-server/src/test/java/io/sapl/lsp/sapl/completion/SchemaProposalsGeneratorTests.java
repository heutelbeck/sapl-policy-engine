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
package io.sapl.lsp.sapl.completion;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Completion proposals from schemas of the SAPL profile of JSON Schema")
class SchemaProposalsGeneratorTests {

    private static final String PERSON = """
            {
              "type": "object",
              "properties": {
                "name":    { "type": "string" },
                "address": { "$ref": "#/$defs/address" },
                "roles":   { "type": "array", "items": { "type": "object", "properties": { "id": { "type": "integer" } } } }
              },
              "$defs": {
                "address": { "type": "object", "properties": { "city": { "type": "string" }, "zip": { "type": "string" } } }
              }
            }
            """;

    private static List<String> proposalsOf(String schema) {
        return SchemaProposalsGenerator.getCodeTemplates("subject", json(schema), Map.of());
    }

    private static String emptyFields(int count) {
        return IntStream.range(0, count).mapToObj("\"f%d\": {}"::formatted).collect(joining(", "));
    }

    @Nested
    @DisplayName("Paths of a schema")
    class PathTests {

        @Test
        @DisplayName("A schema proposes its fields, the fields of referenced schemas and the elements of arrays after the prefix")
        void proposesFieldsReferencesAndElements() {
            assertThat(proposalsOf(PERSON)).containsExactly("subject.name", "subject.address", "subject.address.city",
                    "subject.address.zip", "subject.roles", "subject.roles[]", "subject.roles[].id");
        }

        static Stream<Arguments> unions() {
            return Stream.of(arguments("type array", """
                    {"type": ["object", "null"], "properties": {"a": {"type": "string"}}}""", List.of("subject.a")),
                    arguments("allOf",
                            """
                                    {"type": "object", "allOf": [{"type": "object", "properties": {"a": {}}}, {"type": "object", "properties": {"b": {}}}]}""",
                            List.of("subject.a", "subject.b")),
                    arguments("tagged oneOf",
                            """
                                    {"oneOf": [
                                      {"type": "object", "required": ["kind"], "properties": {"kind": {"const": "file"}, "size": {"type": "integer"}}},
                                      {"type": "object", "required": ["kind"], "properties": {"kind": {"const": "folder"}, "children": {"type": "array"}}}]}""",
                            List.of("subject.kind", "subject.size", "subject.children", "subject.children[]")));
        }

        @MethodSource("unions")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Schemas that hold together and members of unions propose their paths")
        void proposesPathsOfCombinedSchemas(String description, String schema, List<String> paths) {
            assertThat(proposalsOf(schema)).containsExactlyInAnyOrderElementsOf(paths);
        }

        @Test
        @DisplayName("A field name with a space is quoted and special characters are escaped")
        void escapesFieldNames() {
            assertThat(proposalsOf("""
                    {"type": "object", "properties": {"first name": {}, "it's": {}}}"""))
                    .containsExactly("subject.'first name'", "subject.it\\'s");
        }

        @Test
        @DisplayName("A schema that references itself proposes paths down to a bounded depth")
        void boundsRecursiveSchema() {
            val proposals = proposalsOf("""
                    {"type": "object", "properties": {"parent": {"$ref": "#"}}}""");
            assertThat(proposals).hasSize(SchemaProposalsGenerator.MAX_PATH_DEPTH_LEVELS).startsWith("subject.parent",
                    "subject.parent.parent");
        }

        @Test
        @DisplayName("A schema with more paths than an editor shows proposes the first ones")
        void limitsNumberOfProposals() {
            val fields = emptyFields(SchemaProposalsGenerator.MAX_PROPOSALS_IN_EDITOR + 1);
            assertThat(proposalsOf("""
                    {"type": "object", "properties": {%s}}""".formatted(fields)))
                    .hasSize(SchemaProposalsGenerator.MAX_PROPOSALS_IN_EDITOR).startsWith("subject.f0");
        }
    }

    @Nested
    @DisplayName("Variable schemas")
    class VariableSchemaTests {

        @Test
        @DisplayName("A reference to a variable schema proposes the paths of the schema the PDP variable holds")
        void proposesPathsOfReferencedVariableSchema() {
            val variables = Map.of("address", json("""
                    {"type": "object", "properties": {"city": {"type": "string"}}}"""));
            assertThat(SchemaProposalsGenerator.getCodeTemplates("subject", json("""
                    {"type": "object", "properties": {"home": {"$ref": "sapl:variable:address"}}}"""), variables))
                    .containsExactly("subject.home", "subject.home.city");
        }

        @Test
        @DisplayName("A reference to a PDP variable that is not defined proposes nothing")
        void proposesNothingForMissingVariableSchema() {
            assertThat(proposalsOf("""
                    {"type": "object", "properties": {"home": {"$ref": "sapl:variable:address"}}}""")).isEmpty();
        }
    }

    @Nested
    @DisplayName("Paths below a path of a schema")
    class NavigationTests {

        static Stream<Arguments> pathsBelow() {
            return Stream.of(arguments(".address", List.of("home.city", "home.zip")),
                    arguments(".roles", List.of("home[]", "home[].id")), arguments(".roles[]", List.of("home.id")),
                    arguments(".nam", List.of()), arguments(".name", List.of()));
        }

        @MethodSource("pathsBelow")
        @ParameterizedTest(name = "below {0}")
        @DisplayName("A value read from a path of a schema proposes the paths below it")
        void proposesPathsBelowPath(String path, List<String> paths) {
            var at = SchemaAtPath.of(json(PERSON));
            for (val step : path.split("(?=[.\\[])")) {
                at = "[]".equals(step) ? at.elements() : at.field(step.substring(1));
            }
            assertThat(SchemaProposalsGenerator.getCodeTemplates("home", at, Map.of()))
                    .containsExactlyElementsOf(paths);
        }

        @Test
        @DisplayName("Below a path the editor takes the paths from the first ones an editor shows of the whole schema")
        void searchesNoMorePathsThanAnEditorShows() {
            val fields = emptyFields(2 * SchemaProposalsGenerator.MAX_PROPOSALS_IN_EDITOR);
            val schema = json("""
                    {"type": "object", "properties": {"a": {"type": "object", "properties": {%s}}}}"""
                    .formatted(fields));
            assertThat(SchemaProposalsGenerator.getCodeTemplates("home", SchemaAtPath.of(schema).field("a"), Map.of()))
                    .hasSize(SchemaProposalsGenerator.MAX_PROPOSALS_IN_EDITOR - 1).startsWith("home.f0");
        }
    }

    @Nested
    @DisplayName("Schemas without proposals")
    class NoProposalTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("A schema outside the profile or one without fields and elements proposes nothing")
        @ValueSource(strings = { """
                {"properties": {"a": {}}}""", """
                {"type": "object", "not": {}}""", """
                {"$ref": "https://example.com/person"}""", "123", "{}", "true" })
        void proposesNothing(String schema) {
            assertThat(proposalsOf(schema)).isEmpty();
        }

        @Test
        @DisplayName("An error in the place of a schema proposes nothing")
        void proposesNothingForError() {
            assertThat(
                    SchemaProposalsGenerator.getCodeTemplates("subject", Value.error("The schema failed."), Map.of()))
                    .isEmpty();
        }
    }
}
