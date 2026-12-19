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

import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.misc.Interval;

import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Tells what is wrong where the lexer finds no token. The text from the start
 * of the failed token to the character the lexer stumbled over tells it.
 */
@UtilityClass
class LexerErrors {

    private static final String COMMENT_START                = "/*";
    private static final String ESCAPED_CHARACTERS           = "\"'\\/bfnrt";
    private static final String ESCAPED_CHARACTERS_IN_A_NAME = "`\"'\\/bfnrt";
    private static final String PLACEHOLDER_CONTENT          = "text";
    private static final int    UNICODE_ESCAPE_DIGITS        = 4;

    /**
     * The error where the lexer found no token.
     *
     * @param input the characters of the document
     * @param start the offset where the failed token starts
     * @param failedAt the offset of the character the lexer stumbled over
     * @param line the line of the start (1-based)
     * @param charPositionInLine the position of the start in its line (0-based)
     * @param syntax the syntax of the document
     * @return the error, or null for a bidirectional control character, which is
     * reported before the document is parsed
     */
    static LocatedError diagnose(CharStream input, int start, int failedAt, int line, int charPositionInLine,
            Syntax syntax) {
        val text      = input.getText(Interval.of(start, Math.max(start, failedAt)));
        val codePoint = text.codePointAt(0);
        val column    = charPositionInLine + 1;
        if (isBidirectionalControl(codePoint)) {
            return null;
        }
        if (codePoint == '"' || codePoint == '\'') {
            return reachingTheEnd(input, failedAt, unclosedOrEscape(text, start, line, column, ESCAPED_CHARACTERS,
                    ERROR_UNCLOSED_STRING, ERROR_INVALID_ESCAPE));
        }
        if (text.startsWith(COMMENT_START)) {
            // Where '/' is no token of its own, a block comment that is not closed fails
            // in the lexer.
            return new LocatedError(start, Finder.LEXER, Reach.ALL_ERRORS_TO_THE_END,
                    new SyntaxError(ERROR_UNCLOSED_COMMENT, line, column, COMMENT_START));
        }
        if (codePoint == '`' && syntax.hasNamesInBackticks()) {
            return reachingTheEnd(input, failedAt, unclosedOrEscape(text, start, line, column,
                    ESCAPED_CHARACTERS_IN_A_NAME, ERROR_UNCLOSED_NAME, ERROR_INVALID_ESCAPE_IN_NAME));
        }
        val character = Character.toString(codePoint);
        if (isTypographicQuote(codePoint)) {
            val content = contentAfterTypographicQuote(input, start + 1);
            return at(start, line, column, character, ERROR_TYPOGRAPHIC_QUOTE.formatted(content));
        }
        if (isInvisible(codePoint)) {
            return at(start, line, column, character,
                    ERROR_INVISIBLE_CHARACTER.formatted(codePoint, nameOfInvisible(codePoint)));
        }
        if (Character.isLetter(codePoint)) {
            return invalidName(input, start, line, column);
        }
        return at(start, line, column, character,
                ERROR_UNEXPECTED_CHARACTER.formatted(character, syntax.languageName()));
    }

    /**
     * A name with a letter beyond ASCII, marked from its first character. The
     * lexer has already read the part of the name before that letter.
     */
    private static LocatedError invalidName(CharStream input, int failedAt, int line, int column) {
        var first = failedAt;
        while (first > 0 && isPartOfAName(codePointAt(input, first - 1))) {
            first--;
        }
        var end = failedAt + 1;
        while (end < input.size() && isPartOfAName(codePointAt(input, end))) {
            end++;
        }
        val name = input.getText(Interval.of(first, end - 1));
        return at(first, line, column - (failedAt - first), name, ERROR_INVALID_NAME.formatted(name));
    }

    private static boolean isPartOfAName(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || codePoint == '_' || codePoint == '$';
    }

    private static int codePointAt(CharStream input, int index) {
        return input.getText(Interval.of(index, index)).codePointAt(0);
    }

    /**
     * Where a string may span lines, the lexer reads one that is not closed up to
     * the end of the document, and drops what it read. Then the rest of the
     * document is not read as written.
     */
    private static LocatedError reachingTheEnd(CharStream input, int failedAt, LocatedError error) {
        if (failedAt < input.size()) {
            return error;
        }
        return new LocatedError(error.start(), error.finder(), Reach.ALL_ERRORS_TO_THE_END, error.error());
    }

