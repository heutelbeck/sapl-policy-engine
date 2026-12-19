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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
import org.junit.jupiter.params.provider.ValueSource;

import com.heutelbeck.rustregex4j.RegexError;

import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.TrojanSourceUtil;
import io.sapl.grammar.antlr.validation.SAPLValidator;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import lombok.val;

@DisplayName("SAPLTest validator tests")
class SAPLTestValidatorTests {

    private final SAPLTestValidator validator = new SAPLTestValidator();

    static Stream<Arguments> validDocuments() {
        return Stream.of(arguments("valid document", """
                requirement "Cthulhu Access Control" {
                    scenario "tentacle access granted"
                        when subject "cultist" attempts action "summon" on resource "elder_god"
                        expect permit;
                }
                """), arguments("verification count of one", """
                requirement "Function Call Count" {
                    given
                        - function eldritch.horror() maps to true
                    scenario "single call"
                        when subject "cultist" attempts action "invoke" on resource "ritual"
                        expect permit
                        verify
                            - function eldritch.horror() is called 1 times;
                }
                """), arguments("multiple amount of two", """
                requirement "Function Call Count" {
                    given
                        - function eldritch.horror() maps to true
                    scenario "double call"
                        when subject "cultist" attempts action "invoke" on resource "ritual"
                        expect permit
                        verify
                            - function eldritch.horror() is called 2 times;
                }
                """),
                arguments("valid regex",
                        """
                                requirement "Pattern Matching" {
                                    scenario "good regex"
                                        when subject "mi-go" attempts action "communicate" on resource "brain_cylinder"
                                        expect decision is permit, with obligation matching object where { "pattern" is text with regex "^[a-z]+$" };
                                }
                                """),
                arguments("positive string length",
                        """
                                requirement "String Length" {
                                    scenario "positive length"
                                        when subject "hastur" attempts action "speak" on resource "name"
                                        expect decision is permit, with obligation matching object where { "text" is text with length 10 };
                                }
                                """),
                arguments("duplicate scenario names across different requirements", """
                        requirement "First Requirement" {
                            scenario "common name"
                                when "cultist" attempts "enter" on "temple"
                                expect permit;
                        }
                        requirement "Second Requirement" {
                            scenario "common name"
                                when "outsider" attempts "enter" on "temple"
                                expect deny;
                        }
                        """), arguments("verification count of zero", """
                        requirement "Zero Amount" {
                            given
                                - function void.call() maps to true
                            scenario "zero times"
                                when "nobody" attempts "nothing" on "void"
                                expect permit
                                verify
                                    - function void.call() is called 0 times;
                        }
                        """), arguments("large valid amount", """
                        requirement "Large Amount" {
                            given
                                - function infinite.call() maps to true
                            scenario "many calls"
                                when "automaton" attempts "repeat" on "task"
                                expect permit
                                verify
                                    - function infinite.call() is called 999999 times;
                        }
                        """), arguments("regex with backslash escape that unescapes to a valid pattern", """
                        requirement "Pattern Matching" {
                            scenario "escaped digit class"
                                when "mi-go" attempts "communicate" on "brain_cylinder"
                                expect decision is permit, with resource matching text with regex "\\\\d+";
                        }
                        """), arguments("empty regex", """
                        requirement "Empty Regex" {
                            scenario "empty pattern"
                                when "matcher" attempts "match" on "string"
                                expect decision is permit, with resource matching text with regex "";
                        }
                        """), arguments("complex document with multiple requirements and scenarios", """
                        requirement "Arkham Access" {
                            given
                                - document "arkham_policy"
                                - function access.check() maps to true
                            scenario "student access"
                                when "student" attempts "enter" on "library"
                                expect permit
                                verify
                                    - function access.check() is called 5 times;
                            scenario "visitor denied"
                                when "visitor" attempts "enter" on "restricted"
                                expect deny;
                        }
                        requirement "Innsmouth Protocols" {
                            given
                                - documents "base_policy", "harbor_policy"
                                - attribute "tideMock" <tide.level> emits "high"
                            scenario "tidal check"
                                when "fisherman" attempts "sail" on "harbor"
                                expect permit
                                then
                                    - attribute "tideMock" emits "low"
                                expect deny;
                            scenario "night patrol"
                                when "watchman" attempts "patrol" on "docks"
                                expect permit;
                        }
                        """), arguments("document with all new syntax", """
                        requirement "New Syntax Test" {
                            given
                                - document "unit_test_policy"
                                - unique or abstain errors propagate
                                - variables { "key": "value" }

                            scenario "unit test scenario"
                                when "user" attempts "read" on "resource"
                                expect permit;
                        }

                        requirement "Integration Test" {
                            given
                                - documents "policy1", "policy2"
                                - priority deny or deny errors propagate

                            scenario "integration scenario"
                                when "admin" attempts "delete" on "sensitive"
                                expect deny;
                        }

                        requirement "Minimal Test" {
                            scenario "no given block"
                                when "anyone" attempts "anything" on "something"
                                expect not-applicable;
                        }
                        """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validDocuments")
    @DisplayName("valid documents produce no errors")
    void whenValidDocumentThenNoErrors(String description, String document) {
        val errors = validate(document);

        assertThat(errors).as("Document '%s' should produce no errors", description).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "\"Arkham Horror\"", "'Arkham Horror'" })
    @DisplayName("duplicate requirement names produce error")
    void whenDuplicateRequirementNamesThenError(String duplicate) {
        val document = """
                requirement "Arkham Horror" {
                    scenario "first scenario"
                        when subject "investigator" attempts action "investigate" on resource "mansion"
                        expect permit;
                }
                requirement DUPLICATE {
                    scenario "second scenario"
                        when subject "cultist" attempts action "summon" on resource "shoggoth"
                        expect deny;
                }
                """.replace("DUPLICATE", duplicate);

        val errors = validate(document);

        assertThat(errors).hasSize(1).first()
                .satisfies(e -> assertThat(e.message()).isEqualTo(SAPLTestValidator.ERROR_DUPLICATE_REQUIREMENT_NAME));
    }

    @MethodSource
    @ParameterizedTest(name = "{0} and {1}")
    @DisplayName("duplicate scenario names produce error")
    void whenDuplicateScenarioNamesThenError(String first, String second) {
        val document = """
                requirement "Miskatonic University" {
                    scenario FIRST_NAME
                        when subject "student" attempts action "read" on resource "necronomicon"
                        expect deny;
                    scenario SECOND_NAME
                        when subject "professor" attempts action "read" on resource "necronomicon"
                        expect permit;
                }
                """.replace("FIRST_NAME", first).replace("SECOND_NAME", second);

        val errors = validate(document);

        assertThat(errors).hasSize(1).first()
                .satisfies(e -> assertThat(e.message()).isEqualTo(SAPLTestValidator.ERROR_DUPLICATE_SCENARIO_NAME));
    }

    static Stream<Arguments> whenDuplicateScenarioNamesThenError() {
        return Stream.of(arguments("\"s\"", "\"s\""), arguments("\"s\"", "'s'"), arguments("'s'", "'\\u0073'"));
    }

    @Test
    @DisplayName("invalid regex produces error")
    void whenInvalidRegexThenError() {
        val document = """
                requirement "Pattern Matching" {
                    scenario "bad regex"
                        when subject "mi-go" attempts action "communicate" on resource "brain_cylinder"
                        expect decision is permit, with obligation matching object where { "pattern" is text with regex "[invalid(" };
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(1).first()
                .satisfies(e -> assertThat(e.message()).isEqualTo(invalidRegexMessage("[invalid(")));
    }

    private static String invalidRegexMessage(String regex) {
        val reason = LinearRegex.compileWholeText(regex) instanceof RegexError error ? LinearRegex.describe(error)
                : null;
        return SAPLTestValidator.ERROR_INVALID_REGEX.formatted(regex, reason);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a regex that policies refuse is refused in tests with the reason, as policies and tests share the syntax of the regex crate")
    void whenRegexRefusedByPoliciesThenError(String description, String regexInDocument, String regex) {
        val errors = validate(documentWithRegexLiteral('"' + regexInDocument + '"'));

        assertThat(errors).hasSize(1).first()
                .satisfies(e -> assertThat(e.message()).isEqualTo(invalidRegexMessage(regex)));
    }

    static Stream<Arguments> whenRegexRefusedByPoliciesThenError() {
        val tooLong = "a".repeat(20_000);
        return Stream.of(arguments("a look-ahead", "^(?=.*[0-9]).{8,}$", "^(?=.*[0-9]).{8,}$"),
                arguments("a backreference", "(a)\\\\1", "(a)\\1"), arguments("an atomic group", "(?>a)", "(?>a)"),
                arguments("a class only Java knows", "\\\\h+", "\\h+"),
                arguments("a quoted section of java.util.regex", "\\\\Qa\\\\E", "\\Qa\\E"),
                arguments("a program too large to compile", "(?:a{1000}){1000}", "(?:a{1000}){1000}"),
                arguments("a pattern longer than the pattern limit", tooLong, tooLong));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a regex that policies accept is accepted in tests, as policies and tests share the syntax of the regex crate")
    void whenRegexAcceptedByPoliciesThenNoError(String description, String regex) {
        val errors = validate(documentWithRegexLiteral('"' + regex + '"'));

        assertThat(errors).isEmpty();
    }

    static Stream<Arguments> whenRegexAcceptedByPoliciesThenNoError() {
        return Stream.of(arguments("a named group in Python syntax", "(?P<word>[a-z]+)"),
                arguments("a literal as long as the pattern limit", "a".repeat(1_024)));
    }

    private static String documentWithRegexLiteral(String literal) {
        return """
                requirement "Pattern Matching" {
                    scenario "regex"
                        when subject "mi-go" attempts action "communicate" on resource "brain_cylinder"
                        expect decision is permit, with obligation matching object where { "pattern" is text with regex REGEX };
                }
                """
                .replace("REGEX", literal);
    }

    @Test
    @DisplayName("string length of zero produces error")
    void whenStringLengthZeroThenError() {
        val document = """
                requirement "String Length" {
                    scenario "zero length"
                        when subject "hastur" attempts action "speak" on resource "name"
                        expect decision is permit, with obligation matching object where { "text" is text with length 0 };
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(1).first().satisfies(e -> assertThat(e.message())
                .isEqualTo(SAPLTestValidator.ERROR_INVALID_STRING_LENGTH.formatted(Integer.MAX_VALUE)));
    }

    @Test
    @DisplayName("null context produces empty errors")
    void whenNullContextThenEmptyErrors() {
        val errors = validator.validate(null);

        assertThat(errors).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "permit verify - function f() is called once",
            "permit verify - function f() is never called", "permit verify - function f() is called 2147483647 times",
            "- permit 1 times", "- permit 2147483647 times", "decision with resource matching text with length 1",
            "decision with resource matching text with length 2147483647" })
    @DisplayName("counts and lengths at their allowed bounds are valid")
    void whenCountOrLengthIsInRangeThenNoErrors(String expectation) {
        assertThat(validate(documentWithExpectation(expectation))).isEmpty();
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("counts and lengths above the integer limit are reported at the number")
    void whenCountOrLengthOverflowsThenErrorAtNumber(String expectation, String message) {
        val errors = validate(documentWithExpectation(expectation));

        assertThat(errors).containsExactly(new ValidationError(message.formatted(Integer.MAX_VALUE), 3,
                expectation.indexOf("2147483648") + 1, "2147483648"));
    }

    static Stream<Arguments> whenCountOrLengthOverflowsThenErrorAtNumber() {
        return Stream.of(
                arguments("permit verify - function f() is called 2147483648 times",
                        SAPLTestValidator.ERROR_INVALID_VERIFICATION_AMOUNT),
                arguments("permit verify - attribute <a> is called 2147483648 times",
                        SAPLTestValidator.ERROR_INVALID_VERIFICATION_AMOUNT),
                arguments("- permit 2147483648 times", SAPLTestValidator.ERROR_INVALID_MULTIPLE_AMOUNT),
                arguments("decision with resource matching text with length 2147483648",
                        SAPLTestValidator.ERROR_INVALID_STRING_LENGTH));
    }

    private static String documentWithExpectation(String expectation) {
        return """
                requirement "r" {
                    scenario "s" when 1 attempts 2 on 3 expect
                EXPECTATION;
                }
                """.replace("EXPECTATION", expectation);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a string marks the first unsafe character or escape at its source position")
    void whenStringContainsInvalidUnicodeThenErrorAtSource(String description, String written, String message) {
        val document = documentWithExpectation("permit with resource 'first\r\n\uD83D\uDE00" + written + "'");

        assertThat(validate(document)).containsExactly(new ValidationError(message, 4, 2, written));
    }

    static Stream<Arguments> whenStringContainsInvalidUnicodeThenErrorAtSource() {
        return Stream.of(
                arguments("high surrogate", "\\uD800", SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE.formatted("\\uD800")),
                arguments("low surrogate", "\\uDC00", SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE.formatted("\\uDC00")),
                arguments("escaped override", "\\u202E",
                        SAPLValidator.ERROR_ESCAPED_BIDIRECTIONAL_CONTROL.formatted("\\u202E")),
                arguments("escaped isolate", "\\u2066",
                        SAPLValidator.ERROR_ESCAPED_BIDIRECTIONAL_CONTROL.formatted("\\u2066")),
                arguments("raw override", "\u202E",
                        TrojanSourceUtil.bidirectionalControlErrors("\u202E").getFirst().message()),
                arguments("raw isolate", "\u2069",
                        TrojanSourceUtil.bidirectionalControlErrors("\u2069").getFirst().message()));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "\\uD83D\\uDE00", "\\\\uD800", "\\\\u202E" })
    @DisplayName("surrogate pairs and literal backslashes are valid in strings")
    void whenStringContainsValidUnicodeThenNoErrors(String written) {
        assertThat(validate(documentWithExpectation("permit with resource \"" + written + "\""))).isEmpty();
    }

    @Test
    @DisplayName("an unsafe regex escape is reported before compiling the pattern")
    void whenRegexContainsLoneSurrogateThenOnlyEscapeError() {
        val document = documentWithRegexLiteral("\"\\uD800\"");

        assertThat(validate(document)).extracting(ValidationError::message)
                .containsExactly(SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE.formatted("\\uD800"));
    }

    @Test
    @DisplayName("multiple errors in document are all reported")
    void whenMultipleErrorsInDocumentThenAllErrorsReported() {
        val document = """
                requirement "Eldritch Chaos" {
                    scenario "chaos scenario"
                        when subject "cultist" attempts action "summon" on resource "void"
                        expect
                            - permit 0 times
                            - deny 0 times;
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(2);
    }

    @Test
    @DisplayName("zero repetition count in expect block produces error")
    void whenZeroRepetitionInExpectBlockThenError() {
        val document = """
                requirement "Expect Amount" {
                    scenario "invalid expect count"
                        when "subject" attempts "action" on "resource"
                        expect
                            - permit 0 times;
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(1).first().satisfies(e -> assertThat(e.message())
                .isEqualTo(SAPLTestValidator.ERROR_INVALID_MULTIPLE_AMOUNT.formatted(Integer.MAX_VALUE)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "\"\\u005B\"", "'\\u005B'" })
    @DisplayName("regex whose unescaped form is an invalid pattern produces error")
    void whenRegexUnescapesToInvalidPatternThenError(String literal) {
        val errors = validate(documentWithRegexLiteral(literal));

        assertThat(errors).hasSize(1).first()
                .satisfies(e -> assertThat(e.message()).isEqualTo(invalidRegexMessage("[")));
    }

    @Test
    @DisplayName("triple duplicate requirement names produce two errors")
    void whenTripleDuplicateRequirementNamesThenTwoErrors() {
        val document = """
                requirement "Duplicate" {
                    scenario "first"
                        when "a" attempts "b" on "c"
                        expect permit;
                }
                requirement "Duplicate" {
                    scenario "second"
                        when "x" attempts "y" on "z"
                        expect deny;
                }
                requirement "Duplicate" {
                    scenario "third"
                        when "p" attempts "q" on "r"
                        expect indeterminate;
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(2)
                .allSatisfy(e -> assertThat(e.message()).isEqualTo(SAPLTestValidator.ERROR_DUPLICATE_REQUIREMENT_NAME));
    }

    @Test
    @DisplayName("triple duplicate scenario names produce two errors")
    void whenTripleDuplicateScenarioNamesThenTwoErrors() {
        val document = """
                requirement "Triple Duplicate Scenarios" {
                    scenario "same name"
                        when "a" attempts "b" on "c"
                        expect permit;
                    scenario "same name"
                        when "x" attempts "y" on "z"
                        expect deny;
                    scenario "same name"
                        when "p" attempts "q" on "r"
                        expect indeterminate;
                }
                """;

        val errors = validate(document);

        assertThat(errors).hasSize(2)
                .allSatisfy(e -> assertThat(e.message()).isEqualTo(SAPLTestValidator.ERROR_DUPLICATE_SCENARIO_NAME));
    }

    @Test
    @DisplayName("a requirement with no name (partial document) does not crash validation")
    void whenRequirementHasNoNameThenValidationDoesNotThrow() {
        val document = """
                requirement {
                    scenario "s"
                        when subject "u" attempts action "a" on resource "r"
                        expect permit;
                }
                """;

        assertThatCode(() -> validate(document)).doesNotThrowAnyException();
    }

    private List<ValidationError> validate(String document) {
        val parseTree = parse(document);
        return validator.validate(parseTree);
    }

    private SaplTestContext parse(String document) {
        val lexer  = new SAPLTestLexer(CharStreams.fromString(document));
        val tokens = new CommonTokenStream(lexer);
        val parser = new SAPLTestParser(tokens);
        lexer.removeErrorListeners();
        parser.removeErrorListeners();
        return parser.saplTest();
    }

}
