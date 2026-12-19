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

import org.antlr.v4.runtime.Token;

/**
 * A semantic validation error in a SAPL or SAPLtest document.
 *
 * @param code the kebab-case problem code
 * @param start the inclusive start in one-based lines and input stream columns
 * @param end the exclusive end in the same units as {@link SourcePosition}
 * @param message the explanation for the author
 */
public record ValidationError(String code, SourcePosition start, SourcePosition end, String message)
        implements DocumentError {

    static final String ERROR_AT_POSITION = "line %s:%s %s";

    /**
     * @param problem the problem with its explanation
     * @param token the token to mark
     * @return the error marking the whole token
     */
    public static ValidationError fromToken(Problem problem, Token token) {
        return fromTokens(problem, token, token);
    }

    static ValidationError fromTokens(Problem problem, Token first, Token last) {
        return new ValidationError(problem.code(), SourcePosition.startOf(first), SourcePosition.endOf(last),
                problem.message());
    }

    @Override
    public String toString() {
        return ERROR_AT_POSITION.formatted(start.line(), start.column(), message);
    }

}
