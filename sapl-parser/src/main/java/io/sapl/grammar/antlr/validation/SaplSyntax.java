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
import static io.sapl.grammar.antlr.validation.SaplTokens.*;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.SAPLParser.BracketStepContext;
import io.sapl.grammar.antlr.SAPLParser.SlicingSubscriptContext;
import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import lombok.val;

/** The syntax of SAPL documents. */
final class SaplSyntax extends Syntax {

    /** A path before a key is quoted in a hint up to this many characters. */
    private static final int MAX_QUOTED_PATH_CHARACTERS = 100;

    static final SaplSyntax SAPL = new SaplSyntax();

    private static final String A_NAME   = "a name";
    private static final String A_NUMBER = "a number";
    private static final String A_TEXT   = "a text in quotation marks";

    private SaplSyntax() {
    }

    @Override
    public String languageName() {
        return "SAPL";
    }

    @Override
    public boolean hasNamesInBackticks() {
        return true;
    }

    @Override
    public boolean startsAPart(Token token) {
        return SaplTokens.startsAPart(token.getType());
    }

    @Override
    public Diagnosis diagnose(Refusal refusal) {
        return new SaplRefusal(refusal).diagnose();
    }

    @Override
    public String inWords(int tokenType, IntervalSet expected) {
        if (tokenType == Token.EOF) {
            return null;
        }
        if (tokenType == ID || tokenType == BACKTICK_ID || (expected.contains(ID) && isReservedIdentifier(tokenType))) {
            return A_NAME;
        }
        if (tokenType == STRING) {
            return A_TEXT;
        }
        if (tokenType == NUMBER) {
            return A_NUMBER;
        }
        val literal = SAPLParser.VOCABULARY.getLiteralName(tokenType);
        return literal != null ? literal : A_NAME;
    }

    /**
     * After a value the parser accepts a long list of operators and steps, and
     * where a value must stand an even longer one. Both are summarized.
     */
    @Override
    public String expectation(IntervalSet expected) {
        if (expected.contains(SLASH)) {
            val delimiters = new ArrayList<String>();
            for (val delimiter : List.of(SEMI, COMMA, RPAREN, RBRACKET, RBRACE)) {
                if (expected.contains(delimiter)) {
                    delimiters.add(SAPLParser.VOCABULARY.getLiteralName(delimiter));
                }
            }
            if (delimiters.isEmpty()) {
                return ERROR_EXPECTED_AFTER_VALUE;
            }
            return ERROR_EXPECTED_AFTER_VALUE_OR_DELIMITERS.formatted(String.join(" or ", delimiters));
        }
        if (expectsAValue(expected)) {
            return ERROR_EXPECTED_VALUE;
        }
        return super.expectation(expected);
    }

    /**
     * In a slice the parser passes over the parts that are left out. Where it then
     * refuses a token in place of ']', the parts that can still follow are
     * admitted as well.
     */
    @Override
    IntervalSet acceptedAt(ParserRuleContext context, IntervalSet expected) {
        if (context instanceof BracketStepContext step && step.RBRACKET() == null
                && step.subscript() instanceof SlicingSubscriptContext slicing) {
            return admittedAfter(slicing.arraySlicingStep());
        }
        return expected;
    }

    /**
     * After a dot the name is a key, and a key of any text can be selected as a
     * string. The hint quotes the path before the dot, unless it is too long to
     * quote or spans several lines, where it would not read as an example.
     */
    @Override
    Problem invalidName(CharStream source, List<Token> tokensBefore, int nameStart, String name) {
        val window    = new ArrayList<Token>();
        var truncated = false;
        for (var index = tokensBefore.size() - 1; index >= 0 && !truncated; index--) {
            val token = tokensBefore.get(index);
            truncated = token.getStartIndex() < nameStart - MAX_QUOTED_PATH_CHARACTERS;
            // The beginning of the name in ASCII letters is a token of its own.
            val beforeTheName = token.getStartIndex() < nameStart;
            if (!truncated && beforeTheName && token.getChannel() == Token.DEFAULT_CHANNEL) {
                window.addFirst(token);
            }
        }
        if (window.isEmpty() || window.getLast().getType() != DOT || window.getLast().getStopIndex() != nameStart - 1) {
            return super.invalidName(source, tokensBefore, nameStart, name);
        }
        val tokens  = new DocumentTokens(window, source);
        val pathEnd = window.size() - 2;
        val path    = pathEndingAt(tokens, pathEnd);
        val cut     = truncated && pathEnd >= 0 && path.equals(tokens.text(window.getFirst(), tokens.at(pathEnd)));
        val quoted  = cut || path.contains("\n") || path.contains("\r") ? "" : path;
        return ERROR_INVALID_KEY.formatted(name, "%s[\"%s\"]".formatted(quoted, name));
    }

    @Override
    List<LocatedError> furtherTokenChecks(DocumentTokens tokens) {
        return TokenChecks.check(tokens);
    }

}
