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

import static io.sapl.grammar.antlr.validation.SourcePosition.endOf;
import static io.sapl.grammar.antlr.validation.SourcePosition.startOf;
import static io.sapl.grammar.antlr.validation.SyntaxError.at;
import static io.sapl.grammar.antlr.validation.SyntaxError.documentWide;
import static java.lang.Math.max;
import static java.util.Optional.empty;
import static java.util.Optional.of;

import java.util.List;
import java.util.Optional;

import org.antlr.v4.runtime.Token;

import lombok.experimental.UtilityClass;
import lombok.val;

/** Checks bracket depth before a recursive parser reads the document. */
@UtilityClass
public class NestingGuard {

    /** Maximum bracket depth in SAPL and SAPLtest. */
    public static final int MAX_NESTING_DEPTH = 32;

    static final String ERROR_NESTING_TOO_DEEP = "Nesting too deep. At most %s levels of parentheses, brackets and braces are allowed.";

    private static final Problem NESTING_TOO_DEEP = new Problem("nesting-too-deep",
            ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH));

    /**
     * @param tokens all tokens in source order
     * @return the error at the first opening bracket beyond the limit, if any
     */
    public static Optional<SyntaxError> check(List<Token> tokens) {
        var depth = 0;
        for (val token : tokens) {
            if (token.getChannel() != Token.DEFAULT_CHANNEL || token.getStartIndex() != token.getStopIndex()) {
                continue;
            }
            depth = switch (token.getText()) {
            case "(", "[", "{" -> depth + 1;
            case ")", "]", "}" -> max(0, depth - 1);
            default            -> depth;
            };
            if (depth > MAX_NESTING_DEPTH) {
                return of(at(NESTING_TOO_DEEP, startOf(token), endOf(token)));
            }
        }
        return empty();
    }

    /**
     * @return a document-wide error at the start when recursion exhausts the stack
     * without an identifiable opening bracket
     */
    public static SyntaxError overflow() {
        return documentWide(NESTING_TOO_DEEP.code(), SourcePosition.START, NESTING_TOO_DEEP.message());
    }

}
