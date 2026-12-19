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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CommonToken;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.lsp.core.TokenPositions.LinePart;
import lombok.val;

@DisplayName("lines and columns of a document")
class DocumentLinesTests {

    /** A character beyond the Basic Multilingual Plane, two UTF-16 code units. */
    private static final String WIDE = "\uD83D\uDE00";

    @Nested
    @DisplayName("the lines of a document")
    class Lines {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
                a line feed                  | a\\nb
                a carriage return            | a\\rb
                a carriage return and a feed | a\\r\\nb
                """)
        @DisplayName("end at a carriage return, a line feed and both together")
        void whenLineBreakEndsLineThenTheLinesExcludeIt(String lineBreak, String content) {
            val lines = DocumentLines.of(content.translateEscapes());
            assertThat(List.of(lines.lineCount(), lines.line(0), lines.line(1), lines.end())).containsExactly(2, "a",
                    "b", new Position(1, 1));
        }

        @Test
        @DisplayName("of an empty document are one empty line")
        void whenDocumentIsEmptyThenItHasOneEmptyLine() {
            val lines = DocumentLines.of("");
            assertThat(List.of(lines.lineCount(), lines.line(0), lines.end())).containsExactly(1, "",
                    new Position(0, 0));
        }

        @Test
        @DisplayName("after a final line break include an empty last line")
        void whenDocumentEndsInLineBreakThenTheLastLineIsEmpty() {
            val lines = DocumentLines.of("a\r\n");
            assertThat(List.of(lines.lineCount(), lines.line(1), lines.end())).containsExactly(2, "",
                    new Position(1, 0));
        }

        @Test
        @DisplayName("beyond the last are empty")
        void whenLineIsBeyondTheLastThenItIsEmpty() {
            assertThat(DocumentLines.of("a").line(3)).isEmpty();
        }

    }

    @Nested
    @DisplayName("the offset of a position")
    class Offsets {

        @ParameterizedTest(name = "{0}")
        @MethodSource("offsets")
        @DisplayName("counts the UTF-16 code units before it")
        void whenPositionIsGivenThenItsOffsetCountsTheCodeUnitsBefore(String description, Position position,
                int expected) {
            assertThat(DocumentLines.of(WIDE + "a\r\nb").offsetOf(position)).isEqualTo(expected);
        }

        static Stream<Arguments> offsets() {
            return Stream.of(arguments("after the wide character", new Position(0, 2), 2),
                    arguments("at the end of the first line", new Position(0, 3), 3),
                    arguments("beyond the end of the first line", new Position(0, 9), 3),
                    arguments("at the start of the second line", new Position(1, 0), 5),
                    arguments("beyond the last line", new Position(5, 0), 6));
        }

    }

    @Nested
    @DisplayName("the positions of a token")
    class Tokens {

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokenPositions")
        @DisplayName("end after the last character and include only nonempty parts on each line")
        void whenTokenSpansLinesThenItEndsOnItsLastLine(String description, String text, int column, Position end,
                List<LinePart> parts) {
            val token = new CommonToken(0, text);
            token.setLine(1);
            token.setCharPositionInLine(column);
            assertThat(token).extracting(TokenPositions::end, TokenPositions::linePartsOf).containsExactly(end, parts);
        }

        static Stream<Arguments> tokenPositions() {
            val split = List.of(new LinePart(0, 3, 4), new LinePart(1, 0, 4));
            return Stream.of(
                    arguments("on one line", "/* a */", 3, new Position(0, 10), List.of(new LinePart(0, 3, 7))),
                    arguments("over a line feed", "/* a\nb */", 3, new Position(1, 4), split),
                    arguments("over a carriage return", "/* a\rb */", 3, new Position(1, 4), split),
                    arguments("over a carriage return and a feed", "/* a\r\nb */", 3, new Position(1, 4), split),
                    arguments("over an empty line", "/*\n\n*/", 3, new Position(2, 2),
                            List.of(new LinePart(0, 3, 2), new LinePart(2, 0, 2))),
                    arguments("ending in a line break", "a\r\n", 3, new Position(1, 0), List.of(new LinePart(0, 3, 1))),
                    arguments("empty", "", 3, new Position(0, 3), List.of()),
                    arguments("with a Unicode line separator", "a\u2028b", 3, new Position(0, 6),
                            List.of(new LinePart(0, 3, 3))),
                    arguments("with a wide character", "\"" + WIDE + "\"", 0, new Position(0, 4),
                            List.of(new LinePart(0, 0, 4))));
        }

    }

}
