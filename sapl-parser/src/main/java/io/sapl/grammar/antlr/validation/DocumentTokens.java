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

import java.util.List;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;

import lombok.val;

/**
 * The tokens of a document that the parser reads, with the text they are
 * written in. Comments and whitespace are left out.
 */
final class DocumentTokens {

    private final List<Token> visible;
    private final CharStream  source;

    private DocumentTokens(List<Token> visible, CharStream source) {
        this.visible = visible;
        this.source  = source;
    }

    /**
     * Reads all tokens of a stream.
     *
     * @param stream the token stream of a document
     * @return the tokens the parser reads
     */
    static DocumentTokens of(BufferedTokenStream stream) {
        stream.fill();
        val visible = stream.getTokens().stream().filter(token -> token.getChannel() == Token.DEFAULT_CHANNEL).toList();
        return new DocumentTokens(visible, stream.getTokenSource().getInputStream());
    }

    List<Token> visible() {
        return visible;
    }

    /**
     * The position of a token among the visible tokens, or -1 for a token that is
     * not in the document, such as one that the parser added to recover.
     */
    int indexOf(Token token) {
        var low  = 0;
        var high = visible.size() - 1;
        while (low <= high) {
            val middle = (low + high) >>> 1;
            val index  = visible.get(middle).getTokenIndex();
            if (index < token.getTokenIndex()) {
                low = middle + 1;
            } else if (index > token.getTokenIndex()) {
                high = middle - 1;
            } else {
                return middle;
            }
        }
        return -1;
    }

    /** The visible token at a position, or null outside the document. */
    Token at(int index) {
        if (index < 0 || index >= visible.size()) {
            return null;
        }
        return visible.get(index);
    }

    /** The visible token before a token, or null at the start. */
    Token before(Token token) {
        val index = indexOf(token);
        return index < 0 ? null : at(index - 1);
    }

    /** The visible token after a token, or null at the end. */
    Token after(Token token) {
        val index = indexOf(token);
        return index < 0 ? null : at(index + 1);
    }

    /** Whether nothing stands between two tokens. */
    static boolean adjacent(Token first, Token second) {
        return first.getStopIndex() + 1 == second.getStartIndex();
    }

    /** The text of a token as written. The end of the document has none. */
    static String textOf(Token token) {
        return token.getType() == Token.EOF ? "" : token.getText();
    }

    /** The text from the start of one token to the end of another. */
    String text(Token from, Token to) {
        return text(from.getStartIndex(), to.getStopIndex());
    }

    /** The text between two character offsets, both included. */
    String text(int start, int stop) {
        if (stop < start) {
            return "";
        }
        return source.getText(Interval.of(start, stop));
    }

    /**
     * The path that ends with a token, as written: the value and the steps before
     * a dot, such as {@code subject.address} in {@code subject.address.}.
     *
     * @param end the position of the last token of the path
     * @return the text of the path
     */
    String pathEndingAt(int end) {
        val start = pathStart(end);
        if (start < 0) {
            return "";
        }
        return text(visible.get(start), visible.get(end));
    }

    private int pathStart(int end) {
        var start   = -1;
        var current = end;
        while (current >= 0) {
            val token = visible.get(current);
            if (closesBracket(token.getType())) {
                val opening = openingOf(current);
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
                val before = at(current - 1);
                if (before == null || (before.getType() != DOT && before.getType() != DOTDOT)) {
                    return start;
                }
                current -= 2;
            } else {
                return start;
            }
        }
        return start;
    }

    private static boolean continuesPathBefore(Token before, Token opening) {
        val type = before.getType();
        return adjacent(before, opening) && (isPathElement(type) || closesBracket(type));
    }

    /** The position of the bracket that the closing bracket at a position closes. */
    private int openingOf(int closing) {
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
    int closingAfter(int from, int closingType) {
        var depth = 0;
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

}
