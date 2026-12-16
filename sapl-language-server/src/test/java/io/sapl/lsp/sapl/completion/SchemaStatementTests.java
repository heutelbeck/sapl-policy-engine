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
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.lsp.configuration.LSPConfiguration;
import io.sapl.lsp.sapl.TestParsing;
import lombok.val;

/**
 * Tests for schema statements on authorization subscription elements.
 * These tests verify that schema statements at document level properly
 * provide schema expansions for subject, action, resource, environment.
 */
@DisplayName("Schema statements of subscription elements")
class SchemaStatementTests {

    static Stream<Arguments> documentsWithSchemaStatements() {
        return Stream.of(arguments("schema of the subject", """
                subject schema { "type": "object", "properties": { "userId": {} } }
                policy "test" permit where subject""", List.of("subject", "subject.userId")),
                arguments("schema of the action", """
                        action schema { "type": "object", "properties": { "verb": {} } }
                        policy "test" permit where action""", List.of("action", "action.verb")),
                arguments("schema of the resource", """
                        resource schema { "type": "object", "properties": { "path": {} } }
                        policy "test" permit where resource""", List.of("resource", "resource.path")),
                arguments("schema of the environment", """
                        environment schema { "type": "object", "properties": { "timestamp": {} } }
                        policy "test" permit where environment""", List.of("environment", "environment.timestamp")),
                arguments("schemas of all subscription elements", """
                        subject schema { "type": "object", "properties": { "userId": {} } }
                        action schema { "type": "object", "properties": { "verb": {} } }
                        resource schema { "type": "object", "properties": { "path": {} } }
                        environment schema { "type": "object", "properties": { "time": {} } }
                        policy "test"
                        permit
                        where
                        """,
                        List.of("subject", "subject.userId", "action", "action.verb", "resource", "resource.path",
                                "environment", "environment.time")),
                arguments("nested properties", """
                        subject schema {
                          "type": "object",
                          "properties": {
                            "profile": {
                              "type": "object",
                              "properties": {
                                "firstName": {},
                                "lastName": {},
                                "email": {}
                              }
                            }
                          }
                        }
                        policy "test"
                        permit
                        """,
                        List.of("subject", "subject.profile", "subject.profile.firstName", "subject.profile.lastName",
                                "subject.profile.email")),
                arguments("array property provides array notation", """
                        subject schema {
                          "type": "object",
                          "properties": {
                            "roles": {
                              "type": "array",
                              "items": { "type": "string" }
                            }
                          }
                        }
                        policy "test"
                        permit
                        """, List.of("subject", "subject.roles", "subject.roles[]")),
                arguments("allOf combination merges all properties", """
                        subject schema {
                          "allOf": [
                            { "type": "object", "properties": { "id": {} } },
                            { "type": "object", "properties": { "name": {} } }
                          ]
                        }
                        policy "test"
                        permit
                        """, List.of("subject", "subject.id", "subject.name")),
                arguments("anyOf combination offers all properties",
                        """
                                subject schema {
                                  "anyOf": [
                                    { "type": "object", "required": ["kind"], "properties": { "kind": { "const": "mail" }, "email": {} } },
                                    { "type": "object", "required": ["kind"], "properties": { "kind": { "const": "call" }, "phone": {} } }
                                  ]
                                }
                                policy "test"
                                permit
                                """,
                        List.of("subject", "subject.kind", "subject.email", "subject.phone")),
                arguments("internal reference is resolved", """
                        subject schema {
                          "type": "object",
                          "properties": {
                            "address": { "$ref": "#/$defs/address" }
                          },
                          "$defs": {
                            "address": {
                              "type": "object",
                              "properties": {
                                "street": {},
                                "city": {},
                                "zip": {}
                              }
                            }
                          }
                        }
                        policy "test"
                        permit
                        """,
                        List.of("subject", "subject.address", "subject.address.street", "subject.address.city",
                                "subject.address.zip")),
                arguments("property name with a space is quoted", """
                        subject schema {
                          "type": "object",
                          "properties": {
                            "first name": {}
                          }
                        }
                        policy "test"
                        permit
                        """, List.of("subject", "subject.'first name'")),
                arguments("recursive schema expands to a limited depth", """
                        subject schema {
                          "type": "object",
                          "properties": {
                            "name": {},
                            "children": {
                              "type": "array",
                              "items": { "$ref": "#" }
                            }
                          }
                        }
                        policy "test"
                        permit
                        """, List.of("subject", "subject.name", "subject.children", "subject.children[]",
                        "subject.children[].name", "subject.children[].children")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentsWithSchemaStatements")
    @DisplayName("A schema statement offers the paths of its schema as expansions of its element")
    void whenDocumentHasSchemaStatementThenExpansionsOffered(String description, String document,
            List<String> expectedProposals) {
        assertThat(proposalsAtEndOf(document, LSPConfiguration.minimal(), false)).containsAll(expectedProposals);
    }

    @Test
    @DisplayName("A schema statement that names a PDP variable offers the paths of the schema the variable holds")
    void whenSchemaStatementReferencesVariableThenSchemaResolved() {
        val config = configurationWith(Map.of("personSchema", json("""
                {
                  "type": "object",
                  "properties": {
                    "name": {},
                    "role": {}
                  }
                }
                """)));
        assertThat(proposalsAtEndOf("""
                subject schema personSchema
                policy "test"
                permit
                """, config, false)).contains("subject", "subject.name", "subject.role");
    }

    @Test
    @DisplayName("Without schema statements only the subscription elements are offered")
    void whenNoSchemaStatementThenOnlyBaseVariablesOffered() {
        assertThat(proposalsAtEndOf("""
                policy "test"
                permit
                """, LSPConfiguration.minimal(), false)).contains("subject", "action", "resource", "environment")
                .noneMatch(proposal -> proposal.contains("."));
    }

    @Test
    @DisplayName("Within a schema expression only the PDP variables are offered")
    void whenInSchemaContextThenOnlyEnvironmentVariablesOffered() {
        val config = configurationWith(Map.of("personSchema", Value.of("{}")));
        assertThat(proposalsAtEndOf("""
                subject schema
                """, config, true)).contains("personSchema").doesNotContain("subject", "action", "resource",
                "environment");
    }

    private static List<String> proposalsAtEndOf(String document, LSPConfiguration config, boolean inSchemaContext) {
        return VariablesProposalsGenerator.variableProposalsForContext(TestParsing.parseSilently(document),
                document.length(), config, inSchemaContext);
    }

    private static LSPConfiguration configurationWith(Map<String, Value> variables) {
        val minimal = LSPConfiguration.minimal();
        return new LSPConfiguration("", minimal.documentationBundle(), variables, minimal.functionBroker());
    }

}
