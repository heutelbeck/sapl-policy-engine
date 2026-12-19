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
package io.sapl.test.grammar.antlr.validation;

import static io.sapl.test.grammar.antlr.validation.SAPLTestSyntaxErrorMessages.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.grammar.antlr.validation.Problem;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import lombok.val;

@DisplayName("Syntax errors of SAPLtest documents")
class SAPLTestSyntaxErrorTests {

    /**
     * Stands for a message of the lexer or of the checks on brackets, which
     * SAPLtest shares with SAPL. Their texts are proven with SAPL documents. Here
     * only their place is.
     */
    private static final Problem SHARED_MESSAGE = null;

    private static final Path VALID_DOCUMENTS = Path.of("src/test/resources/sapltest/valid");

    private static final Pattern WORDING_OF_THE_PARSER_GENERATOR = Pattern.compile(
            "mismatched input|no viable alternative|extraneous input|token recognition error|expecting|<EOF>|missing .* at '|\\bSTRING\\b|\\bNUMBER\\b|\\bINT\\b|\\bID\\b");

    static Stream<Arguments> faultyDocuments() {
        return Stream.of(arguments("an empty document", "", ERROR_EMPTY_DOCUMENT, 1, 1),
                arguments("a scenario without requirement",
                        "scenario \"s\" when \"a\" attempts \"b\" on \"c\" expect permit;", ERROR_MISSING_REQUIREMENT,
                        1, 1),
                arguments("a scenario after its requirement",
                        "requirement \"r\" { scenario \"s\" when \"a\" attempts \"b\" on \"c\" expect permit; }\nscenario \"t\" when \"a\" attempts \"b\" on \"c\" expect permit;",
                        ERROR_SCENARIO_OUTSIDE_REQUIREMENT, 2, 1),
                arguments("an unquoted requirement name",
                        "requirement r {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_REQUIREMENT_NAME.formatted("r"), 1, 13),
                arguments("a requirement without name",
                        "requirement {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_REQUIREMENT_NAME, 1, 1),
                arguments("a requirement without braces",
                        "requirement \"r\"\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;",
                        ERROR_MISSING_REQUIREMENT_BRACE.formatted("\"r\""), 1, 13),
                arguments("an empty requirement", "requirement \"r\" {\n}", ERROR_EMPTY_REQUIREMENT, 1, 17),
                arguments("a requirement inside a requirement",
                        "requirement \"r\" {\n  requirement \"q\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}\n}",
                        ERROR_NESTED_REQUIREMENT, 2, 3),
                arguments("an unquoted scenario name",
                        "requirement \"r\" {\n  scenario s\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_SCENARIO_NAME.formatted("s"), 2, 12),
                arguments("a scenario without name",
                        "requirement \"r\" {\n  scenario\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_SCENARIO_NAME, 2, 3),
                arguments("a scenario without when", "requirement \"r\" {\n  scenario \"s\"\n    expect permit;\n}",
                        ERROR_MISSING_WHEN, 2, 12),
                arguments("a scenario without expect",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    ;\n}",
                        ERROR_MISSING_EXPECT, 3, 37),
                arguments("an expect without decision",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect;\n}",
                        ERROR_MISSING_DECISION, 4, 5),
                arguments("a misspelled decision",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permitt;\n}",
                        ERROR_MISSPELLED_DECISION.formatted("permitt", "permit"), 4, 12),
                arguments("not-applicable with an underscore",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect not_applicable;\n}",
                        ERROR_MISSPELLED_DECISION.formatted("not_applicable", "not-applicable"), 4, 12),
                arguments("an unknown decision",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect allow;\n}",
                        ERROR_UNKNOWN_DECISION.formatted("allow"), 4, 12),
                arguments("an unknown decision in a matcher",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect decision is allow;\n}",
                        ERROR_UNKNOWN_DECISION.formatted("allow"), 4, 24),
                arguments("a scenario without semicolon before the brace",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n}",
                        ERROR_MISSING_SEMICOLON, 4, 12),
                arguments("a scenario without semicolon before the next",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n  scenario \"t\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_SEMICOLON, 4, 12),
                arguments("a second semicolon",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;;\n}",
                        ERROR_SUPERFLUOUS_SEMICOLON, 4, 19),
                arguments("obligation where obligations is written",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit with obligation { \"type\": \"log\" };\n}",
                        ERROR_OBLIGATIONS_IN_DECISION, 4, 24),
                arguments("obligations where obligation is written",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect decision with obligations;\n}",
                        ERROR_OBLIGATION_IN_MATCHER, 4, 26),
                arguments("an obligation without value",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit with obligations;\n}",
                        ERROR_MISSING_VALUE.formatted("obligations"), 4, 24),
                arguments("a given item without dash",
                        "requirement \"r\" {\n  scenario \"s\"\n    given document \"p\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_GIVEN_DASH, 3, 5),
                arguments("an unknown given item",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - policy \"p\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNKNOWN_GIVEN_ITEM.formatted("policy"), 3, 13),
                arguments("a misspelled given item",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - documnet \"p\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSPELLED_GIVEN_ITEM.formatted("documnet", "document"), 3, 13),
                arguments("an unquoted document name",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - document p\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_DOCUMENT_NAME.formatted("p"), 3, 22),
                arguments("a document without name",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - document\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_DOCUMENT_NAME, 3, 13),
                arguments("an algorithm without or",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - priority deny abstain\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_OR.formatted("priority deny"), 3, 22),
                arguments("priority without a decision",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - priority or deny\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_INCOMPLETE_VOTING_MODE, 3, 13),
                arguments("an algorithm without default decision",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - priority deny or\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_DEFAULT_DECISION, 3, 27),
                arguments("a function name with a letter beyond ASCII",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - function ti\u00EBr.now() maps to 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 22),
                arguments("a function mock without maps to",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - function time.now() returns 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_MAPS_TO, 3, 31),
                arguments("a function mock without to",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - function time.now() maps 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_TO, 3, 33),
                arguments("an attribute mock without id",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - attribute <time.now> emits 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_MOCK_ID, 3, 13),
                arguments("an attribute without angle brackets",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - attribute \"m\" time.now emits 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_ANGLE_BRACKET, 3, 23),
                arguments("an unclosed attribute",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - attribute \"m\" <time.now emits 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNCLOSED_ATTRIBUTE.formatted("time.now"), 3, 33),
                arguments("an unclosed attribute with parameters",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - attribute \"m\" <time.now(any) emits 1\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNCLOSED_ATTRIBUTE.formatted("time.now(any)"), 3, 40),
                arguments("a mistake after lines that end with a carriage return",
                        "requirement \"r\" {\r  scenario \"s\"\r    when \"alice\" attempts \"read\" on \"file\"\r    expect allow;\r}",
                        ERROR_UNKNOWN_DECISION.formatted("allow"), 4, 12),
                arguments("an emit without value",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - attribute \"m\" <time.now> emits\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_VALUE.formatted("emits"), 3, 38),
                arguments("variables that are no object",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables \"x\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_OBJECT.formatted("variables"), 3, 13),
                arguments("an environment that is no object",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\" in \"x\"\n    expect permit;\n}",
                        ERROR_MISSING_OBJECT.formatted("in"), 3, 44),
                arguments("an unquoted object key",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { a: 1 }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_OBJECT_KEY.formatted("a"), 3, 25),
                arguments("an object key without colon",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\" 1 }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_COLON.formatted("\"a\""), 3, 25),
                arguments("object entries without comma",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\": 1 \"b\": 2 }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_COMMA_IN_OBJECT, 3, 30),
                arguments("array elements without comma",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\": [1 2] }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_COMMA_IN_ARRAY, 3, 31),
                arguments("a trailing comma in an object",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\": 1, }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_TRAILING_COMMA, 3, 31),
                arguments("a trailing comma in an array",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\": [1, ] }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_TRAILING_COMMA, 3, 32),
                arguments("an unquoted subject",
                        "requirement \"r\" {\n  scenario \"s\"\n    when alice attempts \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_TEXT.formatted("alice"), 3, 10),
                arguments("an unquoted action",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts read on \"file\"\n    expect permit;\n}",
                        ERROR_UNQUOTED_TEXT.formatted("read"), 3, 27),
                arguments("a subscription without attempts",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" \"read\" on \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_ATTEMPTS, 3, 10),
                arguments("a subscription without on",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" \"file\"\n    expect permit;\n}",
                        ERROR_MISSING_ON, 3, 27),
                arguments("a verify step without dash",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n    verify function time.now() is called once;\n}",
                        ERROR_MISSING_VERIFY_DASH, 5, 5),
                arguments("a then step without dash",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n    then attribute \"m\" emits 1\n    expect deny;\n}",
                        ERROR_MISSING_THEN_DASH, 5, 5),
                arguments("an unknown amount",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n    verify - function time.now() is called twice;\n}",
                        ERROR_UNKNOWN_AMOUNT.formatted("twice"), 5, 44),
                arguments("a number of calls without times",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n    verify - function time.now() is called 2;\n}",
                        ERROR_MISSING_TIMES.formatted("2"), 5, 44),
                arguments("a verify step without is",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit\n    verify - function time.now() called once;\n}",
                        ERROR_MISSING_IS, 5, 32),
                arguments("a number of decisions without times",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect\n      - permit 2;\n}",
                        ERROR_MISSING_TIMES.formatted("2"), 5, 16),
                arguments("a string without closing quotation mark",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 37),
                arguments("an unknown escape",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"al\\qice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 13),
                arguments("an unknown escape after a line break and a supplementary character",
                        "requirement \"first\r\n\uD83D\uDE00\\q", SHARED_MESSAGE, 2, 2),
                arguments("an incomplete unicode escape on the third line of a string",
                        "requirement 'first\nsecond\rabc\\u12", SHARED_MESSAGE, 3, 4),
                arguments("a typographic quotation mark",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \u201calice\u201d attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 10),
                arguments("an unknown character",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" ~ on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 34),
                arguments("a backtick",
                        "requirement \"r\" {\n  scenario \"s\"\n    when `alice` attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 10),
                arguments("a block comment without end",
                        "requirement \"r\" {\n  scenario \"s\"\n    /* the given items\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 5),
                arguments("an unclosed requirement",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n",
                        SHARED_MESSAGE, 1, 17),
                arguments("an unclosed array",
                        "requirement \"r\" {\n  scenario \"s\"\n    given - variables { \"a\": [1, 2 }\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}",
                        SHARED_MESSAGE, 3, 34),
                arguments("a closing brace too many",
                        "requirement \"r\" {\n  scenario \"s\"\n    when \"alice\" attempts \"read\" on \"file\"\n    expect permit;\n}\n}",
                        SHARED_MESSAGE, 6, 1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faultyDocuments")
    @DisplayName("a mistake is reported once, with its message, at its place")
    void whenDocumentHasMistakeThenItIsReportedOnceWithItsMessageAtItsPlace(String description, String document,
            Problem problem, int line, int column) {
        val errors = syntaxErrorsOf(document);

        assertThat(errors).hasSize(1).first().satisfies(error -> {
            assertThat(error.start()).isEqualTo(new SourcePosition(line, column));
            if (problem != null) {
                assertThat(error).extracting(SyntaxError::code, SyntaxError::message).containsExactly(problem.code(),
                        problem.message());
            } else {
                assertThat(error.message()).isNotBlank().doesNotContainPattern(WORDING_OF_THE_PARSER_GENERATOR);
            }
        });
    }

    static Stream<Arguments> validDocuments() throws IOException {
        try (val files = Files.list(VALID_DOCUMENTS)) {
            return files.sorted().map(file -> arguments(VALID_DOCUMENTS.relativize(file).toString(), read(file)))
                    .toList().stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validDocuments")
    @DisplayName("a valid document has no syntax errors")
    void whenDocumentIsValidThenThereAreNoSyntaxErrors(String name, String document) {
        assertThat(syntaxErrorsOf(document)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validDocuments")
    @DisplayName("a document cut or missing a token is reported without the wording of the parser generator")
    void whenDocumentIsBrokenThenNoMessageUsesTheWordingOfTheParserGenerator(String name, String document) {
        val messages = new ArrayList<String>();
        for (val broken : brokenVersionsOf(document)) {
            syntaxErrorsOf(broken).forEach(error -> messages.add(error.message()));
        }
        assertThat(messages).isNotEmpty().noneMatch(text -> WORDING_OF_THE_PARSER_GENERATOR.matcher(text).find());
    }

    @Test
    @DisplayName("Mutations cut before a token even after a supplementary character")
    void whenNameIsSupplementaryThenMutationsKeepCompleteTokens() {
        val name = "'\uD83D\uDE00'";
        assertThat(brokenVersionsOf(name + " x")).containsExactly("", " x", name + " ", name + " ");
    }

    /** The document cut before each of its tokens, and the document without each one of its tokens. */
    private static List<String> brokenVersionsOf(String document) {
        return mutations(document).stream().flatMap(change -> Stream.of(change.cut(), change.removal())).toList();
    }

    record Mutation(int start, int end, String cut, String removal) {}

    static List<Mutation> mutations(String document) {
        val tokens = new CommonTokenStream(new SAPLTestLexer(CharStreams.fromString(document)));
        tokens.fill();
        val broken = new ArrayList<Mutation>();
        for (val token : tokens.getTokens()) {
            if (token.getChannel() != Token.DEFAULT_CHANNEL || token.getType() == Token.EOF) {
                continue;
            }
            val start  = document.offsetByCodePoints(0, token.getStartIndex());
            val end    = document.offsetByCodePoints(start, token.getStopIndex() - token.getStartIndex() + 1);
            val cut    = document.substring(0, start);
            val offset = cut.getBytes(UTF_8).length;
            broken.add(new Mutation(offset, offset + token.getText().getBytes(UTF_8).length, cut,
                    cut + document.substring(end)));
        }
        return broken;
    }

    private List<SyntaxError> syntaxErrorsOf(String document) {
        val lexer       = new SAPLTestLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLTestParser(tokenStream);
        val reporter    = SAPLTestSyntax.attachTo(lexer, parser);
        tokenStream.fill();
        parser.saplTest();
        return reporter.syntaxErrors();
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
