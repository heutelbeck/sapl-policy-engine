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
package io.sapl.lsp.sapltest;

import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.lsp.core.ParsedDocument.ParseError;
import io.sapl.lsp.core.ParsedDocument.ValidationError;
import io.sapl.lsp.core.ParsedDocumentGuards;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.validation.SAPLTestSyntax;
import io.sapl.test.grammar.antlr.validation.SAPLTestValidator;
import lombok.val;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import io.sapl.compiler.document.DocumentCompiler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SAPLTest parsed document tests")
class SAPLTestParsedDocumentTests {

    private static final String TEST_URI = "file:///test.sapltest";

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("diagnostics in multiline strings mark the source range in UTF-16 code units")
    void whenStringSpansLinesThenMarkItsSourceRange(String description, String source, Position start, Position end) {
        val document    = new SAPLTestParsedDocument(TEST_URI, source);
        val diagnostics = new SAPLTestDiagnosticsProvider().provideDiagnostics(document);

        assertThat(diagnostics).extracting(Diagnostic::getRange).containsExactly(new Range(start, end));
    }

    static Stream<Arguments> whenStringSpansLinesThenMarkItsSourceRange() {
        return Stream.of(arguments("duplicate name", """
                requirement "r" {
                    scenario "a
                \uD83D\uDE00" when 1 attempts 2 on 3 expect permit;
                    scenario "a
                \uD83D\uDE00" when 4 attempts 5 on 6 expect deny;
                }
                """, new Position(3, 13), new Position(4, 3)),
                arguments("unterminated name at the end of the document", "requirement 'first\r\nlast\uD83D\uDE00",
                        new Position(0, 12), new Position(1, 6)),
                arguments("unknown escape", "requirement \"first\r\uD83D\uDE00\\q", new Position(1, 2),
                        new Position(1, 4)),
                arguments("incomplete unicode escape", "requirement \"first\n\uD83D\uDE00\\u12", new Position(1, 2),
                        new Position(1, 6)),
                arguments("escaped control",
                        "requirement \"first\n\uD83D\uDE00\\u202E\" { scenario 's' when 1 attempts 2 on 3 expect permit; }",
                        new Position(1, 2), new Position(1, 8)),
                arguments("raw control",
                        "requirement \"first\n\uD83D\uDE00\u202E\" { scenario 's' when 1 attempts 2 on 3 expect permit; }",
                        new Position(1, 2), new Position(1, 3)));
    }

