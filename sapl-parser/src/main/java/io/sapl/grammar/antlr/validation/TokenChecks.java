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
import static io.sapl.grammar.antlr.validation.DocumentTokens.*;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.antlr.v4.runtime.Token;

import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks on the tokens of a document. Some mistakes show in the tokens next to
 * each other more reliably than in the grammar: numbers in a form SAPL does not
 * know, brackets that do not match, and a block comment that is not closed.
 */
@UtilityClass
class TokenChecks {

    /**
     * Checks the tokens of a document.
     *
     * @param tokens the tokens of the document
     * @return the errors found, in the order of the document
     */
    static List<LocatedError> check(DocumentTokens tokens) {
        val errors  = new ArrayList<LocatedError>();
        val visible = visibleUpToUnclosedComment(tokens, errors);
        checkNumbers(tokens, visible, errors);
        checkBrackets(visible, errors);
        return errors;
    }

    /**
     * The tokens before a block comment that is not closed. The lexer reads its
     * {@code /*} as two tokens, because without its end it is no comment.
     */
    private static List<Token> visibleUpToUnclosedComment(DocumentTokens tokens, List<LocatedError> errors) {
        val visible = tokens.visible();
        for (var index = 0; index + 1 < visible.size(); index++) {
            val slash = visible.get(index);
            val star  = visible.get(index + 1);
            if (slash.getType() == SLASH && star.getType() == STAR && adjacent(slash, star)) {
                errors.add(LocatedError.at(slash, "/*", ERROR_UNCLOSED_COMMENT, Finder.TOKEN_CHECKS,
                        Reach.ALL_ERRORS_TO_THE_END));
                return visible.subList(0, index);
            }
        }
        return visible;
    }

    private static void checkNumbers(DocumentTokens tokens, List<Token> visible, List<LocatedError> errors) {
        var index = 0;
        while (index + 1 < visible.size()) {
            val current   = visible.get(index);
            val following = visible.get(index + 1);
            index++;
            if (!adjacent(current, following)) {
                continue;
            }
            val error = numberError(tokens, index - 1, current, following);
            if (error != null) {
                errors.add(error);
                // The following tokens were part of the mistake.
                index = afterNumber(visible, index);
            }
        }
    }

    private static LocatedError numberError(DocumentTokens tokens, int index, Token current, Token following) {
        val both = tokens.text(current, following);
        if (current.getType() == NUMBER && following.getType() == ID) {
            return part(current, both, ERROR_NUMBER_WITH_LETTERS.formatted(both));
        }
        if (current.getType() == NUMBER && following.getType() == NUMBER && "0".equals(current.getText())) {
            val literal = leadingZeroLiteral(tokens, index);
            return part(current, literal, ERROR_LEADING_ZERO.formatted(withoutLeadingZeros(literal)));
        }
        if (current.getType() == NUMBER && following.getType() == DOT && !keyFollows(tokens.at(index + 2), following)) {
            return part(current, both, ERROR_NUMBER_ENDS_WITH_POINT.formatted(current.getText()));
        }
        if (current.getType() == DOT && following.getType() == NUMBER) {
            val before = tokens.at(index - 1);
            if (before != null && adjacent(before, current) && endsAValue(before.getType())) {
                val path = tokens.pathEndingAt(index - 1);
                return part(current, both,
                        ERROR_INDEX_AFTER_DOT.formatted("%s[%s]".formatted(path, following.getText())));
            }
            return part(current, both, ERROR_NUMBER_STARTS_WITH_POINT.formatted(following.getText()));
        }
        return null;
    }

    private static LocatedError part(Token marked, String text, String message) {
        return LocatedError.at(marked, text, message, Finder.TOKEN_CHECKS, Reach.PART);
    }

    /** Whether a key follows a dot directly, as in {@code subject.name}. */
    private static boolean keyFollows(Token afterDot, Token dot) {
        if (afterDot == null || !adjacent(dot, afterDot)) {
            return false;
        }
        val type = afterDot.getType();
        return isName(type) || type == STAR || type == LT || type == PIPE_LT;
    }

