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

import java.util.Optional;

import org.antlr.v4.runtime.Token;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * The escape sequences of a text or of a name in backticks that denote no
 * text.
 * <p>
 * An escape can denote a bidirectional control character without the character
 * appearing in the document, which gets it past a check on the text of the
 * document. An escape can also denote one half of a surrogate pair, which is no
 * character without the other half.
 */
@UtilityClass
public class StringEscapes {

    private static final char EMBEDDING_RANGE_START = '\u202A';
    private static final char EMBEDDING_RANGE_END   = '\u202E';
    private static final char ISOLATE_RANGE_START   = '\u2066';
    private static final char ISOLATE_RANGE_END     = '\u2069';

    private static final int CHARACTER_LENGTH      = 1;
    private static final int ESCAPE_LENGTH         = 2;
    private static final int HEXADECIMAL           = 16;
    private static final int NONE                  = -1;
    private static final int UNICODE_ESCAPE_LENGTH = 6;

    /**
     * @param literal a text or a name in backticks, as the lexer accepted it
     * @return the error for the first escape that denotes no text, if there is one
     */
    public static Optional<ValidationError> problemOf(Token literal) {
        val text = literal.getText();
        // Where the escape of the first half of a surrogate pair stands, as long as
        // the second half has not followed it.
        var firstHalf = NONE;
        var position  = 0;
        while (position < text.length()) {
            val length       = lengthOfWrittenAt(text, position);
            val codeUnit     = length == UNICODE_ESCAPE_LENGTH ? codeUnitAt(text, position) : NONE;
            val isSecondHalf = codeUnit != NONE && Character.isLowSurrogate((char) codeUnit);
            if (firstHalf != NONE) {
                if (!isSecondHalf) {
                    // Whatever else follows the first half leaves it alone.
                    return Optional.of(error(SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE, literal, firstHalf));
                }
                firstHalf = NONE;
            } else if (isSecondHalf) {
                return Optional.of(error(SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE, literal, position));
            } else if (codeUnit != NONE && Character.isHighSurrogate((char) codeUnit)) {
                firstHalf = position;
            } else if (codeUnit != NONE && isBidirectionalControl((char) codeUnit)) {
                return Optional.of(error(SAPLValidator.ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, literal, position));
            }
            position += length;
        }
        if (firstHalf == NONE) {
            return Optional.empty();
        }
        return Optional.of(error(SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE, literal, firstHalf));
    }

    private static int lengthOfWrittenAt(String text, int position) {
        if (text.charAt(position) != '\\' || position + 1 >= text.length()) {
            return CHARACTER_LENGTH;
        }
        if (text.charAt(position + 1) != 'u' || position + UNICODE_ESCAPE_LENGTH > text.length()) {
            return ESCAPE_LENGTH;
        }
        for (var digit = position + ESCAPE_LENGTH; digit < position + UNICODE_ESCAPE_LENGTH; digit++) {
            if (Character.digit(text.charAt(digit), HEXADECIMAL) < 0) {
                return ESCAPE_LENGTH;
            }
        }
        return UNICODE_ESCAPE_LENGTH;
    }

    private static int codeUnitAt(String text, int position) {
        return Integer.parseInt(text, position + ESCAPE_LENGTH, position + UNICODE_ESCAPE_LENGTH, HEXADECIMAL);
    }

    private static boolean isBidirectionalControl(char codeUnit) {
        return (codeUnit >= EMBEDDING_RANGE_START && codeUnit <= EMBEDDING_RANGE_END)
                || (codeUnit >= ISOLATE_RANGE_START && codeUnit <= ISOLATE_RANGE_END);
    }

    private static ValidationError error(String message, Token literal, int position) {
        val text        = literal.getText();
        val escape      = text.substring(position, position + UNICODE_ESCAPE_LENGTH);
        val inCodeUnits = text.length() == literal.getStopIndex() - literal.getStartIndex() + 1;
        val at          = positionOf(text, position, inCodeUnits, literal.getLine(),
                literal.getCharPositionInLine() + 1);
        return new ValidationError(message.formatted(escape), at.line(), at.column(), escape);
    }

    record Position(int offset, int line, int column) {}

    // The editor reads UTF-16 code units, the compiler and test runner read code points.
    static Position positionOf(String text, int offset, boolean inCodeUnits, int line, int column) {
        var indexes = 0;
        for (var index = 0; index < offset; indexes++) {
            val character = text.charAt(index);
            if (character == '\n' || character == '\r' && text.charAt(index + 1) != '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
            index += inCodeUnits ? 1 : Character.charCount(text.codePointAt(index));
        }
        return new Position(indexes, line, column);
    }

}