    @Test
    @DisplayName("valid document parses without errors")
    void whenParseValidDocumentThenNoErrors() {
        val content = """
                requirement "Access Control" {
                    scenario "basic permit"
                        when "user" attempts "read" on "document"
                        expect permit;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getUri()).isEqualTo(TEST_URI);
        assertThat(document.getContent()).isEqualTo(content);
        assertThat(document.getParseTree()).isNotNull();
        assertThat(document.getSaplTestParseTree()).isNotNull();
        assertThat(document.getTokens()).isNotEmpty();
    }

    @Test
    @DisplayName("validation error is placed at the position of the protocol, counted from 0")
    void whenTestDefinitionHasValidationErrorThenItIsPlacedAtTheProtocolPosition() {
        val content = """
                requirement "A" {
                    scenario "s" when "u" attempts "r" on "d" expect permit;
                }
                requirement "A" {
                    scenario "t" when "u" attempts "r" on "d" expect permit;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        val error = new SAPLTestValidator().validate(document.getSaplTestParseTree()).getFirst();
        assertThat(document.getValidationErrors())
                .containsExactly(new ValidationError(4, 12, error.message(), "\"A\""));
    }

    @Test
    @DisplayName("document with syntax error has parse errors")
    void whenParseDocumentWithSyntaxErrorThenHasParseErrors() {
        val content = """
                requirement "Test" {
                    scenario "Missing closing brace"
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("document with mocks parses successfully")
    void whenParseDocumentWithMocksThenParsesSuccessfully() {
        val content = """
                requirement "Mock Test" {
                    given
                        - document "testPolicy"
                        - function test.func() maps to "value"
                    scenario "with mocks"
                        when "user" attempts "read" on "doc"
                        expect permit;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getParseTree()).isNotNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "regex", "regex; }", "length", "length; }" })
    @DisplayName("a missing matcher argument produces only syntax errors")
    void whenMatcherArgumentIsMissingThenOnlySyntaxErrors(String matcher) {
        val content = """
                requirement "r" {
                    scenario "s" when 1 attempts 2 on 3
                        expect decision with resource matching text with MATCHER
                """.replace("MATCHER", matcher);

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.getParseErrors()).isNotEmpty();
        assertThat(document.getValidationErrors()).isEmpty();
    }

    @Test
    @DisplayName("missing scenario names are not duplicate names")
    void whenScenarioNamesAreMissingThenOnlySyntaxErrors() {
        val document = new SAPLTestParsedDocument(TEST_URI, """
                requirement "r" {
                    scenario when 1 attempts 2 on 3 expect permit;
                    scenario when 4 attempts 5 on 6 expect deny;
                }
                """);

        assertThat(document.getParseErrors()).isNotEmpty();
        assertThat(document.getValidationErrors()).isEmpty();
    }

    @Test
    @DisplayName("document with expectations parses successfully")
    void whenParseDocumentWithExpectationsThenParsesSuccessfully() {
        val content = """
                requirement "Expectation Test" {
                    scenario "complex expectations"
                        when "user" attempts "read" on "doc"
                        expect decision is permit, with resource matching object;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("getTokens returns all tokens")
    void whenGetTokensThenReturnsAllTokens() {
        val content = """
                requirement "Simple" {
                    scenario "test"
                        when "x" attempts "y" on "z"
                        expect permit;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);
        val tokens   = document.getTokens();

        assertThat(tokens).isNotEmpty();
        assertThat(tokens.stream().map(Token::getText)).contains("requirement", "scenario", "when", "expect", "permit");
    }

    @Test
    @DisplayName("document with stream expectation parses successfully")
    void whenParseDocumentWithStreamExpectationThenParsesSuccessfully() {
        val content = """
                requirement "Stream Test" {
                    given
                        - document "testPolicy"
                        - attribute "timeMock" <time.now> emits "initial"
                    scenario "streaming test"
                        when "user" attempts "read" on "doc"
                        expect
                            - permit once
                        then
                            - attribute "timeMock" emits "changed"
                        expect
                            - deny once;
                }
                """;

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("oversized document reports error and does not crash")
    void whenDocumentExceedsMaxSizeThenReportsErrorAndDoesNotCrash() {
        val content = "a".repeat(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES + 1);

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("bidirectional control character reports an error diagnostic")
    void whenTrojanSourceCharacterThenReportsErrorDiagnostic() {
        val content = "requirement \u202E\"x\" {}";

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("a raw control and an independent invalid escape are each reported once")
    void whenRawAndEscapedControlsThenReportBoth() {
        val document = new SAPLTestParsedDocument(TEST_URI, """
                requirement "\u202E" {
                    scenario "\\u2069" when 1 attempts 2 on 3 expect permit;
                }
                """);

        assertThat(document.getParseErrors()).extracting(ParseError::offendingSymbol).containsExactly("\u202E");
        assertThat(document.getValidationErrors()).extracting(ValidationError::offendingText)
                .containsExactly("\\u2069");
    }

    @Test
    @DisplayName("nesting beyond the limit of the test parser is reported without parsing")
    void whenNestingExceedsTheTestParserLimitThenReportsNestingTooDeep() {
        val atLimit = new SAPLTestParsedDocument(TEST_URI, nestedTest(SAPLTestParsedDocument.MAX_NESTING_DEPTH));
        val beyond  = new SAPLTestParsedDocument(TEST_URI, nestedTest(SAPLTestParsedDocument.MAX_NESTING_DEPTH + 1));

        assertThat(atLimit.hasErrors()).isFalse();
        assertThat(beyond.getParseErrors())
                .containsExactly(ParsedDocumentGuards.nestingTooDeep(SAPLTestParsedDocument.MAX_NESTING_DEPTH));
    }

    @Test
    @DisplayName("a syntax error after lines that end with a carriage return is reported on its line")
    void whenLinesEndWithCarriageReturnThenTheSyntaxErrorIsOnItsLine() {
        val content = "requirement \"r\" {\r  scenario \"s\"\r    when \"alice\" attempts \"read\" on \"file\"\r    expect allow;\r}";

        assertThat(new SAPLTestParsedDocument(TEST_URI, content).getParseErrors())
                .extracting(ParseError::line, ParseError::charPositionInLine).containsExactly(tuple(4, 11));
    }

    @Test
    @DisplayName("a syntax error names its column in UTF-16 code units, as the clients count it, also after characters beyond the Basic Multilingual Plane")
    void whenLineHoldsCharacterBeyondTheBasicMultilingualPlaneThenTheColumnCountsCodeUnits() {
        val content = "requirement \"\uD83D\uDE00\" { scenario \"s\" when \"alice\" attempts \"read\" on \"file\" expect allow; }";

        assertThat(new SAPLTestParsedDocument(TEST_URI, content).getParseErrors())
                .extracting(ParseError::line, ParseError::charPositionInLine).containsExactly(tuple(1, 78));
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
    @DisplayName("syntax errors carry the messages of the translation shared with the test runner")
    void whenSyntaxErrorsThenReportsTheSharedMessagesAtTheirPlaces(String description, String content) {
        val expected = sharedSyntaxErrorsOf(content).stream()
                .map(e -> new ParseError(e.line(), e.column() - 1, e.message(), e.offendingText())).toList();

        assertThat(new SAPLTestParsedDocument(TEST_URI, content).getParseErrors()).isNotEmpty().isEqualTo(expected);
    }

    private static List<SyntaxError> sharedSyntaxErrorsOf(String document) {
        val lexer       = new SAPLTestLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLTestParser(tokenStream);
        val reporter    = SAPLTestSyntax.attachTo(lexer, parser);
        tokenStream.fill();
        parser.saplTest();
        return reporter.syntaxErrors();
    }

    // The braces of the requirement are the first level of nesting.
    private static String nestedTest(int depth) {
        return "requirement \"x\" { scenario \"s\" when \"u\" attempts \"r\" on " + "[".repeat(depth - 1) + "1"
                + "]".repeat(depth - 1) + " expect permit; }";
    }

    @Test
    @DisplayName("deeply nested input does not crash the parser")
    void whenDeeplyNestedInputThenDoesNotCrash() {
        val depth   = 100_000;
        val content = "requirement \"x\" { scenario \"s\" when \"u\" attempts \"r\" on " + "(".repeat(depth) + "\"d\""
                + ")".repeat(depth) + " expect permit; }";

        val document = new SAPLTestParsedDocument(TEST_URI, content);

        assertThat(document).isNotNull();
        assertThat(document.hasErrors()).isTrue();
    }

}
