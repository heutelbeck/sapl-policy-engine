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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.antlr.v4.runtime.Token;

import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks that every bracket is closed by its own kind, in the reverse order of
 * opening, and before the statement around it ends. Brackets are recognized by
 * their text, which a string or a comment never has.
 */
@UtilityClass
class BracketChecks {

    private static final Map<String, String> CLOSING_OF    = Map.of("(", ")", "[", "]", "{", "}");
    private static final Map<String, String> OPENING_OF    = Map.of(")", "(", "]", "[", "}", "{");
    private static final String              STATEMENT_END = ";";

    /**
     * Checks the brackets of a document.
     *
     * @param visible the visible tokens of the document
     * @param levelsAroundStatements how many brackets may stay open across the end
     * of a statement
     * @param restIsRead whether the tokens reach the end of the document. Where
     * the rest of the document is not read as written, the brackets still open
     * may be closed in it, and are not reported.
     * @return the errors found
     */
    static List<LocatedError> check(List<Token> visible, int levelsAroundStatements, boolean restIsRead) {
        val   errors   = new ArrayList<LocatedError>();
        val   open     = new ArrayDeque<Token>();
        Token previous = null;
        for (val current : visible) {
            val text = current.getText();
            if (CLOSING_OF.containsKey(text)) {
                open.push(current);
            } else if (OPENING_OF.containsKey(text)) {
                checkClosing(current, previous, open, errors);
            } else if (STATEMENT_END.equals(text) && open.size() > levelsAroundStatements) {
                errors.add(missingClosing(open.peek(), previous));
                while (open.size() > levelsAroundStatements) {
                    open.pop();
                }
            }
            previous = current;
        }
        if (restIsRead && !open.isEmpty()) {
            val innermost = open.peek();
            errors.add(LocatedError.at(innermost, innermost.getText(),
                    ERROR_UNCLOSED_BRACKET.formatted(innermost.getText(), CLOSING_OF.get(innermost.getText())),
                    Finder.TOKEN_CHECKS, Reach.PARSER_ERRORS_TO_THE_END));
        }
        return errors;
    }

    private static void checkClosing(Token current, Token previous, Deque<Token> open, List<LocatedError> errors) {
        val opening = OPENING_OF.get(current.getText());
        if (open.stream().anyMatch(bracket -> bracket.getText().equals(opening))) {
            if (!open.peek().getText().equals(opening)) {
                // The brackets opened inside the matching one were not closed.
                errors.add(missingClosing(open.peek(), previous));
            }
            Token closed;
            do {
                closed = open.pop();
            } while (!closed.getText().equals(opening));
        } else if (!open.isEmpty()) {
            val innermost = open.pop();
            errors.add(part(current, ERROR_MISMATCHED_BRACKET.formatted(current.getText(), innermost.getText(),
                    innermost.getLine(), innermost.getCharPositionInLine() + 1, CLOSING_OF.get(innermost.getText()))));
        } else {
            errors.add(part(current, ERROR_UNMATCHED_CLOSING_BRACKET.formatted(current.getText(), opening)));
        }
    }

    /** A bracket still open where the construct around it ends, marked at the last token before the gap. */
    private static LocatedError missingClosing(Token innermost, Token lastInside) {
        return part(lastInside, ERROR_MISSING_CLOSING_BRACKET.formatted(CLOSING_OF.get(innermost.getText()),
                innermost.getText(), innermost.getLine(), innermost.getCharPositionInLine() + 1));
    }

    private static LocatedError part(Token marked, String message) {
        return LocatedError.at(marked, marked.getText(), message, Finder.TOKEN_CHECKS, Reach.PART);
    }

}
