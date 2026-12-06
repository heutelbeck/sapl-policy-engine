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
package io.sapl.lsp.sapl;

import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.sapl.compiler.document.DocumentCompiler;

class SAPLParsedDocumentTests {

    @Test
    void whenValidPolicy_thenParsesWithoutErrors() {
        var content = """
                policy "test"
                permit
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getParseTree()).isNotNull();
        assertThat(document.getTokens()).isNotEmpty();
    }

    @Test
    void whenSyntaxError_thenCapturesParseError() {
        var content = """
                policy
                permit
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    void whenLazyOperatorInCondition_thenParsesSuccessfully() {
        // The eager and the lazy forms of AND and OR are treated identically. There is no validation error.
        // Note: Standalone policies don't have target expressions in the new grammar
        var content = """
                policy "test"
                permit
                  subject == "admin" || action == "read";
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    void whenPolicySet_thenParsesSuccessfully() {
        // Note: Policy body statements require trailing semicolons
        var content = """
                set "test policies"
                first or abstain

                policy "policy 1"
                permit
                  subject == "admin";

                policy "policy 2"
                deny
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getParseTree()).isNotNull();
    }

    @Test
    void whenPolicyWithBody_thenParsesSuccessfully() {
        // Note: Standalone policies don't have target expressions in the new grammar
        // Policy body statements require trailing semicolons
        var content = """
                policy "complex policy"
                permit
                  action == "read";
                  var user = subject.name;
                  user == "admin";
                obligation "log access"
                advice "consider caching"
                transform { "allowed": true }
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    void whenAttributeInSchemaExpression_thenCapturesValidationError() {
        // Attributes are not allowed in schema expressions
        var content = """
                subject schema <time.now>
                policy "test"
                permit
                """;

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.getValidationErrors()).first()
                .satisfies(error -> assertThat(error.message()).isEqualTo(ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA));
    }

    @Test
    void whenDocumentExceedsMaxSize_thenReportsErrorAndDoesNotCrash() {
        var content = "a".repeat(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES + 1);

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    void whenTrojanSourceCharacter_thenReportsErrorDiagnostic() {
        var content = "policy \u202E\"test\" permit";

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    void whenDeeplyNestedExpression_thenDoesNotCrash() {
        var depth   = 100_000;
        var content = "policy \"test\" permit " + "(".repeat(depth) + "true" + ")".repeat(depth);

        var document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document).isNotNull();
        assertThat(document.hasErrors()).isTrue();
    }

}
