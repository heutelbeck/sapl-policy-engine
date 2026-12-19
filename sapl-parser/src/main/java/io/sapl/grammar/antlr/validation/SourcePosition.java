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

import lombok.val;

/**
 * A position between characters in a document. CR, LF and CRLF each end one line.
 *
 * @param line the one-based line
 * @param column the one-based column in input stream units, Unicode code points
 * for the compiler and test runner, UTF-16 code units for the language server
 */
public record SourcePosition(int line, int column) {

    /** The position before the first character. */
    public static final SourcePosition START = new SourcePosition(1, 1);

    /**
     * @param token a token in the document
     * @return the position of its first character
     */
    public static SourcePosition startOf(Token token) {
        return new SourcePosition(token.getLine(), token.getCharPositionInLine() + 1);
    }

    /**
     * @param token a token in the document
     * @return the position immediately after the token
     */
    public static SourcePosition endOf(Token token) {
        val text      = DocumentTokens.textOf(token);
        val codeUnits = text.length() == token.getStopIndex() - token.getStartIndex() + 1;
        return startOf(token).after(text, text.length(), codeUnits);
    }

    /**
     * @param document the complete document
     * @param codeUnits true for UTF-16 columns, false for Unicode code points
     * @return the position after the last character of the document
     */
    public static SourcePosition endOf(String document, boolean codeUnits) {
        return START.after(document, document.length(), codeUnits);
    }

    SourcePosition after(String text, int length, boolean codeUnits) {
        var nextLine   = line;
        var nextColumn = column;
        for (var index = 0; index < length; index++) {
            val character = text.charAt(index);
            if (character == '\r' || character == '\n') {
                if (character == '\r' && index + 1 < length && text.charAt(index + 1) == '\n') {
                    index++;
                }
                nextLine++;
                nextColumn = 1;
            } else {
                if (!codeUnits && Character.isSupplementaryCodePoint(text.codePointAt(index))) {
                    index++;
                }
                nextColumn++;
            }
        }
        return new SourcePosition(nextLine, nextColumn);
    }
}
