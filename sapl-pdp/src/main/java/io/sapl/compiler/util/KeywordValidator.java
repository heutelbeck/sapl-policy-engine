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
package io.sapl.compiler.util;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Refuses names that a policy can only write with backticks, so that every
 * function and attribute is called as its name is written. There is no list
 * of keywords. The parser is asked whether the name is an identifier of the
 * grammar.
 */
@UtilityClass
public class KeywordValidator {

    static final String ERROR_NAME_IS_KEYWORD = """
            The name '%s' is a keyword of the SAPL language and a policy could only write it with \
            backticks. A function library, a policy information point, a function or an attribute \
            must have a name that is written without backticks.""";

    /**
     * @param name a name of a library, function or attribute
     * @return true if a policy can write the name as an identifier without
     * backticks
     */
    public static boolean isIdentifierWithoutBackticks(String name) {
        val lexer = new SAPLLexer(CharStreams.fromString(name));
        lexer.removeErrorListeners();
        val parser = new SAPLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        val identifier = parser.saplId();
        return parser.getNumberOfSyntaxErrors() == 0 && parser.getCurrentToken().getType() == Token.EOF
                && identifier.getStart().getType() != SAPLLexer.BACKTICK_ID && name.equals(identifier.getText());
    }

    /**
     * @param name the name of a function library, a policy information point,
     * a function or an attribute
     * @throws IllegalArgumentException if a policy can only write the name
     * with backticks
     */
    public static void requireNoKeyword(String name) {
        if (!isIdentifierWithoutBackticks(name)) {
            throw new IllegalArgumentException(ERROR_NAME_IS_KEYWORD.formatted(name));
        }
    }
}
