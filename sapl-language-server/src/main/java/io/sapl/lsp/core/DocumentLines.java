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

import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.eclipse.lsp4j.Position;

import lombok.val;

/**
 * The lines of a document, as the parser counts them: a carriage return, a line
 * feed and both together each end a line. A position names a line and a column,
 * both counted from 0. A column counts UTF-16 code units, as the lexers of the
 * language server and the clients do.
 */
public final class DocumentLines {

    private static final Pattern LINE_BREAK = Pattern.compile("\r\n?|\n");

    private final List<Integer> lineStarts;
    private final List<String>  lines;
    private final int           length;

    private DocumentLines(List<Integer> lineStarts, List<String> lines, int length) {
        this.lineStarts = lineStarts;
        this.lines      = lines;
        this.length     = length;
    }

    /**
     * @param content the text of the document
     * @return the lines of the text
     */
    public static DocumentLines of(String content) {
        val starts = new ArrayList<Integer>();
        val lines  = new ArrayList<String>();
        val breaks = LINE_BREAK.matcher(content);
        var start  = 0;
        while (breaks.find()) {
            starts.add(start);
            lines.add(content.substring(start, breaks.start()));
            start = breaks.end();
        }
        starts.add(start);
        lines.add(content.substring(start));
        return new DocumentLines(List.copyOf(starts), List.copyOf(lines), content.length());
    }

    /**
     * Splits a text at the line breaks the parser counts: CR, CRLF and LF.
     *
     * @param text the text to split
     * @return the lines without their line breaks, including any trailing empty lines
     */
    public static String[] splitLines(String text) {
        return LINE_BREAK.split(text, -1);
    }

    /**
     * The characters of a document as the lexers of the language server read
     * them, one index per UTF-16 code unit, so that the columns of the tokens
     * count as the clients count them.
     *
     * @param content the text of the document
     * @return the characters for a lexer
     */
    public static CharStream lexerInput(String content) {
        // The buffer must be backed by an array.
        return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(content.toCharArray())));
    }

    /**
     * @return the number of lines, at least 1
     */
    public int lineCount() {
        return lineStarts.size();
    }

    /**
     * @param line the line, counted from 0
     * @return the text of the line without its line break, empty beyond the
     * last line
     */
    public String line(int line) {
        if (line < 0 || line >= lines.size()) {
            return "";
        }
        return lines.get(line);
    }

    /**
     * The index in the text of the document where a position stands, as the
     * lexers count the indexes of tokens. A column beyond the end of its line
     * stands at the end of the line.
     *
     * @param position the position
     * @return the index of the UTF-16 code unit at the position
     */
    public int offsetOf(Position position) {
        if (position.getLine() >= lineStarts.size()) {
            return length;
        }
        val line = Math.max(0, position.getLine());
        return lineStarts.get(line) + Math.clamp(position.getCharacter(), 0, line(line).length());
    }

    /**
     * @return the position after the last character of the document
     */
    public Position end() {
        val last = lineStarts.size() - 1;
        return new Position(last, line(last).length());
    }

    /**
     * @param start where a text begins
     * @param text the text, possibly over several lines
     * @return the position after the last character of the text
     */
    public static Position endOf(Position start, String text) {
        val end = of(text).end();
        if (end.getLine() == 0) {
            return new Position(start.getLine(), start.getCharacter() + end.getCharacter());
        }
        return new Position(start.getLine() + end.getLine(), end.getCharacter());
    }

    static boolean isSingleLine(String text) {
        return text.indexOf('\r') < 0 && text.indexOf('\n') < 0;
    }

}
