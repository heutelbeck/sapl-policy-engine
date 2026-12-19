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
package io.sapl.lsp.sapl;

import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import lombok.val;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.lsp.core.ParsedDocument.ParseError;
import io.sapl.lsp.core.ParsedDocumentGuards;

@DisplayName("SAPLParsedDocument")
class SAPLParsedDocumentTests {

    @Test
    @DisplayName("when valid policy then parses without errors")
    void whenValidPolicyThenParsesWithoutErrors() {
        val content = """
                policy "test"
                permit
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getParseTree()).isNotNull();
        assertThat(document.getTokens()).isNotEmpty();
    }

    @Test
    @DisplayName("when syntax error then captures parse error")
    void whenSyntaxErrorThenCapturesParseError() {
        val content = """
                policy
                permit
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("a syntax error after lines that end with a carriage return is reported on its line")
    void whenLinesEndWithCarriageReturnThenTheSyntaxErrorIsOnItsLine() {
        val document = new SAPLParsedDocument("test.sapl", "policy \"p\"\rpermit\r    action = \"read\";");

        assertThat(document.getParseErrors()).extracting(ParseError::line, ParseError::charPositionInLine)
                .containsExactly(tuple(3, 11));
    }

    @Test
    @DisplayName("a syntax error names its column in UTF-16 code units, as the clients count it, also after characters beyond the Basic Multilingual Plane")
    void whenLineHoldsCharacterBeyondTheBasicMultilingualPlaneThenTheColumnCountsCodeUnits() {
        val document = new SAPLParsedDocument("test.sapl", "policy \"\uD83D\uDE00\" permit subject.a = 1;");

        assertThat(document.getParseErrors()).extracting(ParseError::line, ParseError::charPositionInLine)
                .containsExactly(tuple(1, 29));
    }

    @Test
    @DisplayName("when lazy operator in condition then parses successfully")
    void whenLazyOperatorInConditionThenParsesSuccessfully() {
        // The eager and the lazy forms of AND and OR are treated identically. There is no validation error.
        val content = """
                policy "test"
                permit
                  subject == "admin" || action == "read";
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("when policy set then parses successfully")
    void whenPolicySetThenParsesSuccessfully() {
        // Note: Policy body statements require trailing semicolons
        val content = """
                set "test policies"
                first or abstain

                policy "policy 1"
                permit
                  subject == "admin";

                policy "policy 2"
                deny
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
        assertThat(document.getParseTree()).isNotNull();
    }

    @Test
    @DisplayName("when policy with body then parses successfully")
    void whenPolicyWithBodyThenParsesSuccessfully() {
        // Policy body statements require trailing semicolons
        val content = """
                policy "complex policy"
                permit
                  action == "read";
                  var user = subject.name;
                  user == "admin";
                obligation "log access"
                advice "consider caching"
                transform { "allowed": true }
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("when attribute in schema expression then captures validation error")
    void whenAttributeInSchemaExpressionThenCapturesValidationError() {
        // Attributes are not allowed in schema expressions
        val content = """
                subject schema <time.now>
                policy "test"
                permit
                """;

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.getValidationErrors()).first()
                .satisfies(error -> assertThat(error.message()).isEqualTo(ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA));
    }

    @Test
    @DisplayName("when document exceeds max size then reports error and does not crash")
    void whenDocumentExceedsMaxSizeThenReportsErrorAndDoesNotCrash() {
        val content = "a".repeat(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES + 1);

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("when trojan source character then reports error diagnostic")
    void whenTrojanSourceCharacterThenReportsErrorDiagnostic() {
        val content = "policy \u202E\"test\" permit";

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document.hasErrors()).isTrue();
        assertThat(document.getParseErrors()).isNotEmpty();
    }

    @Test
    @DisplayName("when nesting exceeds the limit of the compiler then reports it without parsing")
    void whenNestingExceedsTheCompilerLimitThenReportsNestingTooDeep() {
        val atLimit = new SAPLParsedDocument("test.sapl", nestedPolicy(DocumentCompiler.MAX_NESTING_DEPTH));
        val beyond  = new SAPLParsedDocument("test.sapl", nestedPolicy(DocumentCompiler.MAX_NESTING_DEPTH + 1));

        assertThat(atLimit.hasErrors()).isFalse();
        assertThat(beyond.getParseErrors())
                .containsExactly(ParsedDocumentGuards.nestingTooDeep(DocumentCompiler.MAX_NESTING_DEPTH));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faultyDocuments")
    @DisplayName("when syntax errors then reports the messages of the translation shared with the compiler")
    void whenSyntaxErrorsThenReportsTheSharedMessagesAtTheirPlaces(String description, String content) {
        val expected = sharedSyntaxErrorsOf(content).stream()
                .map(e -> new ParseError(e.line(), e.column() - 1, e.message(), e.offendingText())).toList();

        assertThat(new SAPLParsedDocument("test.sapl", content).getParseErrors()).isNotEmpty().isEqualTo(expected);
    }

    static Stream<Arguments> faultyDocuments() {
        return Stream.of(arguments("a character the lexer does not know", "policy \"p\" permit subject.a ~ 1;"),
                arguments("a bracket that is not closed", "policy \"p\" permit (subject.a == 1"),
                arguments("a mistake the parser refuses", "policy p permit"),
                arguments("mistakes in two statements", """
                        policy "p" permit
                          subject.a = 1;
                          action.b == ;
                        """));
    }

    private static List<SyntaxError> sharedSyntaxErrorsOf(String document) {
        val lexer       = new SAPLLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLParser(tokenStream);
        val reporter    = SyntaxErrorReporter.attachTo(lexer, parser);
        tokenStream.fill();
        parser.sapl();
        return reporter.syntaxErrors();
    }

    private static String nestedPolicy(int depth) {
        return "policy \"test\" permit " + "(".repeat(depth) + "true" + ")".repeat(depth) + ";";
    }

    @Test
    @DisplayName("when deeply nested expression then does not crash")
    void whenDeeplyNestedExpressionThenDoesNotCrash() {
        val depth   = 100_000;
        val content = "policy \"test\" permit " + "(".repeat(depth) + "true" + ")".repeat(depth);

        val document = new SAPLParsedDocument("test.sapl", content);

        assertThat(document).isNotNull();
        assertThat(document.hasErrors()).isTrue();
    }

}
