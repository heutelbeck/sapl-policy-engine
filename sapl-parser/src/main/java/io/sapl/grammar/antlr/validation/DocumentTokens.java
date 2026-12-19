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
public final class DocumentTokens {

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

    /**
     * @return the visible tokens, the end of the document included
     */
    public List<Token> visible() {
        return visible;
    }

    /**
     * @param token a token of the document
     * @return the position of the token among the visible tokens, or -1 for a
     * token that is not in the document, such as one that the parser added to
     * recover
     */
    public int indexOf(Token token) {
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

    /**
     * @param index a position among the visible tokens
     * @return the visible token at the position, or null outside the document
     */
    public Token at(int index) {
        if (index < 0 || index >= visible.size()) {
            return null;
        }
        return visible.get(index);
    }

    /**
     * @param token a token of the document
     * @return the visible token before it, or null at the start
     */
    public Token before(Token token) {
        val index = indexOf(token);
        return index < 0 ? null : at(index - 1);
    }

    /**
     * @param token a token of the document
     * @return the visible token after it, or null at the end
     */
    public Token after(Token token) {
        val index = indexOf(token);
        return index < 0 ? null : at(index + 1);
    }

    /**
     * @param first a token
     * @param second the token after it
     * @return whether nothing stands between the two tokens
     */
    public static boolean adjacent(Token first, Token second) {
        return first.getStopIndex() + 1 == second.getStartIndex();
    }

    /**
     * @param token a token
     * @return the text of the token as written. The end of the document has none.
     */
    public static String textOf(Token token) {
        return token.getType() == Token.EOF ? "" : token.getText();
    }

    /**
     * @param from the first token
     * @param to the last token
     * @return the text from the start of the first token to the end of the last
     */
    public String text(Token from, Token to) {
        return text(from.getStartIndex(), to.getStopIndex());
    }

    /**
     * @param start the offset of the first character
     * @param stop the offset of the last character
     * @return the text between the two offsets, both included
     */
    public String text(int start, int stop) {
        if (stop < start) {
            return "";
        }
        return source.getText(Interval.of(start, stop));
    }

}
