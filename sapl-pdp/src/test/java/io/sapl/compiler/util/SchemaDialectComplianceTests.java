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

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.compiler.util.SchemaDialectCompliance.ERROR_INVALID_SCHEMA;
import static io.sapl.compiler.util.SchemaDialectCompliance.problemOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SchemaDialectCompliance")
class SchemaDialectComplianceTests {

    private static final String DIALECT = "urn:ward:dialect";
    private static final String NAME    = "urn:ward:staff";

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
            LinearRegularExpressionFactory::applyTo);

    private static Schema schema(String written) {
        return REGISTRY.getSchema(SchemaLocation.of(NAME), ValueJsonMarshaller.toJsonNode(json(written)));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that does not comply with the meta-schema of its dialect is described by its name, the dialect and the place")
    void whenSchemaDoesNotComplyThenProblemNamesSchemaDialectAndPlace(String description, String written,
            SpecificationVersion dialect, String place) {
        val schema = schema(written);
        assertThat(problemOf(REGISTRY, schema, NAME))
                .contains(ERROR_INVALID_SCHEMA.formatted(NAME, dialect.getDialectId(), place));
    }

    static Stream<Arguments> whenSchemaDoesNotComplyThenProblemNamesSchemaDialectAndPlace() {
        val mistakes = Stream.of(arguments("a type that is no text", """
                {"type": 5}
                """, SpecificationVersion.DRAFT_2020_12, "/type"),
                arguments("required properties that are no array", """
                        {"required": "staffId"}
                        """, SpecificationVersion.DRAFT_2020_12, "/required"),
                arguments("a mistake in the schema of a property", """
                        {"properties": {"staffId": {"type": "nope"}}}
                        """, SpecificationVersion.DRAFT_2020_12, "/properties/staffId/type"),
                arguments("a length with a fraction under draft 4", """
                        {"$schema": "%s", "minLength": 1.5}
                        """.formatted(SpecificationVersion.DRAFT_4.getDialectId()), SpecificationVersion.DRAFT_4,
                        "/minLength"));
        val dialects = Arrays.stream(SpecificationVersion.values())
                .map(dialect -> arguments("a mistake under the declared dialect " + dialect, """
                        {"$schema": "%s", "type": 5}
                        """.formatted(dialect.getDialectId()), dialect, "/type"));
        return Stream.concat(mistakes, dialects);
    }

    @EnumSource(SpecificationVersion.class)
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that complies with the meta-schema of the dialect it declares has no problem")
    void whenSchemaCompliesThenNoProblem(SpecificationVersion dialect) {
        val schema = schema("""
                {"$schema": "%s", "type": "string", "minLength": 1, "pattern": "^n-"}
                """.formatted(dialect.getDialectId()));
        assertThat(problemOf(REGISTRY, schema, NAME)).isEmpty();
    }

    @Test
    @DisplayName("a number of a draft 4 schema counts as it is written, also beyond the range of a double")
    void whenDraft4SchemaHoldsNumberBeyondTheRangeOfDoubleThenNoProblem() {
        val schema = schema("""
                {"$schema": "%s", "maximum": 1E400}
                """.formatted(SpecificationVersion.DRAFT_4.getDialectId()));
        assertThat(problemOf(REGISTRY, schema, NAME)).isEmpty();
    }

    @Test
    @DisplayName("a schema the meta-schema cannot be applied to fails as a schema, not as a failure of the JSON library")
    void whenMetaSchemaCannotBeAppliedThenSchemaException() {
        val schema = schema("""
                {"maxLength": 9223372036854775808}
                """);
        assertThatThrownBy(() -> problemOf(REGISTRY, schema, NAME)).isInstanceOf(SchemaException.class);
    }

    @Test
    @DisplayName("a schema of a dialect that is none of JSON Schema is held against the meta-schema its registry holds")
    void whenDialectIsNoneOfJsonSchemaThenMetaSchemaOfRegistryDecides() {
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12, builder -> {
                         builder.schemas(Map.of(DIALECT, """
                                 {
                                   "$id": "%s",
                                   "$schema": "%s",
                                   "$vocabulary": {
                                     "https://json-schema.org/draft/2020-12/vocab/core": true,
                                     "https://json-schema.org/draft/2020-12/vocab/validation": true
                                   },
                                   "properties": {"type": {"const": "string"}}
                                 }
                                 """.formatted(DIALECT, SpecificationVersion.DRAFT_2020_12.getDialectId())));
                         LinearRegularExpressionFactory.applyTo(builder);
                     });
        val accepted = registry.getSchema(SchemaLocation.of(NAME), ValueJsonMarshaller.toJsonNode(json("""
                {"$schema": "%s", "type": "string"}
                """.formatted(DIALECT))));
        val refused  = registry.getSchema(SchemaLocation.of(NAME), ValueJsonMarshaller.toJsonNode(json("""
                {"$schema": "%s", "type": "number"}
                """.formatted(DIALECT))));
        assertThat(List.of(problemOf(registry, accepted, NAME), problemOf(registry, refused, NAME)))
                .containsExactly(Optional.empty(), Optional.of(ERROR_INVALID_SCHEMA.formatted(NAME, DIALECT, "/type")));
    }
}
