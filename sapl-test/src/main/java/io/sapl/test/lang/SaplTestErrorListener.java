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

import io.sapl.test.TestFailure.SyntaxDiagnostic;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.util.ArrayList;
import java.util.List;

/**
 * ANTLR error listener that collects syntax errors during parsing.
 */
class SaplTestErrorListener extends BaseErrorListener {

    static final String ERROR_SYNTAX = "%s at line %d:%d";

    private final List<SyntaxDiagnostic> errors = new ArrayList<>();

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
            String message, RecognitionException exception) {
        // ANTLR counts the characters of a line from 0.
        errors.add(new SyntaxDiagnostic(message, line, charPositionInLine + 1));
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public List<String> getErrors() {
        return errors.stream().map(error -> ERROR_SYNTAX.formatted(error.message(), error.line(), error.column()))
                .toList();
    }

    public List<SyntaxDiagnostic> getDiagnostics() {
        return List.copyOf(errors);
    }

}
