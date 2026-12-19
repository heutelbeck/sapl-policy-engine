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

import io.sapl.grammar.antlr.validation.NestingGuard;

import static io.sapl.compiler.util.StringsUtil.unquoteString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.sapl.test.TestFailure.SyntaxDiagnostic;
import lombok.val;

@DisplayName("SaplTestParser tests")
class SaplTestParserTests {

    @Test
    @DisplayName("when valid test definition then parses successfully")
    void whenValidTestDefinitionThenParsesSuccessfully() {
        val testDefinition = """
                requirement "basic access control" {
                    scenario "permit admin access"
                        given
                            - document "policies/admin.sapl"
                        when subject "admin" attempts action "read" on resource "document"
                        expect permit;
                }
                """;

        val result = SaplTestParser.parse(testDefinition);

        assertThat(result).isNotNull();
        assertThat(result.requirement()).hasSize(1);
        assertThat(unquoteString(result.requirement().getFirst().name.getText())).isEqualTo("basic access control");
        assertThat(result.requirement().getFirst().scenario()).hasSize(1);
        assertThat(unquoteString(result.requirement().getFirst().scenario().getFirst().name.getText()))
                .isEqualTo("permit admin access");
    }

    @Test
    @DisplayName("when multiple scenarios then all are parsed")
    void whenMultipleScenariosThenAllAreParsed() {
        val testDefinition = """
                requirement "multi-scenario test" {
                    scenario "scenario one"
                        given
                            - document "policy.sapl"
                        when subject "user" attempts action "read" on resource "data"
                        expect permit;

                    scenario "scenario two"
                        when subject "guest" attempts action "write" on resource "data"
                        expect deny;
                }
                """;

        val result = SaplTestParser.parse(testDefinition);

        assertThat(result.requirement().getFirst().scenario()).hasSize(2);
    }

    @Test
    @DisplayName("when invalid syntax then throws parse exception")
    void whenInvalidSyntaxThenThrowsParseException() {
        val invalidTestDefinition = """
                requirement "broken" {
                    scenario "missing when"
                        given
                            - document "test.sapl"
                        expect permit;
                }
                """;

        assertThatThrownBy(() -> SaplTestParser.parse(invalidTestDefinition)).isInstanceOf(SaplTestException.class);
    }

    @Test
    @DisplayName("when syntax error then the refusal carries the diagnostics of the shared translation")
    void whenSyntaxErrorThenTheRefusalCarriesTheSharedDiagnostics() {
        val testDefinition = """
                requirement "broken" {
                    scenario "unquoted subject"
                        when alice attempts "read" on "file"
                        expect permit;
                }
                """;
        val expected       = SaplTestErrorListenerTests.sharedSyntaxErrorsOf(testDefinition).stream()
                .map(error -> new SyntaxDiagnostic(error.message(), error.start().line(), error.start().column()))
                .toList();

        assertThatThrownBy(() -> SaplTestParser.parse(testDefinition)).isInstanceOfSatisfying(
                SaplTestSyntaxException.class, refusal -> assertThat(refusal.diagnostics()).isEqualTo(expected));
    }

    @Test
    @DisplayName("when lines end with a carriage return then the syntax error names its line")
    void whenLinesEndWithCarriageReturnThenTheSyntaxErrorNamesItsLine() {
        val testDefinition = "requirement \"r\" {\r  scenario \"s\"\r    when \"alice\" attempts \"read\" on \"file\"\r    expect allow;\r}";

        assertThatThrownBy(() -> SaplTestParser.parse(testDefinition))
                .isInstanceOfSatisfying(SaplTestSyntaxException.class, refusal -> assertThat(refusal.diagnostics())
                        .extracting(SyntaxDiagnostic::line, SyntaxDiagnostic::column).containsExactly(tuple(4, 12)));
    }

    @Test
    @DisplayName("when a line holds a character beyond the Basic Multilingual Plane then the column counts characters")
    void whenLineHoldsCharacterBeyondTheBasicMultilingualPlaneThenTheColumnCountsCharacters() {
        val testDefinition = "requirement \"\uD83D\uDE00\" { scenario \"s\" when \"alice\" attempts \"read\" on \"file\" expect allow; }";

        assertThatThrownBy(() -> SaplTestParser.parse(testDefinition))
                .isInstanceOfSatisfying(SaplTestSyntaxException.class, refusal -> assertThat(refusal.diagnostics())
                        .extracting(SyntaxDiagnostic::line, SyntaxDiagnostic::column).containsExactly(tuple(1, 78)));
    }

    @Test
    @DisplayName("when empty input then throws parse exception")
    void whenEmptyInputThenThrowsParseException() {
        assertThatThrownBy(() -> SaplTestParser.parse("")).isInstanceOf(SaplTestException.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "verify - function f() is called 2147483648 times, 33", "with resource '\\uD800', 16",
            "with resource '\\u202E', 16" })
    @DisplayName("the runner reports invalid counts and escapes before interpreting the scenario")
    void whenInvalidCountOrEscapeThenRefuseAtItsPosition(String clause, int column) {
        val document = """
                requirement "r" {
                    scenario "s" when 1 attempts 2 on 3 expect permit
                CLAUSE;
                }
                """.replace("CLAUSE", clause);

        assertThatThrownBy(() -> SaplTestParser.parse(document)).isInstanceOfSatisfying(SaplTestSyntaxException.class,
                refusal -> assertThat(refusal.diagnostics())
                        .extracting(SyntaxDiagnostic::line, SyntaxDiagnostic::column)
                        .containsExactly(tuple(3, column)));
    }

    @Test
    @DisplayName("when stray lexically skippable character then throws parse exception")
    void whenStrayLexicallySkippableCharacterThenThrowsParseException() {
        val testDefinition = """
                requirement "stray character" {
                    scenario "permit access" #
                        when subject "user" attempts action "read" on resource "data"
                        expect permit;
                }
                """;

        assertThatThrownBy(() -> SaplTestParser.parse(testDefinition)).isInstanceOf(SaplTestException.class);
    }

    @Test
    @DisplayName("when complex subscription then parses all parts")
    void whenComplexSubscriptionThenParsesAllParts() {
        val testDefinition = """
                requirement "complex subscription" {
                    scenario "with environment"
                        given
                            - document "test.sapl"
                        when subject {"name": "alice", "role": "admin"}
                            attempts action "read"
                            on resource {"id": 123, "type": "document"}
                            in environment {"time": "morning"}
                        expect permit;
                }
                """;

        val result       = SaplTestParser.parse(testDefinition);
        val scenario     = result.requirement().getFirst().scenario().getFirst();
        val subscription = scenario.whenStep().authorizationSubscription();

        assertThat(subscription.subject).isNotNull();
        assertThat(subscription.action).isNotNull();
        assertThat(subscription.resource).isNotNull();
        assertThat(subscription.env).isNotNull();
    }

    @Test
    @DisplayName("brackets nested beyond the limit are refused")
    void whenBracketsAreNestedTooDeeplyThenTestDefinitionIsRefused() {
        val depth  = NestingGuard.MAX_NESTING_DEPTH + 1;
        val nested = "[".repeat(depth) + "]".repeat(depth);

        assertThatThrownBy(() -> SaplTestParser.parse(nested)).isInstanceOf(SaplTestException.class)
                .hasMessage(NestingGuard.overflow().message());
    }

}
