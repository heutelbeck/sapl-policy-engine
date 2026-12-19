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
package io.sapl.test.grammar.antlr.validation;

import static io.sapl.test.grammar.antlr.SAPLTestLexer.*;
import static io.sapl.test.grammar.antlr.validation.SAPLTestSyntaxErrorMessages.ERROR_EXPECTED_VALUE;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.validation.Refusal;
import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import io.sapl.grammar.antlr.validation.Syntax;
import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import lombok.val;

/**
 * The syntax of SAPLtest documents, for the reporting of their syntax errors in
 * plain words.
 */
public final class SAPLTestSyntax extends Syntax {

    private static final SAPLTestSyntax SAPL_TEST = new SAPLTestSyntax();

    private static final String A_NAME   = "a name";
    private static final String A_NUMBER = "a number";
    private static final String A_TEXT   = "a text in quotation marks";

    private SAPLTestSyntax() {
    }

    /**
     * Attaches a reporter to the lexer and the parser of a SAPLtest document. Call
     * it before the tokens are read.
     *
     * @param lexer the lexer of the document
     * @param parser the parser of the document, reading the tokens of the lexer
     * @return the reporter that collects the syntax errors
     */
    public static SyntaxErrorReporter attachTo(SAPLTestLexer lexer, SAPLTestParser parser) {
        return SyntaxErrorReporter.attachTo(lexer, parser, SAPL_TEST);
    }

    @Override
    public String languageName() {
        return "SAPLtest";
    }

    @Override
    public boolean hasNamesInBackticks() {
        return false;
    }

    /** The braces of a requirement enclose its scenarios, which each end with ';'. */
    @Override
    public int bracketsAroundStatements() {
        return 1;
    }

    @Override
    public boolean startsAPart(Token token) {
        return token.getType() == REQUIREMENT || token.getType() == SCENARIO;
    }

    @Override
    public Diagnosis diagnose(Refusal refusal) {
        return new SAPLTestRefusal(refusal).diagnose();
    }

    @Override
    public String inWords(int tokenType, IntervalSet expected) {
        return switch (tokenType) {
        case Token.EOF   -> null;
        case ID          -> A_NAME;
        case STRING      -> A_TEXT;
        case INT, NUMBER -> A_NUMBER;
        default          -> {
            val literal = SAPLTestParser.VOCABULARY.getLiteralName(tokenType);
            yield literal != null ? literal : A_NAME;
        }
        };
    }

    /** Where a value must stand the parser accepts a long list of tokens, which is summarized. */
    @Override
    public String expectation(IntervalSet expected) {
        if (SAPLTestRefusal.expectsAValue(expected)) {
            return ERROR_EXPECTED_VALUE;
        }
        return super.expectation(expected);
    }

}
