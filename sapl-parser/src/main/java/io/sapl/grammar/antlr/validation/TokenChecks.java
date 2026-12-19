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
import static io.sapl.grammar.antlr.validation.SaplTokens.*;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.Token;

import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks on the tokens of a SAPL document. Some mistakes show in the tokens next
 * to each other more reliably than in the grammar: numbers in a form SAPL does
 * not know, and a block comment that is not closed.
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
            val literal = leadingZeroLiteral(tokens, index, current);
            return part(current, literal, ERROR_LEADING_ZERO.formatted(withoutLeadingZeros(literal)));
        }
        if (current.getType() == NUMBER && following.getType() == DOT && !keyFollows(tokens.at(index + 2), following)) {
            return part(current, both, ERROR_NUMBER_ENDS_WITH_POINT.formatted(current.getText()));
        }
        if (current.getType() == DOT && following.getType() == NUMBER) {
            val before = tokens.at(index - 1);
            if (before != null && adjacent(before, current) && endsAValue(before.getType())) {
                val path = pathEndingAt(tokens, index - 1);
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
    private static String leadingZeroLiteral(DocumentTokens tokens, int index, Token first) {
        val literal = new StringBuilder(first.getText());
        var current = first;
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

}