    /**
     * A string or a name in backticks that the lexer could not read: either an
     * escape in it is broken, or it is not closed on its line.
     */
    private static LocatedError unclosedOrEscape(String text, int start, int line, int column, String escaped,
            String unclosed, String invalidEscape) {
        var offset = 1;
        while (offset < text.length()) {
            if (text.charAt(offset) != '\\' || offset + 1 >= text.length()) {
                offset++;
                continue;
            }
            val escape = text.charAt(offset + 1);
            if (escape == 'u') {
                if (!hasUnicodeDigits(text, offset + 2)) {
                    val written = text.substring(offset, Math.min(text.length(), offset + 2 + UNICODE_ESCAPE_DIGITS))
                            .strip();
                    return atEscape(text, offset, start, line, column, written, ERROR_INCOMPLETE_UNICODE_ESCAPE);
                }
                offset += 2 + UNICODE_ESCAPE_DIGITS;
            } else if (escaped.indexOf(escape) >= 0) {
                offset += 2;
            } else if (escape == '\n' || escape == '\r') {
                break;
            } else {
                val written = text.substring(offset, offset + 2);
                return atEscape(text, offset, start, line, column, written, invalidEscape.formatted(written));
            }
        }
        return at(start, line, column, text.stripTrailing(), unclosed);
    }

    /**
     * An error at an escape inside a string or a name. The offsets of the document
     * count characters, the offset in the text counts its UTF-16 units.
     */
    private static LocatedError atEscape(String text, int offset, int start, int line, int column, String written,
            String message) {
        val characters = text.codePointCount(0, offset);
        return at(start + characters, line, column + characters, written, message);
    }

    private static boolean hasUnicodeDigits(String text, int from) {
        if (from + UNICODE_ESCAPE_DIGITS > text.length()) {
            return false;
        }
        for (var index = from; index < from + UNICODE_ESCAPE_DIGITS; index++) {
            if (Character.digit(text.charAt(index), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * The text after a typographic quotation mark up to the closing one on the
     * same line, or up to a plain quotation mark where there is no typographic
     * one.
     */
    private static String contentAfterTypographicQuote(CharStream input, int from) {
        var plainQuoteAt = -1;
        for (var index = from; index < input.size(); index++) {
            val codePoint = input.getText(Interval.of(index, index)).codePointAt(0);
            if (codePoint == '\n' || codePoint == '\r') {
                break;
            }
            if (isTypographicQuote(codePoint)) {
                return input.getText(Interval.of(from, index - 1));
            }
            if (codePoint == '"' && plainQuoteAt < 0) {
                plainQuoteAt = index;
            }
        }
        if (plainQuoteAt >= 0) {
            return input.getText(Interval.of(from, plainQuoteAt - 1));
        }
        return PLACEHOLDER_CONTENT;
    }

    private static LocatedError at(int start, int line, int column, String text, String message) {
        return new LocatedError(start, Finder.LEXER, Reach.PART, new SyntaxError(message, line, column, text));
    }

    private static boolean isTypographicQuote(int codePoint) {
        return codePoint == 0x00AB || codePoint == 0x00BB || (codePoint >= 0x2018 && codePoint <= 0x201F)
                || codePoint == 0x2039 || codePoint == 0x203A;
    }

    /** Whether an editor shows nothing or only space for the character. */
    private static boolean isInvisible(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint) || codePoint == 0x061C
                || (codePoint >= 0x200B && codePoint <= 0x200F) || codePoint == 0x2060 || codePoint == 0xFEFF;
    }

    private static boolean isBidirectionalControl(int codePoint) {
        return (codePoint >= 0x202A && codePoint <= 0x202E) || (codePoint >= 0x2066 && codePoint <= 0x2069);
    }

    /**
     * The name of an invisible character in parentheses, for those that have a
     * common one, and nothing for the others.
     *
     * @param codePoint the character
     * @return the name with a leading space, or an empty text
     */
    static String nameOfInvisible(int codePoint) {
        return switch (codePoint) {
        case 0x0000 -> " (null)";
        case 0x000B -> " (vertical tab)";
        case 0x000C -> " (form feed)";
        case 0x00A0 -> " (no-break space)";
        case 0x200B -> " (zero width space)";
        case 0x2028 -> " (line separator)";
        case 0x2029 -> " (paragraph separator)";
        case 0x3000 -> " (ideographic space)";
        case 0xFEFF -> " (byte order mark)";
        default     -> "";
        };
    }

}
