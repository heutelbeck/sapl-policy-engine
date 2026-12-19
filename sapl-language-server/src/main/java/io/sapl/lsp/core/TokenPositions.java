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
package io.sapl.lsp.core;

import static io.sapl.lsp.core.DocumentLines.isSingleLine;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Where tokens stand, as the parser counts lines: a carriage return, a line
 * feed and both together each end a line. A column counts UTF-16 code units, as
 * the lexers of the language server and the clients do. Lines and columns are
 * counted from 0.
 */
@UtilityClass
public class TokenPositions {

    /**
     * A part of a token on one line.
     *
     * @param line the line, counted from 0
     * @param column the column where the part starts
     * @param length the number of UTF-16 code units of the part, without line
     * breaks
     */
    public record LinePart(int line, int column, int length) {}

    /**
     * @param token the token
     * @return the position after its last character
     */
    public static Position end(Token token) {
        val text = token.getText();
        val line = token.getLine() - 1;
        if (isSingleLine(text)) {
            return new Position(line, token.getCharPositionInLine() + text.length());
        }
        val end = DocumentLines.of(text).end();
        return new Position(line + end.getLine(), end.getCharacter());
    }

    /**
     * @param token the token
     * @return the range from its first character to after its last
     */
    public static Range rangeOf(Token token) {
        return new Range(start(token), end(token));
    }

    /**
     * @param context a rule of the parse tree with its first and its last token
     * @return the range from its first token to after its last
     */
    public static Range rangeOf(ParserRuleContext context) {
        return new Range(start(context.getStart()), end(context.getStop()));
    }

    /**
     * Whether a position lies in a rule of the parse tree, directly after its
     * last character included.
     *
     * @param context the rule
     * @param position the position
     * @return false as well if the rule lacks its first or its last token
     */
    public static boolean contains(ParserRuleContext context, Position position) {
        return containingRange(context, position) != null;
    }

    static Range containingRange(ParserRuleContext context, Position position) {
        if (context.getStart() == null || context.getStop() == null) {
            return null;
        }
        val range = rangeOf(context);
        return isBefore(position, range.getStart()) || isBefore(range.getEnd(), position) ? null : range;
    }

    /**
     * The parts of a token on each of its lines, leaving out empty ones. A token
     * such as a block comment can span several lines.
     *
     * @param token the token
     * @return the parts in the order of the document
     */
    public static List<LinePart> linePartsOf(Token token) {
        val text   = token.getText();
        val line   = token.getLine() - 1;
        val column = token.getCharPositionInLine();
        if (isSingleLine(text)) {
            return text.isEmpty() ? List.of() : List.of(new LinePart(line, column, text.length()));
        }
        val lines = DocumentLines.of(text);
        val parts = new ArrayList<LinePart>();
        for (var index = 0; index < lines.lineCount(); index++) {
            val length = lines.line(index).length();
            if (length > 0) {
                parts.add(new LinePart(line + index, index == 0 ? column : 0, length));
            }
        }
        return parts;
    }

    /**
     * @param token the token
     * @return the position of its first character
     */
    private static Position start(Token token) {
        return new Position(token.getLine() - 1, token.getCharPositionInLine());
    }

    private static boolean isBefore(Position first, Position second) {
        return first.getLine() < second.getLine()
                || first.getLine() == second.getLine() && first.getCharacter() < second.getCharacter();
    }

}
