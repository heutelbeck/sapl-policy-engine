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
package io.sapl.schema;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("URI references of RFC 3986")
class UriReferenceTests {
    private static final String ACCEPT   = "accept";
    private static final String CASES    = "/uri-references.cases";
    private static final String REFUSE   = "refuse";
    private static final int    LONG_RUN = 1_000_000;

    @MethodSource("cases")
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("Each case of the shared case file gets the verdict of the grammar")
    void whenCheckedThenVerdictOfGrammar(String verdict, String escapedInput, String input) {
        assertThat(UriReference.accepts(input)).isEqualTo(ACCEPT.equals(verdict));
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("An accepted reference reports where its fragment starts, a refused one reports the refusal")
    void whenCheckedThenFragmentStartOrRefusal(String verdict, String escapedInput, String input) {
        assertThat(UriReference.fragmentStart(input)).isEqualTo(expectedFragmentStart(verdict, input));
    }

    @ParameterizedTest(name = "{index}")
    @DisplayName("A text with an unpaired surrogate is refused")
    @ValueSource(strings = { "/\uD800", "/\uDC00", "?\uDBFF", "#\uDFFF", "#\uDC00\uD800" })
    void whenUnpairedSurrogateThenRefused(String input) {
        assertThat(UriReference.accepts(input)).isFalse();
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("A reference of a million characters gets its verdict")
    void whenLongReferenceThenVerdictOfGrammar(String description, String input, boolean expected) {
        assertThat(UriReference.accepts(input)).isEqualTo(expected);
    }

    static Stream<Arguments> whenLongReferenceThenVerdictOfGrammar() {
        val run = "a".repeat(LONG_RUN);
        return Stream.of(arguments("long path", "/" + run, true), arguments("long scheme", run + ":", true),
                arguments("long first segment", run, true),
                arguments("long first segment with colon", run + "/:", true),
                arguments("long first segment ending with a colon", run + "a_:", false),
                arguments("long host", "//" + run, true),
                arguments("long userinfo", "//" + run + ":" + run + "@h", true),
                arguments("long port", "//h:" + "8".repeat(LONG_RUN), true),
                arguments("long fragment ending with a space", "#" + run + " ", false),
                arguments("long run of percent escapes", "/" + "%41".repeat(LONG_RUN), true),
                arguments("long IPv6 address", "//[" + "1:".repeat(LONG_RUN) + "1]", false));
    }

    static Stream<Arguments> cases() throws IOException {
        val stream = Objects.requireNonNull(UriReferenceTests.class.getResourceAsStream(CASES));
        try (val reader = new BufferedReader(new InputStreamReader(stream, UTF_8))) {
            return reader.lines().filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .map(UriReferenceTests::toCase).toList().stream();
        }
    }

    private static Arguments toCase(String line) {
        val separator = line.indexOf(' ');
        val verdict   = separator < 0 ? line : line.substring(0, separator);
        val escaped   = separator < 0 ? "" : line.substring(separator + 1);
        if (!ACCEPT.equals(verdict) && !REFUSE.equals(verdict)) {
            throw new IllegalArgumentException("The case has no verdict: " + line);
        }
        return arguments(verdict, escaped, unescape(escaped));
    }

    private static String unescape(String escaped) {
        val text  = new StringBuilder();
        var index = 0;
        while (index < escaped.length()) {
            if (escaped.startsWith("\\\\", index)) {
                text.append('\\');
                index += 2;
            } else if (escaped.startsWith("\\u{", index)) {
                val end = escaped.indexOf('}', index);
                text.appendCodePoint(Integer.parseInt(escaped.substring(index + 3, end), 16));
                index = end + 1;
            } else if (escaped.charAt(index) == '\\') {
                throw new IllegalArgumentException("The case has an unknown escape: " + escaped);
            } else {
                text.append(escaped.charAt(index));
                index++;
            }
        }
        return text.toString();
    }

    private static int expectedFragmentStart(String verdict, String input) {
        if (REFUSE.equals(verdict)) {
            return UriReference.REFUSED;
        }
        val numberSign = input.indexOf('#');
        return numberSign < 0 ? input.length() : numberSign;
    }
}
