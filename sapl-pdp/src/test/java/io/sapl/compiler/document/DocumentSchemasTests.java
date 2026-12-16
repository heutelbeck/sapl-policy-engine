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
package io.sapl.compiler.document;

import static io.sapl.util.SaplTesting.compilationContext;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.compiler.expressions.SaplCompilerException;
import lombok.val;

/**
 * Every schema of a document is a schema of the SAPL profile of JSON Schema,
 * whether it is enforced, only declared for the editors, or attached to a
 * variable definition. A document with any other schema is refused when it is
 * loaded, so that a mistake in a schema shows when the document is written and
 * not as missing proposals in the editor.
 */
@DisplayName("Schemas of a document")
class DocumentSchemasTests {

    private static final String OUTSIDE_PROFILE = """
            {"type": 5}""";

    private static final String OF_PROFILE = """
            {"type": "object", "properties": {"name": {"type": "string"}}}""";

    private static final String POLICY_WITH_HEADER = "%s policy \"p\" permit";

    private static final String POLICY_WITH_BODY = "policy \"p\" permit %s";

    private static final String POLICY_SET_WITH_HEADER = "%s set \"s\" priority permit or abstain errors propagate policy \"p\" permit";

    private static final String POLICY_SET_WITH_VARIABLE = "set \"s\" priority permit or abstain errors propagate %s policy \"p\" permit";

    static Stream<Arguments> documentsWithSchemaOutsideProfile() {
        return Stream.of(
                arguments("a schema of a policy that is not enforced",
                        POLICY_WITH_HEADER.formatted("subject schema " + OUTSIDE_PROFILE)),
                arguments("a schema of a policy set that is not enforced",
                        POLICY_SET_WITH_HEADER.formatted("subject schema " + OUTSIDE_PROFILE)),
                arguments("a schema of a variable in a policy",
                        POLICY_WITH_BODY.formatted("var x = 1 schema " + OUTSIDE_PROFILE + ";")),
                arguments("the second schema of a variable in a policy",
                        POLICY_WITH_BODY.formatted("var x = 1 schema " + OF_PROFILE + ", " + OUTSIDE_PROFILE + ";")),
                arguments("a schema of a variable in a policy set",
                        POLICY_SET_WITH_VARIABLE.formatted("var x = 1 schema " + OUTSIDE_PROFILE + ";")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentsWithSchemaOutsideProfile")
    @DisplayName("A document with a schema outside the profile is refused when it is loaded")
    void refusesDocumentWithSchemaOutsideProfile(String description, String document) {
        val context = compilationContext();
        assertThatThrownBy(() -> DocumentCompiler.compileDocument(document, context))
                .isInstanceOf(SaplCompilerException.class);
    }

    static Stream<Arguments> documentsWithSchemaReadingSubscription() {
        return Stream.of(
                arguments("a schema of a policy that is not enforced",
                        POLICY_WITH_HEADER.formatted("subject schema resource")),
                arguments("a schema of a variable in a policy",
                        POLICY_WITH_BODY.formatted("var x = 1 schema subject;")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentsWithSchemaReadingSubscription")
    @DisplayName("A document with a schema that reads the subscription is refused when it is loaded")
    void refusesDocumentWithSchemaReadingSubscription(String description, String document) {
        val context = compilationContext();
        assertThatThrownBy(() -> DocumentCompiler.compileDocument(document, context))
                .isInstanceOf(SaplCompilerException.class);
    }

    static Stream<Arguments> documentsWithSchemasOfProfile() {
        return Stream.of(
                arguments("a schema of a policy that is not enforced",
                        POLICY_WITH_HEADER.formatted("subject schema " + OF_PROFILE)),
                arguments("a schema of a policy set that is not enforced",
                        POLICY_SET_WITH_HEADER.formatted("subject schema " + OF_PROFILE)),
                arguments("schemas of a variable in a policy",
                        POLICY_WITH_BODY.formatted("var x = 1 schema " + OF_PROFILE + ", {\"type\": \"number\"};")),
                arguments("a schema of a variable in a policy set",
                        POLICY_SET_WITH_VARIABLE.formatted("var x = 1 schema " + OF_PROFILE + ";")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentsWithSchemasOfProfile")
    @DisplayName("A document whose schemas are all of the profile is loaded")
    void loadsDocumentWithSchemasOfProfile(String description, String document) {
        assertThatCode(() -> DocumentCompiler.compileDocument(document, compilationContext()))
                .doesNotThrowAnyException();
    }
}
