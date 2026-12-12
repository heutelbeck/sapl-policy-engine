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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("SAPL formatting provider")
class SAPLFormattingProviderTests {

    private final SAPLFormattingProvider provider = new SAPLFormattingProvider();

    @Nested
    @DisplayName("parse error gating")
    class ParseErrorGating {

        @Test
        @DisplayName("returns empty list when document has parse errors")
        void whenDocumentHasParseErrors_thenReturnsEmptyList() {
            var document = new SAPLParsedDocument("test.sapl", "policy permit");

            var edits = provider.provideFormatting(document);

            assertThat(edits).isEmpty();
        }

        @Test
        @DisplayName("returns edits when document is valid")
        void whenDocumentIsValid_thenReturnsEdits() {
            var document = new SAPLParsedDocument("test.sapl", """
                    policy "test"
                    permit
                    """);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1);
        }

    }

    @Nested
    @DisplayName("simple policy formatting")
    class SimplePolicyFormatting {

        @Test
        @DisplayName("formats simple policy with permit")
        void whenSimplePermitPolicy_thenFormatsCorrectly() {
            var document = new SAPLParsedDocument("test.sapl", """
                      policy   "test"
                      permit
                    """);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).isEqualTo("""
                    policy "test"
                    permit
                    """));
        }

        @Test
        @DisplayName("formats policy with body statements")
        void whenPolicyWithBody_thenFormatsCorrectly() {
            var document = new SAPLParsedDocument("test.sapl", """
                    policy "test"
                    permit
                      action == "read" ;
                      subject.role == "admin" ;
                    """);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).isEqualTo("""
                    policy "test"
                    permit
                        action == "read";
                        subject.role == "admin";
                    """));
        }

    }

    @Nested
    @DisplayName("policy set formatting")
    class PolicySetFormatting {

        @Test
        @DisplayName("formats policy set with combining algorithm")
        void whenPolicySet_thenFormatsCorrectly() {
            var document = new SAPLParsedDocument("test.sapl", """
                    set "test" first or abstain

                    policy "p1" permit

                    policy "p2" deny
                    """);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).isEqualTo("""
                    set "test"
                    first or abstain

                    policy "p1"
                    permit

                    policy "p2"
                    deny
                    """));
        }

    }

    @Nested
    @DisplayName("import sorting")
    class ImportSorting {

        @Test
        @DisplayName("sorts imports alphabetically")
        void whenImportsOutOfOrder_thenSortsAlphabetically() {
            var document = new SAPLParsedDocument("test.sapl", """
                    import filter.replace
                    import filter.blacken

                    policy "test" permit
                    """);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).startsWith("""
                    import filter.blacken
                    import filter.replace

                    """));
        }

    }

    @Nested
    @DisplayName("expression formatting")
    class ExpressionFormatting {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("formats an expression")
        void whenExpressionIsFormatted_thenTheTextHoldsTheFormattedExpression(String description, String source,
                String formattedExpression) {
            var document = new SAPLParsedDocument("test.sapl", source);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first()
                    .satisfies(edit -> assertThat(edit.getNewText()).contains(formattedExpression));
        }

        static Stream<Arguments> whenExpressionIsFormatted_thenTheTextHoldsTheFormattedExpression() {
            return Stream.of(arguments("formats binary operators with spaces", """
                    policy "test"
                    permit
                        action=="read";
                    """, "action == \"read\""), arguments("keeps a prefix operator at the start of a subtemplate", """
                    policy "test"
                    permit
                    transform
                        resource.flags::!@
                    """, "resource.flags :: !@"), arguments("formats function calls with spaces after commas", """
                    import filter.blacken

                    policy "test"
                    permit
                    transform
                        resource |- { @.field : blacken(2,0,"\\u2588") }
                    """, "blacken(2, 0, \"\\u2588\")"));
        }

    }

    @Nested
    @DisplayName("idempotency")
    class Idempotency {

        @Test
        @DisplayName("formatting formatted policy is idempotent")
        void whenFormattingAlreadyFormatted_thenUnchanged() throws IOException {
            var formatted = Files
                    .readString(Path.of("src/test/resources/testfiles/formatting/formatted-policy-set.sapl"))
                    .replace("\r\n", "\n");
            var document  = new SAPLParsedDocument("test.sapl", formatted);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).isEqualTo(formatted));
        }

        @Test
        @DisplayName("formatting unformatted produces expected output")
        void whenFormattingUnformatted_thenMatchesExpected() throws IOException {
            var unformatted = Files
                    .readString(Path.of("src/test/resources/testfiles/formatting/unformatted-policy-set.sapl"))
                    .replace("\r\n", "\n");
            var expected    = Files
                    .readString(Path.of("src/test/resources/testfiles/formatting/formatted-policy-set.sapl"))
                    .replace("\r\n", "\n");
            var document    = new SAPLParsedDocument("test.sapl", unformatted);

            var edits = provider.provideFormatting(document);

            assertThat(edits).hasSize(1).first().satisfies(edit -> assertThat(edit.getNewText()).isEqualTo(expected));
        }

    }

}
