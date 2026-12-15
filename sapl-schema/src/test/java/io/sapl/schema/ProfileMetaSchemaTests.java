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

import static io.sapl.schema.SchemaTestSupport.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("The meta-schema of the profile")
class ProfileMetaSchemaTests {
    @Test
    @DisplayName("An editor finds the meta-schema at its documented place on the class path")
    void shipsMetaSchemaAtDocumentedPath() {
        assertThat(Schema.class.getResource("/io/sapl/schema/profile/5.0.0/sapl-schema-profile.schema.json"))
                .isNotNull();
    }

    @Test
    @DisplayName("The meta-schema is a schema of JSON Schema 2020-12 with its documented ID")
    void isSchemaOfDialect() {
        val document = ProfileMetaSchema.document();
        assertThat(List.of(document.get("$id").asString(), document.get("$schema").asString()))
                .containsExactly(ProfileMetaSchema.ID, ProfileMetaSchema.DIALECT)
                .satisfies(ignored -> assertThat(ProfileMetaSchema.isValidUnderDialect()).isTrue());
    }

    @ParameterizedTest(name = "{0} needs the type {1}")
    @DisplayName("A keyword for one kind of value needs its type name, alone or in an array of type names")
    @CsvSource({ "properties,object,{}", "additionalProperties,object,true", "required,object,[]",
            "minProperties,object,0", "maxProperties,object,0", "items,array,false", "prefixItems,array,[{}]",
            "minItems,array,0", "maxItems,array,0", "minLength,string,0", "maxLength,string,0", "pattern,string,\"x\"",
            "format,string,\"date-time\"", "minimum,number,-1", "maximum,number,2", "exclusiveMinimum,integer,1",
            "exclusiveMaximum,integer,2", "multipleOf,integer,0.5" })
    void requiresMatchingType(String keyword, String typeName, String keywordValue) {
        val keywordWithValue   = "'%s':%s".formatted(keyword, keywordValue);
        val singleTypeSchema   = json("{'type':'%s',%s}".formatted(typeName, keywordWithValue));
        val typeArraySchema    = json("{'type':['null','%s'],%s}".formatted(typeName, keywordWithValue));
        val schemaWithoutType  = json("{%s}".formatted(keywordWithValue));
        val schemaOfOtherTypes = json("{'type':['null','boolean'],%s}".formatted(keywordWithValue));
        assertThat(List.of(singleTypeSchema, typeArraySchema, schemaWithoutType, schemaOfOtherTypes))
                .extracting(ProfileMetaSchema::matches).containsExactly(true, true, false, false);
    }

    static Stream<Arguments> referenceTexts() {
        return Stream.concat(
                Stream.of("#", "#/$defs/", "#/$defs/a~1b~0c", "#/$defs/%7E1", "#/$defs/a%20b", "sapl:variable:customer",
                        "sapl:variable:customer#/$defs/address").map(referenceText -> arguments(referenceText, true)),
                Stream.of("sapl:variable:a?b", "sapl:variable:a:b", "sapl:variable:a#/$defs/a/b", "sapl:variable:a b",
                        "#/$defs/a%2Fb", "#/$defs/%", "#/$defs/x#", "#/$defs/a\n", "#/$defs/~", "#/$defs/a%7e2",
                        "#/$defs/\\", "https://example.com/#/$defs/a")
                        .map(referenceText -> arguments(referenceText, false)));
    }

    @MethodSource("referenceTexts")
    @ParameterizedTest(name = "{0} matches = {1}")
    @DisplayName("A reference names the root or one definition, of the schema or of a variable schema")
    void checksReferenceSyntax(String referenceText, boolean isSupported) {
        val schema = Value.ofObject(Map.of("$ref", Value.of(referenceText)));
        assertThat(ProfileMetaSchema.matches(schema)).isEqualTo(isSupported);
    }

    @ParameterizedTest(name = "A schema in {0}")
    @DisplayName("Every place of a schema allows only the keywords of the profile and no schema ID below the root")
    @ValueSource(strings = { "{'$defs':{'x':%s}}", "{'type':'object','properties':{'x':%s}}",
            "{'type':'object','additionalProperties':%s}", "{'type':'array','items':%s}",
            "{'type':'array','prefixItems':[%s]}", "{'oneOf':[%s]}", "{'anyOf':[%s]}", "{'allOf':[%s]}" })
    void checksSchemaAtEveryPlace(String schemaAround) {
        val schemas = Stream.of("{'$id':'a'}", "{'typo':1}", "{'minLength':1}", "false")
                .map(schemaInside -> json(schemaAround.formatted(schemaInside)));
        assertThat(schemas).extracting(ProfileMetaSchema::matches).containsExactly(false, false, false, true);
    }
}