    /** The numbers that follow each other directly from a position, as written. */
    private static String leadingZeroLiteral(DocumentTokens tokens, int index) {
        val literal = new StringBuilder(tokens.at(index).getText());
        var current = tokens.at(index);
        var next    = tokens.at(index + 1);
        while (next != null && next.getType() == NUMBER && adjacent(current, next)) {
            literal.append(next.getText());
            current = next;
            next    = tokens.at(tokens.indexOf(next) + 1);
        }
        return literal.toString();
    }

    private static int afterNumber(List<Token> visible, int index) {
        var next = index;
        while (next + 1 < visible.size() && visible.get(next + 1).getType() == NUMBER
                && adjacent(visible.get(next), visible.get(next + 1))) {
            next++;
        }
        return next + 1;
    }

    /** A number without the zeros before its first significant digit. */
    private static String withoutLeadingZeros(String number) {
        var leadingZeros = 0;
        while (leadingZeros < number.length() && number.charAt(leadingZeros) == '0') {
            leadingZeros++;
        }
        if (leadingZeros < number.length() && Character.isDigit(number.charAt(leadingZeros))) {
            return number.substring(leadingZeros);
        }
        // Only zeros stand before the point or the end of the number, as in 00.5 and
        // 00. One of them is kept.
        return number.substring(Math.max(0, leadingZeros - 1));
    }

    /**
     * Every bracket is closed by its own kind, in the reverse order of opening, and
     * before the statement around it ends.
     */
    private static void checkBrackets(List<Token> visible, List<LocatedError> errors) {
        val   open     = new ArrayDeque<Token>();
        Token previous = null;
        for (val current : visible) {
            val type = current.getType();
            if (opensBracket(type)) {
                open.push(current);
            } else if (closesBracket(type)) {
                checkClosing(current, previous, open, errors);
            } else if (type == SEMI && !open.isEmpty()) {
                errors.add(missingClosing(open.peek(), previous));
                open.clear();
            }
            previous = current;
        }
        if (!open.isEmpty()) {
            val innermost = open.peek();
            errors.add(LocatedError.at(innermost, innermost.getText(),
                    ERROR_UNCLOSED_BRACKET.formatted(innermost.getText(), closing(innermost.getType())),
                    Finder.TOKEN_CHECKS, Reach.PARSER_ERRORS_TO_THE_END));
        }
    }

    private static void checkClosing(Token current, Token previous, Deque<Token> open, List<LocatedError> errors) {
        val opening = opening(current.getType());
        if (open.stream().anyMatch(bracket -> bracket.getType() == opening)) {
            if (open.peek().getType() != opening) {
                // The brackets opened inside the matching one were not closed.
                errors.add(missingClosing(open.peek(), previous));
            }
            Token closed;
            do {
                closed = open.pop();
            } while (closed.getType() != opening);
        } else if (!open.isEmpty()) {
            val innermost = open.pop();
            errors.add(part(current, current.getText(),
                    ERROR_MISMATCHED_BRACKET.formatted(current.getText(), innermost.getText(), innermost.getLine(),
                            innermost.getCharPositionInLine() + 1, closing(innermost.getType()))));
        } else {
            errors.add(part(current, current.getText(),
                    ERROR_UNMATCHED_CLOSING_BRACKET.formatted(current.getText(), opening(current.getText()))));
        }
    }

    /** A bracket still open where the construct around it ends, marked at the last token before the gap. */
    private static LocatedError missingClosing(Token innermost, Token lastInside) {
        return part(lastInside, lastInside.getText(),
                ERROR_MISSING_CLOSING_BRACKET.formatted(closing(innermost.getType()), innermost.getText(),
                        innermost.getLine(), innermost.getCharPositionInLine() + 1));
    }

    private static String closing(int openingType) {
        return switch (openingType) {
        case LPAREN   -> ")";
        case LBRACKET -> "]";
        default       -> "}";
        };
    }

    private static String opening(String closing) {
        return switch (closing) {
        case ")" -> "(";
        case "]" -> "[";
        default  -> "{";
        };
    }

    private static int opening(int closingType) {
        return switch (closingType) {
        case RPAREN   -> LPAREN;
        case RBRACKET -> LBRACKET;
        default       -> LBRACE;
        };
    }

}
