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
import static io.sapl.compiler.util.TrojanSourceUtil.ERROR_BIDIRECTIONAL_CONTROL;
import static io.sapl.compiler.util.TrojanSourceUtil.ERROR_TOO_MANY_PROBLEMS;
import static io.sapl.compiler.util.TrojanSourceUtil.bidirectionalControlErrors;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.apache.commons.io.IOUtils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.ValidationError;
import lombok.val;

@DisplayName("Bidirectional control characters of a document")
class TrojanSourceUtilTests {

    private static final char LRE = '\u202A';
    private static final char RLE = '\u202B';
    private static final char PDF = '\u202C';
    private static final char LRO = '\u202D';
    private static final char RLO = '\u202E';
    private static final char LRI = '\u2066';
    private static final char RLI = '\u2067';
    private static final char FSI = '\u2068';
    private static final char PDI = '\u2069';

    @Test
    @DisplayName("a document without them has no error")
    void whenDocumentHoldsNoBidirectionalControlThenThereIsNoError() {
        assertThat(bidirectionalControlErrors("policy \"test\" permit // \u200E \u2029 \uD83D\uDE00")).isEmpty();
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("bidirectionalControls")
    @DisplayName("each one is an error that names the character")
    void whenDocumentHoldsBidirectionalControlThenTheErrorNamesIt(char control, String name) {
        val errors = bidirectionalControlErrors("policy \"te" + control + "st\" permit");
        assertThat(errors)
                .containsExactly(new ValidationError("bidirectional-control-character", new SourcePosition(1, 11),
                        new SourcePosition(1, 12), ERROR_BIDIRECTIONAL_CONTROL.formatted((int) control, name)));
    }

    static Stream<Arguments> bidirectionalControls() {
        return Stream.of(arguments('\u202A', "left-to-right embedding"), arguments('\u202B', "right-to-left embedding"),
                arguments('\u202C', "pop directional formatting"), arguments('\u202D', "left-to-right override"),
                arguments('\u202E', "right-to-left override"), arguments('\u2066', "left-to-right isolate"),
                arguments('\u2067', "right-to-left isolate"), arguments('\u2068', "first strong isolate"),
                arguments('\u2069', "pop directional isolate"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            a line feed                  | policy "p"\\npermit "\u202E"
            a carriage return            | policy "p"\\rpermit "\u202E"
            a carriage return and a feed | policy "p"\\r\\npermit "\u202E"
            """)
    @DisplayName("a carriage return, a line feed and both together each end a line, as the parser counts them")
    void whenLinesEndInAnyLineBreakThenTheErrorIsReportedOnTheLineTheParserCounts(String lineBreak, String document) {
        assertThat(bidirectionalControlErrors(document.translateEscapes()))
                .extracting(e -> e.start().line(), e -> e.start().column()).containsExactly(tuple(2, 9));
    }

    @Test
    @DisplayName("every one is reported at its line and its column, counted in characters from 1")
    void whenDocumentHoldsSeveralBidirectionalControlsThenEachIsReportedWhereItStands() {
        val errors = bidirectionalControlErrors("policy \"p\"\npermit\n    true; // \uD83D\uDE00\u2067admin\u2069");
        assertThat(errors).extracting(e -> e.start().line(), e -> e.start().column()).containsExactly(tuple(3, 15),
                tuple(3, 21));
    }

    @Test
    @DisplayName("after the most problems a report holds, a notice says that the report stops")
    void whenDocumentHoldsMoreBidirectionalControlsThanAreReportedThenANoticeFollows() {
        val errors = bidirectionalControlErrors("// " + "\u202E".repeat(MAX_REPORTED_PROBLEMS + 1));
        assertThat(errors).hasSize(MAX_REPORTED_PROBLEMS + 1).last()
                .isEqualTo(new ValidationError("too-many-problems", new SourcePosition(1, MAX_REPORTED_PROBLEMS + 4),
                        new SourcePosition(1, MAX_REPORTED_PROBLEMS + 5),
                        ERROR_TOO_MANY_PROBLEMS.formatted(MAX_REPORTED_PROBLEMS)));
    }

    @Nested
    @DisplayName("guardInputStream")
    class GuardInputStreamTests {

        @Test
        @DisplayName("passes through valid input unchanged")
        void whenValidInputThenPassesThrough() throws Exception {
            val valid  = "policy \"test\" permit";
            val stream = TrojanSourceUtil
                    .guardInputStream(new ByteArrayInputStream(valid.getBytes(StandardCharsets.UTF_8)));

            assertThat(IOUtils.toString(stream, StandardCharsets.UTF_8)).isEqualTo(valid);
        }

        @ParameterizedTest(name = "detects {0} in stream")
        @DisplayName("detects trojan source characters in stream")
        @ValueSource(chars = { LRE, RLE, PDF, LRO, RLO, LRI, RLI, FSI, PDI })
        void whenTrojanCharacterInStreamThenThrows(char trojanChar) {
            val malicious = "policy \"te" + trojanChar + "st\" permit";
            val stream    = TrojanSourceUtil
                    .guardInputStream(new ByteArrayInputStream(malicious.getBytes(StandardCharsets.UTF_8)));

            assertThatThrownBy(() -> IOUtils.toString(stream, StandardCharsets.UTF_8))
                    .isInstanceOf(SaplCompilerException.class).hasMessage(TrojanSourceUtil.ERROR_TROJAN_SOURCE);
        }

        @Test
        @Timeout(10)
        @DisplayName("handles large input efficiently")
        void whenLargeInputThenCompletesInTime() {
            val large  = "*".repeat(10_000_000);
            val stream = TrojanSourceUtil
                    .guardInputStream(new ByteArrayInputStream(large.getBytes(StandardCharsets.UTF_8)));

            assertThatCode(() -> IOUtils.toString(stream, StandardCharsets.UTF_8)).doesNotThrowAnyException();
        }
    }
}
