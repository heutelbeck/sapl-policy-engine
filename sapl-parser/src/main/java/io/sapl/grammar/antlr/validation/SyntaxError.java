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
package io.sapl.grammar.antlr.validation;

/**
 * A syntax error in a SAPL or SAPLtest document.
 *
 * @param code the kebab-case problem code
 * @param start the inclusive start in one-based lines and input stream columns
 * @param end the exclusive end in the same units as {@link SourcePosition}
 * @param message the explanation for the author
 */
public record SyntaxError(String code, SourcePosition start, SourcePosition end, String message)
        implements DocumentError {

    static final String ERROR_SYNTAX = "Syntax error at line %s, column %s: %s";

    static SyntaxError at(Problem problem, SourcePosition start, SourcePosition end) {
        return new SyntaxError(problem.code(), start, end, problem.message());
    }

    @Override
    public String toString() {
        return switch (code) {
        case "document-too-large", "nesting-too-deep" -> message;
        default                                       -> ERROR_SYNTAX.formatted(start.line(), start.column(), message);
        };
    }

}
