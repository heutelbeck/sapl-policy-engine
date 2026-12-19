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

import static io.sapl.grammar.antlr.validation.SAPLValidator.invalidImport;
import static org.assertj.core.api.Assertions.assertThat;

import lombok.val;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
    @DisplayName("The end of the document has an empty range")
    void whenDocumentIsEmptyThenDiagnosticMarksItsOnlyPosition() {
        val document = new SAPLParsedDocument("test.sapl", "");
        assertThat(provider.provideDiagnostics(document)).extracting(Diagnostic::getRange)
                .containsExactly(new Range(new Position(0, 0), new Position(0, 0)));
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
            assertThat(diagnostic.getMessage().getLeft()).isEqualTo(invalidImport("a.b.c").message());
            assertThat(diagnostic.getRange().getStart()).satisfies(start -> {
                assertThat(start.getLine()).isEqualTo(1);
                assertThat(start.getCharacter()).isEqualTo(7);
            });
            assertThat(diagnostic.getRange().getEnd().getCharacter()).isEqualTo(12);
        });
    }

}
