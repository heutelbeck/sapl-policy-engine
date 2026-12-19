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

import static io.sapl.compiler.document.DocumentCompiler.MAX_REPORTED_PROBLEMS;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.Token;
import org.jspecify.annotations.NonNull;

import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.ValidationError;
import lombok.NoArgsConstructor;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Finds the bidirectional control characters of a document.
 * <p>
 * Embedding, override and isolate controls can make a document display
 * differently from how it is evaluated, the trojan source attack. A document
 * that holds one is refused before it is parsed, with an error at each of them.
 * The stream of a test definition is guarded while it is read.
 *
 * @see <a href="https://trojansource.codes/">Trojan Source</a>
 */
@UtilityClass
public class TrojanSourceUtil {

    static final String ERROR_BIDIRECTIONAL_CONTROL = "Bidirectional control character. The character U+%04X (%s) can make a document display differently from how it is evaluated. Remove it.";
    static final String ERROR_TOO_MANY_PROBLEMS     = "Too many problems. Only the first %s problems are reported. Resolve them and check the document again.";
    static final String ERROR_TROJAN_SOURCE         = "Illegal bidirectional unicode control characters detected. This is indicative of a potential trojan source attack.";

    /**
     * The errors of the bidirectional control characters of a document, one at
     * each, with its line and its column counted in characters from 1. A
     * carriage return, a line feed and both together each end a line. After
     * {@link io.sapl.compiler.document.DocumentCompiler#MAX_REPORTED_PROBLEMS}
     * errors, a notice at the next one says that the report stops.
     *
     * @param source the text of the document
     * @return the errors, empty if the document holds no such character
     */
    public static List<ValidationError> bidirectionalControlErrors(String source) {
        return controls(source, SourcePosition.START, false);
    }

    /**
     * @param source the text of the document
     * @return errors at raw controls in one-based UTF-16 columns
     */
    public static List<ValidationError> bidirectionalControlErrorsInCodeUnits(String source) {
        return controls(source, SourcePosition.START, true);
    }

    /**
     * @param token a string literal
     * @return errors at raw controls in the document units of the token
     */
    public static List<ValidationError> bidirectionalControlErrors(Token token) {
        val text = token.getText();
        return controls(text, SourcePosition.startOf(token),
                text.length() == token.getStopIndex() - token.getStartIndex() + 1);
    }

    private static List<ValidationError> controls(String source, SourcePosition start, boolean codeUnits) {
        val errors = new ArrayList<ValidationError>();
        var line   = start.line();
        var column = start.column();
        var offset = 0;
        while (offset < source.length()) {
            val codePoint = source.codePointAt(offset);
            offset += Character.charCount(codePoint);
            val beforeLineFeed = codePoint == '\r' && offset < source.length() && source.charAt(offset) == '\n';
            if (!beforeLineFeed && (codePoint == '\n' || codePoint == '\r')) {
                line++;
                column = 1;
                continue;
            }
            val name = nameOf(codePoint);
            if (name != null) {
                val at  = new SourcePosition(line, column);
                val end = new SourcePosition(line, column + 1);
                if (errors.size() == MAX_REPORTED_PROBLEMS) {
                    errors.add(new ValidationError("too-many-problems", at, end,
                            ERROR_TOO_MANY_PROBLEMS.formatted(MAX_REPORTED_PROBLEMS)));
                    return errors;
                }
                errors.add(new ValidationError("bidirectional-control-character", at, end,
                        ERROR_BIDIRECTIONAL_CONTROL.formatted(codePoint, name)));
            }
            column += codeUnits ? Character.charCount(codePoint) : 1;
        }
        return errors;
    }

    /**
     * The Unicode name of a bidirectional embedding, override or isolate control
     * in lower case, or null for any other character.
     */
    private static String nameOf(int codePoint) {
        return switch (codePoint) {
        case '\u202A' -> "left-to-right embedding";
        case '\u202B' -> "right-to-left embedding";
        case '\u202C' -> "pop directional formatting";
        case '\u202D' -> "left-to-right override";
        case '\u202E' -> "right-to-left override";
        case '\u2066' -> "left-to-right isolate";
        case '\u2067' -> "right-to-left isolate";
        case '\u2068' -> "first strong isolate";
        case '\u2069' -> "pop directional isolate";
        default       -> null;
        };
    }

    /**
     * Wraps an input stream to detect trojan source characters during reading.
     *
     * @param source the input stream to wrap
     * @return a guarded input stream that throws on trojan source detection
     */
    public static InputStream guardInputStream(InputStream source) {
        return new TrojanSourceGuardInputStream(source);
    }

    private static class TrojanSourceGuardInputStream extends InputStream {

        private static final int EOF = -1;

        private final InputStream                  source;
        private final ByteSequenceValidationBuffer buffer = new ByteSequenceValidationBuffer();

        TrojanSourceGuardInputStream(InputStream source) {
            this.source = source;
        }

        @Override
        public int read() throws IOException {
            int b = source.read();
            checkByte(b);
            return b;
        }

        @Override
        public int read(byte @NonNull [] b, int off, int len) throws IOException {
            int numberOfBytesRead = source.read(b, off, len);
            if (numberOfBytesRead == EOF) {
                return EOF;
            }
            for (int i = off; i < off + numberOfBytesRead; i++) {
                checkByte(Byte.toUnsignedInt(b[i]));
            }
            return numberOfBytesRead;
        }

        private void checkByte(int b) {
            buffer.addByte(b);
            if (buffer.illegalCharacterDetected()) {
                throw new SaplCompilerException(ERROR_TROJAN_SOURCE);
            }
        }

        @NoArgsConstructor
        private static class ByteSequenceValidationBuffer {

            static final int BUFFER_SIZE = 3;

            private final int[] buffer       = new int[BUFFER_SIZE];
            private int         currentIndex = 0;

            void addByte(int b) {
                buffer[currentIndex] = b;
                currentIndex         = (currentIndex + 1) % BUFFER_SIZE;
            }

            // Embeddings/overrides U+202A..U+202E: 0xE2, 0x80, 0xAA..0xAE
            // Isolates U+2066..U+2069: 0xE2, 0x81, 0xA6..0xA9
            boolean illegalCharacterDetected() {
                if (buffer[currentIndex] != 0xE2) {
                    return false;
                }
                int second = buffer[(currentIndex + 1) % BUFFER_SIZE];
                int third  = buffer[(currentIndex + 2) % BUFFER_SIZE];
                if (second == 0x80) {
                    return third >= 0xAA && third <= 0xAE;
                }
                if (second == 0x81) {
                    return third >= 0xA6 && third <= 0xA9;
                }
                return false;
            }
        }
    }
}
