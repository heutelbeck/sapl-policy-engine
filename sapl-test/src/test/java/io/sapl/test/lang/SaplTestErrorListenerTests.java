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
package io.sapl.test.lang;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.test.TestFailure.SyntaxDiagnostic;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.validation.SAPLTestSyntax;
import lombok.val;

@DisplayName("SaplTestErrorListener")
class SaplTestErrorListenerTests {

    @Test
    @DisplayName("a syntax error names its mistake in plain words, its line and its column counted from 1")
    void whenSyntaxErrorIsReportedThenItsColumnCountsFromOne() {
        val source = """
                requirement r {
                  scenario "s" when "alice" attempts "read" on "file" expect permit;
                }
                """;

        assertThat(listenerAfterParsing(source).getErrors()).containsExactly(
                SaplTestErrorListener.ERROR_SYNTAX.formatted(sharedSyntaxErrorsOf(source).getFirst().message(), 1, 13));
    }

    static Stream<Arguments> faultyDocuments() {
        return Stream.of(arguments("a character the lexer does not know", """
                requirement "r" { scenario "s" when "alice" attempts "read" ~ on "file" expect permit; }
                """), arguments("a bracket that is not closed", """
                requirement "r" { scenario "s" when "alice" attempts "read" on "file" expect permit;
                """), arguments("a mistake the parser refuses", """
                requirement "r" { scenario "s" when alice attempts "read" on "file" expect permit; }
                """), arguments("mistakes in two scenarios", """
                requirement "r" {
                  scenario "s" when "alice" attempts "read" on "file" expect allow;
                  scenario "t" when "alice" attempts "read" "file" expect permit;
                }
                """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faultyDocuments")
    @DisplayName("syntax errors carry the messages of the translation shared with the language server")
    void whenSyntaxErrorsThenTheyCarryTheSharedMessagesAtTheirPlaces(String description, String source) {
        val expected = sharedSyntaxErrorsOf(source).stream()
                .map(error -> new SyntaxDiagnostic(error.message(), error.start().line(), error.start().column()))
                .toList();

        assertThat(listenerAfterParsing(source).getDiagnostics()).isNotEmpty().isEqualTo(expected);
    }

    @Test
    @DisplayName("a valid document has no syntax errors")
    void whenDocumentIsValidThenThereAreNoErrors() {
        val listener = listenerAfterParsing("""
                requirement "r" { scenario "s" when "alice" attempts "read" on "file" expect permit; }
                """);

        assertThat(listener.hasErrors()).isFalse();
    }

    private static SaplTestErrorListener listenerAfterParsing(String document) {
        val lexer       = new SAPLTestLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLTestParser(tokenStream);
        val listener    = SaplTestErrorListener.attachTo(lexer, parser);
        tokenStream.fill();
        parser.saplTest();
        return listener;
    }

    static List<SyntaxError> sharedSyntaxErrorsOf(String document) {
        val lexer       = new SAPLTestLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLTestParser(tokenStream);
        val reporter    = SAPLTestSyntax.attachTo(lexer, parser);
        tokenStream.fill();
        parser.saplTest();
        return reporter.syntaxErrors();
    }

}
