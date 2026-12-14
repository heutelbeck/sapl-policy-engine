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
package io.sapl.compiler.util;

import com.networknt.schema.SpecificationVersion;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.compiler.util.SchemaApplicationDepth.ERROR_ENDLESS_REFERENCE;
import static io.sapl.compiler.util.SchemaApplicationDepth.ERROR_SCHEMA_TOO_DEEP;
import static io.sapl.compiler.util.SchemaApplicationDepth.ERROR_TOO_MANY_APPLICATIONS;
import static io.sapl.compiler.util.SchemaApplicationDepth.MAX_NESTED_APPLICATIONS;
import static io.sapl.compiler.util.SchemaApplicationDepth.MAX_SCHEMA_DEPTH;
import static io.sapl.compiler.util.SchemaApplicationDepth.applicationOf;
import static io.sapl.compiler.util.SchemaApplicationDepth.problemOfApplying;
import static io.sapl.functions.libraries.SchemaValidationLibrary.isCompliant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SchemaApplicationDepth")
class SchemaApplicationDepthTests {

    private static final int    APPLICATORS_IN_A_BODY = 4;
    private static final String DRAFT_7               = SpecificationVersion.DRAFT_7.getDialectId();
    private static final String DRAFT_2019_09         = SpecificationVersion.DRAFT_2019_09.getDialectId();

    private static Optional<String> problemOf(ObjectValue schema) {
        return problemOfApplying(ValueJsonMarshaller.toJsonNode(schema), Map.of());
    }

    private static Optional<String> problemOf(String schema, List<String> provided) {
        val providedById = new HashMap<String, JsonNode>();
        for (val written : provided) {
            val node = ValueJsonMarshaller.toJsonNode(json(written));
            providedById.put(node.get("$id").asString(), node);
        }
        return problemOfApplying(ValueJsonMarshaller.toJsonNode(json(schema)), providedById);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema whose reference leads back to its own schema without reading further into the value cannot be applied, and the problem names the reference as written")
    void whenReferenceLeadsBackToItsOwnSchemaThenProblemNamesTheReference(String description, String schema,
            List<String> provided, String reference) {
        assertThat(problemOf(schema, provided)).contains(ERROR_ENDLESS_REFERENCE.formatted(reference));
    }

    private static Stream<Arguments> whenReferenceLeadsBackToItsOwnSchemaThenProblemNamesTheReference() {
        return Stream.of(arguments("a schema that is its own reference", """
                {"$ref": "#"}
                """, List.of(), "#"), arguments("through allOf", """
                {"allOf": [{"type": "string"}, {"$ref": "#"}]}
                """, List.of(), "#"), arguments("through anyOf, behind an alternative that accepts", """
                {"anyOf": [{"type": "string"}, {"$ref": "#"}]}
                """, List.of(), "#"), arguments("through oneOf", """
                {"oneOf": [{"type": "string"}, {"$ref": "#"}]}
                """, List.of(), "#"), arguments("through not", """
                {"not": {"$ref": "#"}}
                """, List.of(), "#"), arguments("through if", """
                {"if": {"$ref": "#"}}
                """, List.of(), "#"), arguments("through then", """
                {"if": {"type": "number"}, "then": {"$ref": "#"}}
                """, List.of(), "#"), arguments("through else", """
                {"if": {"type": "number"}, "else": {"$ref": "#"}}
                """, List.of(), "#"), arguments("through dependentSchemas", """
                {"dependentSchemas": {"staffId": {"$ref": "#"}}}
                """, List.of(), "#"), arguments("through dependencies", """
                {"dependencies": {"staffId": {"$ref": "#"}}}
                """, List.of(), "#"), arguments("through dependencies under draft 7", """
                {"$schema": "%s", "dependencies": {"staffId": {"$ref": "#"}}}
                """.formatted(DRAFT_7), List.of(), "#"),
                arguments("two definitions that apply one another through allOf", """
                        {"$ref": "#/$defs/staff",
                         "$defs": {"staff": {"allOf": [{"$ref": "#/$defs/nurse"}]},
                                   "nurse": {"allOf": [{"$ref": "#/$defs/staff"}]}}}
                        """, List.of(), "#/$defs/staff"),
                arguments("an empty reference beside a provided schema with an empty $id", """
                        {"$ref": ""}
                        """, List.of("""
                        {"$id": "", "type": "string"}
                        """), ""), arguments("a definition that no reference names", """
                        {"type": "string", "$defs": {"staff": {"$ref": "#/$defs/staff"}}}
                        """, List.of(), "#/$defs/staff"), arguments("a referenced provided schema", """
                        {"$ref": "urn:ward:staff"}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "not": {"$ref": "urn:ward:staff"}}
                        """), "urn:ward:staff"),
                arguments("a definition of a referenced provided schema that no reference names", """
                        {"$ref": "urn:ward:staff"}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "type": "string", "$defs": {"nurse": {"$ref": "#/$defs/nurse"}}}
                        """), "#/$defs/nurse"), arguments("a dynamic reference", """
                        {"$dynamicAnchor": "node", "$dynamicRef": "#node"}
                        """, List.of(), "#node"), arguments("a recursive reference of draft 2019-09", """
                        {"$schema": "%s", "$recursiveAnchor": true, "$recursiveRef": "#"}
                        """.formatted(DRAFT_2019_09), List.of(), "#"),
                arguments("a reference of draft 7 beside other keywords", """
                        {"$schema": "%s", "$ref": "#", "type": "string"}
                        """.formatted(DRAFT_7), List.of(), "#"),
                arguments("a reference beside an allOf that leads back", """
                        {"$ref": "#/$defs/staff", "allOf": [{"$ref": "#"}], "$defs": {"staff": {"type": "string"}}}
                        """, List.of(), "#/$defs/staff"));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema whose reference leads back to its own schema for a part of the value can be applied")
    void whenReferenceLeadsBackForAPartOfTheValueThenNoProblem(String description, String schema,
            List<String> provided) {
        assertThat(problemOf(schema, provided)).isEmpty();
    }

