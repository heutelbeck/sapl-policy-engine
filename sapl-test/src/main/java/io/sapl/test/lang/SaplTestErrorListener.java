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
package io.sapl.test.lang;

import java.util.List;

import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.test.TestFailure.SyntaxDiagnostic;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.validation.SAPLTestSyntax;

/**
 * Collects the syntax errors of a SAPLtest document while it is lexed and
 * parsed, each in plain words.
 */
class SaplTestErrorListener {

    static final String ERROR_SYNTAX = "%s at line %s:%s";

    private final SyntaxErrorReporter reporter;

    private SaplTestErrorListener(SyntaxErrorReporter reporter) {
        this.reporter = reporter;
    }

    /**
     * Attaches to the lexer and the parser of a document, before its tokens are
     * read.
     */
    static SaplTestErrorListener attachTo(SAPLTestLexer lexer, SAPLTestParser parser) {
        return new SaplTestErrorListener(SAPLTestSyntax.attachTo(lexer, parser));
    }

    boolean hasErrors() {
        return !reporter.syntaxErrors().isEmpty();
    }

    List<String> getErrors() {
        return getDiagnostics().stream()
                .map(error -> ERROR_SYNTAX.formatted(error.message(), error.line(), error.column())).toList();
    }

    List<SyntaxDiagnostic> getDiagnostics() {
        return reporter.syntaxErrors().stream()
                .map(error -> new SyntaxDiagnostic(error.message(), error.start().line(), error.start().column()))
                .toList();
    }

}
