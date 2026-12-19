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

import static io.sapl.grammar.antlr.SAPLLexer.*;
import static io.sapl.grammar.antlr.validation.DocumentTokens.adjacent;

import java.util.List;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.SAPLParser.ArraySlicingStepContext;
import lombok.experimental.UtilityClass;
import lombok.val;

/** The kinds of the tokens of SAPL, and the paths written with them. */
@UtilityClass
class SaplTokens {

    /**
     * The path that ends with a token, as written: the value and the steps before
     * a dot, such as {@code subject.address} in {@code subject.address.}.
     *
     * @param end the position of the last token of the path
     * @return the text of the path
     */
    static String pathEndingAt(DocumentTokens tokens, int end) {
        val start = pathStart(tokens.visible(), end);
        if (start < 0) {
            return "";
        }
        return tokens.text(tokens.at(start), tokens.at(end));
    }

    private static int pathStart(List<Token> visible, int end) {
        var start   = -1;
        var current = end;
        while (current >= 0) {
            val token = visible.get(current);
            if (closesBracket(token.getType())) {
                val opening = openingOf(visible, current);
                if (opening < 0) {
                    return start;
                }
                start   = opening;
                current = opening - 1;
                if (current < 0 || !continuesPathBefore(visible.get(current), visible.get(opening))) {
                    return start;
                }
            } else if (isPathElement(token.getType())) {
                start = current;
                if (startsPath(visible, current)) {
                    return start;
                }
                current -= 2;
            } else {
                return start;
            }
        }
        return start;
    }

    /** Whether a path element stands without a preceding dot or double dot. */
    private static boolean startsPath(List<Token> visible, int current) {
        val before = current > 0 ? visible.get(current - 1) : null;
        return before == null || (before.getType() != DOT && before.getType() != DOTDOT);
    }

    private static boolean continuesPathBefore(Token before, Token opening) {
        val type = before.getType();
        return adjacent(before, opening) && (isPathElement(type) || closesBracket(type));
    }

    /** The position of the bracket that the closing bracket at a position closes. */
    private static int openingOf(List<Token> visible, int closing) {
        var depth = 0;
        for (var index = closing; index >= 0; index--) {
            val type = visible.get(index).getType();
            if (closesBracket(type)) {
                depth++;
            } else if (opensBracket(type)) {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    /**
     * The position of the closing bracket that ends the brackets around a token,
     * or -1 where a statement ends first.
     */
    static int closingAfter(DocumentTokens tokens, int from, int closingType) {
        val visible = tokens.visible();
        var depth   = 0;
        for (var index = from; index < visible.size(); index++) {
            val type = visible.get(index).getType();
            if (type == SEMI || type == Token.EOF) {
                return -1;
            }
            if (depth == 0 && type == closingType) {
                return index;
            }
            if (opensBracket(type)) {
                depth++;
            } else if (closesBracket(type)) {
                depth--;
            }
        }
        return -1;
    }

    private static boolean isPathElement(int type) {
        return isName(type) || type == AT || type == HASH || type == STAR;
    }

    static boolean opensBracket(int type) {
        return type == LPAREN || type == LBRACKET || type == LBRACE;
    }

    static boolean closesBracket(int type) {
        return type == RPAREN || type == RBRACKET || type == RBRACE;
    }

    /** A keyword of the language, written as a word. */
    static boolean isKeyword(int type) {
        return type >= IMPORT && type <= UNIQUE;
    }

    /** A keyword that can also be used as a name. */
    static boolean isReservedIdentifier(int type) {
        return type >= SUBJECT && type <= UNIQUE;
    }

    /** One of the elements of the authorization subscription. */
    static boolean isSubscriptionElement(int type) {
        return type >= SUBJECT && type <= ENVIRONMENT;
    }

    static boolean isName(int type) {
        return type == ID || type == BACKTICK_ID || isReservedIdentifier(type);
    }

    /** Whether the parser accepts a value: a number, a string and an expression in parentheses. */
    static boolean expectsAValue(IntervalSet expected) {
        return expected.contains(NUMBER) && expected.contains(STRING) && expected.contains(LPAREN);
    }

    static boolean startsAValue(int type) {
        return isName(type) || switch (type) {
        case TRUE, FALSE, NULL, UNDEFINED, NUMBER, STRING, LT, PIPE_LT, PLUS, MINUS, NOT, AT, HASH, LPAREN, LBRACKET,
                LBRACE                                                                                                       ->
            true;
        default                                                                                                              ->
            false;
        };
    }

    static boolean endsAValue(int type) {
        return isName(type) || closesBracket(type) || switch (type) {
        case TRUE, FALSE, NULL, UNDEFINED, NUMBER, STRING, GT, AT, HASH, STAR -> true;
        default                                                               -> false;
        };
    }

    static boolean startsAPolicyPart(int type) {
        return type == OBLIGATION || type == ADVICE || type == TRANSFORM;
    }

    /** A keyword after which a new part of a document starts. */
    static boolean startsAPart(int type) {
        return startsAPolicyPart(type) || type == IMPORT || type == SCHEMA || type == SET || type == POLICY;
    }

    /**
     * The tokens that can follow the parts a slice has: a further part or the
     * closing ']'.
     *
     * @param slice the slice as far as it is written
     * @return the tokens that can follow
     */
    static IntervalSet admittedAfter(ArraySlicingStepContext slice) {
        if (slice.stepValue != null) {
            return IntervalSet.of(RBRACKET);
        }
        if (slice.COLON().size() == 2) {
            return new IntervalSet(MINUS, NUMBER);
        }
        if (slice.SUBTEMPLATE() != null) {
            return new IntervalSet(MINUS, RBRACKET, NUMBER);
        }
        if (slice.to != null) {
            return new IntervalSet(COLON, RBRACKET);
        }
        return new IntervalSet(MINUS, COLON, RBRACKET, NUMBER);
    }

}
