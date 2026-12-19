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

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.LexerATNSimulator;

/**
 * Reads the characters of a document for its lexer and counts a carriage
 * return, a line feed and a carriage return followed by a line feed each as
 * one line break. On its own the lexer counts only line feeds, so after a line
 * that ends with a carriage return alone every line and column would be wrong.
 */
class LexerLineBreaks extends LexerATNSimulator {

    LexerLineBreaks(Lexer lexer) {
        super(lexer, lexer.getATN(), lexer.getInterpreter().decisionToDFA,
                lexer.getInterpreter().getSharedContextCache());
    }

    @Override
    public void consume(CharStream input) {
        if (input.LA(1) == '\r' && input.LA(2) != '\n') {
            line++;
            charPositionInLine = 0;
            input.consume();
        } else {
            super.consume(input);
        }
    }

}
