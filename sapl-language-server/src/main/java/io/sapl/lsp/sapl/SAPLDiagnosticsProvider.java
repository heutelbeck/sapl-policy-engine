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

import static io.sapl.lsp.core.DocumentLines.endOf;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import io.sapl.lsp.core.ParsedDocument;
import lombok.val;

/**
 * Provides LSP diagnostics for SAPL documents based on parse and validation
 * errors.
 */
public class SAPLDiagnosticsProvider {

    private static final String SOURCE = "sapl";

    /**
     * Provides diagnostics for a parsed document.
     *
     * @param document the parsed document
     * @return list of diagnostics
     */
    public List<Diagnostic> provideDiagnostics(ParsedDocument document) {
        val diagnostics = new ArrayList<Diagnostic>();

        // Convert parse errors to diagnostics
        document.getParseErrors().stream().map(error -> createDiagnostic(error.line(), error.charPositionInLine(),
                error.message(), error.offendingSymbol(), DiagnosticSeverity.Error)).forEach(diagnostics::add);

        // Convert validation errors to diagnostics
        document.getValidationErrors().stream().map(error -> createDiagnostic(error.line(), error.charPositionInLine(),
                error.message(), error.offendingText(), DiagnosticSeverity.Error)).forEach(diagnostics::add);

        return diagnostics;
    }

    /**
     * Creates a diagnostic from error information.
     *
     * @param line the line number (1-based from ANTLR)
     * @param charPositionInLine the character position in line (0-based)
     * @param message the error message
     * @param offendingSymbol the offending symbol text
     * @param severity the diagnostic severity
     * @return the diagnostic
     */
    private Diagnostic createDiagnostic(int line, int charPositionInLine, String message, String offendingSymbol,
            DiagnosticSeverity severity) {
        val start = new Position(line - 1, charPositionInLine);
        val text  = offendingSymbol == null || offendingSymbol.isEmpty() ? " " : offendingSymbol;
        return new Diagnostic(new Range(start, endOf(start, text)), message, severity, SOURCE);
    }

}
