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

import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_INVALID_IMPORT;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import lombok.val;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.lsp.core.ParsedDocument;

@DisplayName("SAPLDiagnosticsProvider")
class SAPLDiagnosticsProviderTests {

    private final SAPLDiagnosticsProvider provider = new SAPLDiagnosticsProvider();

    @Test
    @DisplayName("a multiline import is marked through its last segment")
    void whenInvalidImportSpansLinesThenRangeEndsAfterName() {
        val document = new SAPLParsedDocument("test.sapl", "import a.\r\n  b.c\npolicy \"p\" permit");

        assertThat(provider.provideDiagnostics(document)).extracting(Diagnostic::getRange)
                .containsExactly(new Range(new Position(0, 7), new Position(1, 5)));
    }

    @Test
    @DisplayName("when a parse error reports empty offending text then the diagnostic spans at least one character so the editor highlights it")
    void whenParseErrorHasEmptyOffendingTextThenDiagnosticIsVisible() {
        val document = new StubParsedDocument(List.of(new ParsedDocument.ParseError(2, 4, "unexpected token", "")),
                List.of());

        val diagnostics = provider.provideDiagnostics(document);

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            val start = diagnostic.getRange().getStart();
            val end   = diagnostic.getRange().getEnd();
            assertThat(start.getLine()).isEqualTo(1);
            assertThat(start.getCharacter()).isEqualTo(4);
            assertThat(end.getCharacter()).isGreaterThan(start.getCharacter());
        });
    }

    @Test
    @DisplayName("when a validation error reports empty offending text then the diagnostic spans at least one character so the editor highlights it")
    void whenValidationErrorHasEmptyOffendingTextThenDiagnosticIsVisible() {
        val document = new StubParsedDocument(List.of(),
                List.of(new ParsedDocument.ValidationError(3, 0, "invalid reference", "")));

        val diagnostics = provider.provideDiagnostics(document);

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            val start = diagnostic.getRange().getStart();
            val end   = diagnostic.getRange().getEnd();
            assertThat(start.getLine()).isEqualTo(2);
            assertThat(end.getCharacter()).isGreaterThan(start.getCharacter());
        });
    }

    @Test
    @DisplayName("when an error reports a multi-character offending symbol then the diagnostic spans exactly that symbol's width")
    void whenOffendingSymbolHasWidthThenDiagnosticSpansThatWidth() {
        val document = new StubParsedDocument(
                List.of(new ParsedDocument.ParseError(1, 7, "unexpected token", "permitt")), List.of());

        val diagnostics = provider.provideDiagnostics(document);

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            val range = diagnostic.getRange();
            assertThat(range.getStart().getCharacter()).isEqualTo(7);
            assertThat(range.getEnd().getCharacter()).isEqualTo(14);
        });
    }

    @Test
    @DisplayName("when an import names more than library and name then the editor marks the imported name")
    void whenImportHasThreeSegmentsThenDiagnosticMarksImportedName() {
        val document = new SAPLParsedDocument("test.sapl", """
                import filter.blacken
                import a.b.c
                policy "p" permit c(1);
                """);

        val diagnostics = provider.provideDiagnostics(document);

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.getMessage().getLeft()).isEqualTo(ERROR_INVALID_IMPORT.formatted("a.b.c"));
            assertThat(diagnostic.getRange().getStart()).satisfies(start -> {
                assertThat(start.getLine()).isEqualTo(1);
                assertThat(start.getCharacter()).isEqualTo(7);
            });
            assertThat(diagnostic.getRange().getEnd().getCharacter()).isEqualTo(12);
        });
    }

    private record StubParsedDocument(
            List<ParsedDocument.ParseError> parseErrors,
            List<ParsedDocument.ValidationError> validationErrors) implements ParsedDocument {

        @Override
        public String getUri() {
            return "stub.sapl";
        }

        @Override
        public String getContent() {
            return "";
        }

        @Override
        public ParseTree getParseTree() {
            return null;
        }

        @Override
        public List<Token> getTokens() {
            return List.of();
        }

        @Override
        public boolean hasErrors() {
            return !parseErrors.isEmpty() || !validationErrors.isEmpty();
        }

        @Override
        public List<ParsedDocument.ParseError> getParseErrors() {
            return parseErrors;
        }

        @Override
        public List<ParsedDocument.ValidationError> getValidationErrors() {
            return validationErrors;
        }
    }

}