    private static Stream<Arguments> whenReferenceLeadsBackForAPartOfTheValueThenNoProblem() {
        return Stream.of(arguments("through properties", """
                {"type": "object", "properties": {"deputy": {"$ref": "#"}}}
                """, List.of()), arguments("through items", """
                {"type": "array", "items": {"$ref": "#"}}
                """, List.of()), arguments("through prefixItems", """
                {"type": "array", "prefixItems": [{"$ref": "#"}]}
                """, List.of()), arguments("through additionalProperties", """
                {"type": "object", "additionalProperties": {"$ref": "#"}}
                """, List.of()), arguments("through contains", """
                {"contains": {"$ref": "#"}}
                """, List.of()), arguments("through patternProperties", """
                {"type": "object", "patternProperties": {"^deputy": {"$ref": "#"}}}
                """, List.of()), arguments("through propertyNames", """
                {"propertyNames": {"$ref": "#"}}
                """, List.of()), arguments("two definitions that each read a property for the other", """
                {"$ref": "#/$defs/staff",
                 "$defs": {"staff": {"type": "object", "properties": {"nurse": {"$ref": "#/$defs/nurse"}}},
                           "nurse": {"type": "object", "properties": {"staff": {"$ref": "#/$defs/staff"}}}}}
                """, List.of()), arguments("a reference to a meta-schema", """
                {"$ref": "%s"}
                """.formatted(SpecificationVersion.DRAFT_2020_12.getDialectId()), List.of()),
                arguments("a provided schema that references another provided schema", """
                        {"$ref": "urn:ward:staff"}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "type": "object", "properties": {"badge": {"$ref": "urn:ward:badge"}}}
                        """, """
                        {"$id": "urn:ward:badge", "type": "string"}
                        """)), arguments("a provided schema that references a schema the inline schema identifies", """
                        {"$ref": "urn:ward:staff", "$defs": {"badge": {"$id": "urn:ward:badge", "type": "string"}}}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "type": "object", "properties": {"badge": {"$ref": "urn:ward:badge"}}}
                        """)), arguments("a provided schema under a URN that names another schema without a scheme", """
                        {"$ref": "urn:ward:staff"}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "allOf": [{"$ref": "badge"}]}
                        """, """
                        {"$id": "badge", "type": "string"}
                        """)), arguments("a definition that is applied twice in place", """
                        {"allOf": [{"$ref": "#/$defs/staff"}, {"$ref": "#/$defs/staff"}],
                         "$defs": {"staff": {"type": "string"}}}
                        """, List.of()), arguments("a provided schema that no reference names", """
                        {"type": "string"}
                        """, List.of("""
                        {"$id": "urn:ward:staff", "$ref": "urn:ward:staff"}
                        """)), arguments("a reference of draft 7 beside an allOf that would lead back", """
                        {"$schema": "%s", "$ref": "#/definitions/staff", "allOf": [{"$ref": "#"}],
                         "definitions": {"staff": {"type": "string"}}}
                        """.formatted(DRAFT_7), List.of()),
                arguments("a dynamic reference under draft 2019-09, which does not read it", """
                        {"$schema": "%s", "$dynamicAnchor": "node", "$dynamicRef": "#node"}
                        """.formatted(DRAFT_2019_09), List.of()));
    }

    @Test
    @DisplayName("a schema that applies as many schemas within one another as allowed can be applied")
    void whenSchemaAppliesAsManySchemasAsAllowedThenNoProblem() {
        val problems = List.of(problemOf(nestedSchema(MAX_SCHEMA_DEPTH, "not")),
                problemOf(nestedSchema(MAX_SCHEMA_DEPTH, "allOf")), problemOf(chainedSchema(MAX_SCHEMA_DEPTH)),
                problemOf(unnamedChain(MAX_SCHEMA_DEPTH, true)), problemOf(unnamedChain(MAX_SCHEMA_DEPTH, false)));
        assertThat(problems).containsOnly(Optional.empty());
    }

    @Test
    @DisplayName("the schema validator validates with a schema that applies as many schemas within one another as allowed")
    void whenSchemaAppliesAsManySchemasAsAllowedThenValidatorValidates() {
        val answers = List.of(isCompliant(Value.of(1), nestedSchema(MAX_SCHEMA_DEPTH, "not")),
                isCompliant(Value.of(1), nestedSchema(MAX_SCHEMA_DEPTH, "allOf")),
                isCompliant(Value.of(1), chainedSchema(MAX_SCHEMA_DEPTH)));
        assertThat(answers).containsExactly(Value.of((MAX_SCHEMA_DEPTH - 1) % 2 == 0), Value.TRUE,
                Value.of((MAX_SCHEMA_DEPTH - 1) / 2 % 2 == 0));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that references itself for a part of the value can be applied to a value as deep as the limit allows and to no deeper one")
    void whenSchemaReferencesItselfForAPartOfTheValueThenTheLevelsOfTheValueAreLimited(String applicator, String body,
            int appliedByAnApplicator) {
        val application = applicationOf(ValueJsonMarshaller.toJsonNode(json(recursiveSchema(body))), Map.of());
        // The schema a, its body and the reference back to a for each level. The schema
        // itself and the schema a for the text come on top of the levels.
        val deepest = (MAX_NESTED_APPLICATIONS - 2) / (1 + APPLICATORS_IN_A_BODY * appliedByAnApplicator + 1);
        assertThat(List.of(application.problemOfApplyingTo(nestedArrays(deepest)),
                application.problemOfApplyingTo(nestedArrays(deepest + 1)),
                application.problemOfApplyingTo(nestedArrays(ValueJsonMarshaller.MAX_DEPTH - 1))))
                .containsExactly(Optional.empty(),
                        Optional.of(ERROR_TOO_MANY_APPLICATIONS.formatted(MAX_NESTED_APPLICATIONS, deepest + 1)),
                        Optional.of(ERROR_TOO_MANY_APPLICATIONS.formatted(MAX_NESTED_APPLICATIONS,
                                ValueJsonMarshaller.MAX_DEPTH - 1)));
    }

    // The applicator, how one of them is written around the schema X, and the schemas
    // it applies within one another.
    private static Stream<Arguments> whenSchemaReferencesItselfForAPartOfTheValueThenTheLevelsOfTheValueAreLimited() {
        return Stream.of(arguments("allOf", """
                {"allOf": [{}, X]}""", 1), arguments("anyOf", """
                {"anyOf": [X, false]}""", 1), arguments("oneOf", """
                {"oneOf": [false, X]}""", 1), arguments("not", """
                {"not": {"not": X}}""", 2), arguments("if", """
                {"if": X, "then": {}, "else": false}""", 1), arguments("then", """
                {"if": {}, "then": X}""", 1));
    }

    @Test
    @DisplayName("a schema that does not reference itself can be applied to a value of any depth")
    void whenSchemaDoesNotReferenceItselfThenTheLevelsOfTheValueAreNotLimited() {
        val nested      = """
                {"items": {"items": {"type": "string"}}}
                """;
        val application = applicationOf(ValueJsonMarshaller.toJsonNode(json(nested)), Map.of());
        assertThat(application.problemOfApplyingTo(nestedArrays(ValueJsonMarshaller.MAX_DEPTH - 1))).isEmpty();
    }

    // A schema that references itself below items and applies the applicators of a body
    // for each level of the value.
    private static String recursiveSchema(String body) {
        var applied = """
                {"$ref": "#/$defs/a"}""";
        for (var applicator = 0; applicator < APPLICATORS_IN_A_BODY; applicator++) {
            applied = body.replace("X", applied);
        }
        return """
                {"$defs": {"a": {"maxLength": 1, "items": %s}}, "$ref": "#/$defs/a"}
                """.formatted(applied);
    }

    // Arrays within one another around a text.
    private static JsonNode nestedArrays(int levels) {
        Value value = Value.of("o");
        for (var level = 0; level < levels; level++) {
            value = Value.ofArray(value);
        }
        return ValueJsonMarshaller.toJsonNode(value);
    }

    @Test
    @DisplayName("a provided schema that declares no dialect applies the schemas of the keywords the dialect of the referencing schema knows")
    void whenProvidedSchemaDeclaresNoDialectThenItsDepthCountsByTheDialectOfTheReferencingSchema() {
        val schema     = """
                {"$schema": "%s", "$ref": "urn:ward:record"}
                """.formatted(DRAFT_7);
        val nested     = "{\"unevaluatedProperties\": ".repeat(MAX_SCHEMA_DEPTH) + "{}" + "}".repeat(MAX_SCHEMA_DEPTH);
        val undeclared = """
                {"$id": "urn:ward:record", "unevaluatedProperties": %s}
                """.formatted(nested);
        val declared   = """
                {"$schema": "%s", "$id": "urn:ward:record", "unevaluatedProperties": %s}
                """.formatted(SpecificationVersion.DRAFT_2020_12.getDialectId(), nested);
        assertThat(List.of(problemOf(schema, List.of(undeclared)), problemOf(schema, List.of(declared))))
                .containsExactly(Optional.empty(), Optional.of(ERROR_SCHEMA_TOO_DEEP.formatted(MAX_SCHEMA_DEPTH)));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that applies more schemas within one another than allowed cannot be applied, also through references")
    void whenSchemaAppliesMoreSchemasThanAllowedThenProblem(String description, ObjectValue schema) {
        assertThat(problemOf(schema)).contains(ERROR_SCHEMA_TOO_DEEP.formatted(MAX_SCHEMA_DEPTH));
    }

    private static Stream<Arguments> whenSchemaAppliesMoreSchemasThanAllowedThenProblem() {
        return Stream.of(arguments("nested by not", nestedSchema(MAX_SCHEMA_DEPTH + 1, "not")),
                arguments("nested by allOf", nestedSchema(MAX_SCHEMA_DEPTH + 1, "allOf")),
                arguments("a chain of references just beyond the limit", chainedSchema(MAX_SCHEMA_DEPTH + 2)),
                arguments("a long chain of references", chainedSchema(5000)),
                arguments("a chain of definitions that no reference names, just beyond the limit",
                        unnamedChain(MAX_SCHEMA_DEPTH + 1, true)),
                arguments("the same chain with its last definition declared first",
                        unnamedChain(MAX_SCHEMA_DEPTH + 1, false)),
                arguments("a long chain of definitions that no reference names", unnamedChain(20000, true)),
                arguments("the same long chain with its last definition declared first", unnamedChain(20000, false)));
    }

    // Definitions that each are a reference to the next one, and that no reference of the
    // schema names. They are declared from the first to the last, or from the last to the first.
    private static ObjectValue unnamedChain(int length, boolean firstDeclaredFirst) {
        val definitions = new ArrayList<String>();
        for (var link = 0; link < length; link++) {
            val definition = link + 1 == length ? "{}" : "{\"$ref\": \"#/$defs/d%d\"}".formatted(link + 1);
            definitions.add("\"d%d\": %s".formatted(link, definition));
        }
        if (!firstDeclaredFirst) {
            Collections.reverse(definitions);
        }
        return (ObjectValue) json("{\"$defs\": {%s}}".formatted(String.join(", ", definitions)));
    }

    private static ObjectValue nestedSchema(int depth, String keyword) {
        val open  = "allOf".equals(keyword) ? "{\"allOf\": [" : "{\"not\": ";
        val close = "allOf".equals(keyword) ? "]}" : "}";
        return (ObjectValue) json(open.repeat(depth - 1) + "{}" + close.repeat(depth - 1));
    }

    private static ObjectValue chainedSchema(int depth) {
        val links       = (depth - 1) / 2;
        val definitions = new StringBuilder();
        for (var link = 0; link < links; link++) {
            val next = link + 1 == links ? "{}" : "{\"$ref\": \"#/$defs/d%d\"}".formatted(link + 1);
            if (link > 0) {
                definitions.append(", ");
            }
            definitions.append("\"d%d\": {\"not\": %s}".formatted(link, next));
        }
        return (ObjectValue) json("{\"$defs\": {%s}, \"$ref\": \"#/$defs/d0\"}".formatted(definitions));
    }

}
