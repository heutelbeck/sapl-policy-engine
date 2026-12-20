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
package io.sapl.graphql;

import static io.sapl.graphql.Check.ERROR_LIMIT;
import static io.sapl.graphql.Check.ERROR_SYNTAX;
import static java.lang.Character.digit;
import static java.lang.Character.isHighSurrogate;
import static java.lang.Character.isLowSurrogate;
import static java.lang.Character.isValidCodePoint;
import static java.lang.Character.toCodePoint;
import static java.lang.Math.min;
import static java.lang.String.valueOf;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.ArrayList;
import java.util.List;

import lombok.val;

final class Lexer {
    enum Kind {
        NAME,
        NUMBER,
        STRING,
        SYMBOL,
        END
    }

    record Token(Kind kind, String text) {
        private Token(Kind kind, String input, int start, int end) {
            this(kind, input.substring(start, end));
        }
    }

    static final int            MAX_INPUT_BYTES  = 524288;
    static final int            MAX_NAME_BYTES   = 256;
    static final int            MAX_NUMBER_BYTES = 100;
    static final int            MAX_TOKENS       = 16384;
    private static final String QUOTES           = "\"\"\"";
    private final String        source;
    private final Check         check;
    private int                 index;

    Lexer(String source, Check check) {
        this.source = source;
        this.check  = check;
    }

    List<Token> tokens() {
        val result = new ArrayList<Token>();
        if (!check.require(source.length() <= MAX_INPUT_BYTES && source.getBytes(UTF_8).length <= MAX_INPUT_BYTES,
                ERROR_LIMIT))
            return result;
        check.require(UTF_8.newEncoder().canEncode(source), ERROR_SYNTAX);
        while (more()) {
            val c = peek();
            if (" \t\r\n,\uFEFF".indexOf(c) >= 0)
                index++;
            else if (c == '#') {
                while (more() && peek() != '\r' && peek() != '\n')
                    index++;
            } else if (check.require(result.size() < MAX_TOKENS, ERROR_LIMIT) && check.charge(1)) {
                result.add(token());
            }
        }
        return result;
    }

    static boolean isName(String name) {
        if (name.isEmpty() || name.length() > MAX_NAME_BYTES || !letter(name.charAt(0)))
            return false;
        for (int i = 1; i < name.length(); i++) {
            val c = name.charAt(i);
            if (!letter(c) && !isDecimalDigit(c))
                return false;
        }
        return true;
    }

    private Token token() {
        val start = index;
        val c     = source.charAt(index++);
        if (letter(c)) {
            while (letter(peek()) || isDecimalDigit(peek()))
                index++;
            check.require(index - start <= MAX_NAME_BYTES, ERROR_LIMIT);
            return new Token(Kind.NAME, source, start, index);
        }
        if (c == '-' || isDecimalDigit(c)) {
            number(c);
            check.require(index - start <= MAX_NUMBER_BYTES, ERROR_LIMIT);
            return new Token(Kind.NUMBER, source, start, index);
        }
        if (c == '"') {
            if (eat("\"\""))
                return new Token(Kind.STRING, block());
            return new Token(Kind.STRING, string());
        }
        if (c == '.' && eat(".."))
            return new Token(Kind.SYMBOL, "...");
        check.require("!$&():=@[]{|}".indexOf(c) >= 0, ERROR_SYNTAX);
        return new Token(Kind.SYMBOL, valueOf(c));
    }

    private boolean more() {
        return check.ok() && index < source.length();
    }

    private char peek() {
        return more() ? source.charAt(index) : '\0';
    }

    private boolean eat(String token) {
        if (!check.ok() || !source.startsWith(token, index))
            return false;
        index += token.length();
        return true;
    }

    private static boolean letter(char c) {
        return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean isDecimalDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private void number(char first) {
        var leading = first;
        if (first == '-') {
            if (!check.require(isDecimalDigit(peek()), ERROR_SYNTAX))
                return;
            leading = source.charAt(index++);
        }
        if (leading != '0')
            while (isDecimalDigit(peek()))
                index++;
        if (eat("."))
            digits();
        if (eat("E") || eat("e")) {
            if (peek() == '+' || peek() == '-')
                index++;
            digits();
        }
        check.require(!isDecimalDigit(peek()) && !letter(peek()) && peek() != '.', ERROR_SYNTAX);
    }

    private void digits() {
        check.require(isDecimalDigit(peek()), ERROR_SYNTAX);
        while (isDecimalDigit(peek()))
            index++;
    }

    private String string() {
        val result = new StringBuilder();
        while (more()) {
            val c = source.charAt(index++);
            if (c == '"')
                return result.toString();
            if (c == '\\' && more()) {
                val escape = source.charAt(index++);
                switch (escape) {
                case 'b'            -> result.append('\b');
                case 'f'            -> result.append('\f');
                case 'n'            -> result.append('\n');
                case 'r'            -> result.append('\r');
                case 't'            -> result.append('\t');
                case '"', '/', '\\' -> result.append(escape);
                case 'u'            -> unicode(result);
                default             -> check.require(false, ERROR_SYNTAX);
                }
            } else {
                check.require(c != '\r' && c != '\n', ERROR_SYNTAX);
                result.append(c);
            }
        }
        check.require(false, ERROR_SYNTAX);
        return "";
    }

    private int hex() {
        val c     = peek();
        val value = digit(c, 16);
        if (!check.require(c < 128 && value >= 0, ERROR_SYNTAX))
            return 0;
        index++;
        return value;
    }

    private int unit() {
        var value = 0;
        for (int i = 0; i < 4; i++)
            value = value * 16 + hex();
        return value;
    }

    private void unicode(StringBuilder result) {
        int value;
        if (eat("{")) {
            value = hex();
            while (more() && peek() != '}') {
                value = value * 16 + hex();
                check.require(isValidCodePoint(value), ERROR_SYNTAX);
            }
            check.require(eat("}"), ERROR_SYNTAX);
        } else {
            value = unit();
            if (isHighSurrogate((char) value) && eat("\\u")) {
                val low = (char) unit();
                check.require(isLowSurrogate(low), ERROR_SYNTAX);
                value = toCodePoint((char) value, low);
            }
        }
        if (check.require(value < 0xd800 || value > 0xdfff, ERROR_SYNTAX))
            result.appendCodePoint(value);
    }

    private String block() {
        val raw = new StringBuilder();
        while (more()) {
            if (eat(QUOTES))
                return dedent(raw.toString());
            if (eat("\\" + QUOTES))
                raw.append(QUOTES);
            else if (eat("\r")) {
                eat("\n");
                raw.append('\n');
            } else
                raw.append(source.charAt(index++));
        }
        check.require(false, ERROR_SYNTAX);
        return "";
    }

    private static String dedent(String raw) {
        val lines  = raw.split("\n", -1);
        var first  = lines.length;
        var last   = -1;
        var indent = Integer.MAX_VALUE;
        for (int i = 0; i < lines.length; i++) {
            val line   = lines[i];
            var spaces = 0;
            while (spaces < line.length() && (line.charAt(spaces) == ' ' || line.charAt(spaces) == '\t'))
                spaces++;
            if (spaces < line.length()) {
                first = min(first, i);
                last  = i;
                if (i > 0)
                    indent = min(indent, spaces);
            }
        }
        val result = new StringBuilder();
        for (int i = first; i <= last; i++) {
            if (i != first)
                result.append('\n');
            val line = lines[i];
            result.append(line, i == 0 ? 0 : min(indent, line.length()), line.length());
        }
        return result.toString();
    }
}
