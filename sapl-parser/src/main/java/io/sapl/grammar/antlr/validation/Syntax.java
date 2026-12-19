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

import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.ERROR_EXPECTED_END;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.ERROR_EXPECTED_ONE_OF;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.ERROR_INVALID_NAME;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import lombok.val;

/**
 * What the reporting of syntax errors needs to know about a language that is
 * parsed with ANTLR. The reporting itself is the same for every language: the
 * lexer errors, the brackets that do not match, and that each part of a
 * document reports only its first error. A language adds where its parts start
 * and what is wrong where its parser refuses a token.
 */
public abstract class Syntax {

    /**
     * @return the name of the language, as messages call it
     */
    public abstract String languageName();

    /**
     * @return whether a name can be written in backticks
     */
    public abstract boolean hasNamesInBackticks();

    /**
     * Whether a part of a document starts at a token. A part also starts after
     * each ';'.
     *
     * @param token a token of the document
     * @return whether the token starts a part
     */
    public abstract boolean startsAPart(Token token);

    /**
     * Tells what is wrong where the parser refused a token. A rule that does not
     * know the place returns {@link Refusal#unexpected()}.
     *
     * @param refusal the place where the parser refused a token
     * @return what is wrong
     */
    public abstract Diagnosis diagnose(Refusal refusal);

    /**
     * How a token that the parser accepts is called in a message, such as 'a
     * name' or 'permit'.
     *
     * @param tokenType the type of the token
     * @param expected all tokens the parser accepts there
     * @return the words, or null for a token that is not named, such as the end
     * of the document
     */
    public abstract String inWords(int tokenType, IntervalSet expected);

    /**
     * How many brackets may stay open across the end of a statement. Where a
     * statement ends with more brackets open, the innermost one is not closed. By
     * default none, as no statement continues after its ';'.
     *
     * @return the number of brackets
     */
    public int bracketsAroundStatements() {
        return 0;
    }

    /**
     * What the parser accepts in place of a refused token, as a sentence. By
     * default the accepted tokens as alternatives.
     *
     * @param expected the tokens the parser accepts
     * @return the sentence
     */
    public String expectation(IntervalSet expected) {
        return alternativesInWords(expected);
    }

    /**
     * Lists the tokens the parser accepts as alternatives, each in the words of
     * the syntax, as in "Here 'permit', 'deny' or a name is expected."
     *
     * @param expected the tokens the parser accepts
     * @return the sentence that names the alternatives
     */
    public final String alternativesInWords(IntervalSet expected) {
        val alternatives = new ArrayList<String>();
        for (val type : expected.toList()) {
            val alternative = inWords(type, expected);
            if (alternative != null && !alternatives.contains(alternative)) {
                alternatives.add(alternative);
            }
        }
        if (alternatives.isEmpty()) {
            return ERROR_EXPECTED_END;
        }
        if (alternatives.size() == 1) {
            return ERROR_EXPECTED_ONE_OF.formatted(alternatives.getFirst());
        }
        val allButLast = String.join(", ", alternatives.subList(0, alternatives.size() - 1));
        return ERROR_EXPECTED_ONE_OF.formatted("%s or %s".formatted(allButLast, alternatives.getLast()));
    }

    /**
     * All tokens the document admits where the parser refused a token. The parser
     * decides on an optional part by the next token alone. Where it has passed
     * over such a part before it refuses a token, it names fewer tokens than the
     * document admits there. By default the tokens the parser names.
     *
     * @param context the rule the parser was in
     * @param expected the tokens the parser names
     * @return the tokens the document admits
     */
    IntervalSet acceptedAt(ParserRuleContext context, IntervalSet expected) {
        return expected;
    }

    /**
     * The message for a name with a letter beyond ASCII. By default it names only
     * the characters a name can have.
     *
     * @param source the characters of the document
     * @param tokensBefore the tokens the lexer read before the name, of all
     * channels
     * @param nameStart the offset of the first character of the name
     * @param name the name as written
     * @return the message
     */
    Problem invalidName(CharStream source, List<Token> tokensBefore, int nameStart, String name) {
        return ERROR_INVALID_NAME.formatted(name);
    }

    /**
     * Checks on the tokens beyond those on brackets, for mistakes that show more
     * reliably in the tokens next to each other than in the grammar.
     *
     * @param tokens the tokens of the document
     * @return the errors found
     */
    List<LocatedError> furtherTokenChecks(DocumentTokens tokens) {
        return List.of();
    }

}
