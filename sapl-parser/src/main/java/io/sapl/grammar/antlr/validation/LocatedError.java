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

import org.antlr.v4.runtime.Token;

import lombok.val;

/**
 * A syntax error with the place in the document where it starts, what found
 * it, and how far the errors it causes reach.
 *
 * @param start the offset of the first character the error marks
 * @param finder what found the error
 * @param reach how far the errors that follow from it reach
 * @param error the error as reported
 */
record LocatedError(int start, Finder finder, Reach reach, SyntaxError error) {

    /** What finds an error. At the same place, an earlier finder wins. */
    enum Finder {
        LEXER,
        TOKEN_CHECKS,
        PARSER
    }

    /** How far the errors reach that follow from an error. */
    enum Reach {
        /** To the end of the part of the document that holds the error. */
        PART,
        /** The parser stumbles over the rest of the document. */
        PARSER_ERRORS_TO_THE_END,
        /** The rest of the document is not read as written. */
        ALL_ERRORS_TO_THE_END
    }

    /**
     * An error that marks one or more tokens.
     *
     * @param marked the token the error marks
     * @param last the last token the error marks
     * @param problem the problem and its explanation
     * @param finder what found the error
     * @param reach how far the errors that follow from it reach
     * @return the error
     */
    static LocatedError at(Token marked, Token last, Problem problem, Finder finder, Reach reach) {
        val start = SourcePosition.startOf(marked);
        val end   = SourcePosition.endOf(last);
        return new LocatedError(marked.getStartIndex(), finder, reach, SyntaxError.at(problem, start, end));
    }

}
