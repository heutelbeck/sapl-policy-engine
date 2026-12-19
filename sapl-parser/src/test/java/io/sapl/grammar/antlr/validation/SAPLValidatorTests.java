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
package io.sapl.grammar.antlr.validation;

import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_ATTRIBUTE_IN_FILTER_TARGET;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_ESCAPED_BIDIRECTIONAL_CONTROL;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_INDEX_NOT_WHOLE;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_INDEX_TOO_LARGE;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE;
import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_INVALID_IMPORT;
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

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import lombok.val;

@DisplayName("SAPLValidator")
class SAPLValidatorTests {

    static Stream<Arguments> attributesInSchema() {
        return Stream.of(arguments("environment attribute in schema", """
                subject schema <time.now>
                policy "test" permit
                """), arguments("head environment attribute in schema", """
                action schema |<clock.ticker>
                policy "test" permit
                """), arguments("attribute step in schema expression", """
                resource schema subject.<pip.attribute>
                policy "test" permit
                """), arguments("attribute in variable schema", """
                policy "test" permit
                    var x = 123 schema subject.<pip.schema>;
                """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("attributesInSchema")
    @DisplayName("when attribute in schema then validation error")
    void whenAttributeInSchemaThenValidationError(String description, String policy) {
        val errors = validatePolicy(policy);

        assertThat(errors).as("Should detect attribute in schema: %s", description).extracting(ValidationError::message)
                .contains(ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA.message());
    }

    static Stream<Arguments> importsWithMoreThanTwoSegments() {
        return Stream.of(arguments("three segments", """
                import a.b.c
                policy "test" permit
                """, "a.b.c", "a.b.c", 1, 8), arguments("four segments with alias after a valid import", """
                import filter.blacken
                import a.b.c.deep as d
                policy "test" permit
                """, "a.b.c.deep", "a.b.c.deep", 2, 8), arguments("five segments with alias", """
                import very.deeply.nested.module.function as shortName
                policy "test" permit
                """, "very.deeply.nested.module.function", "very.deeply.nested.module.function", 1, 8),
                arguments("escaped identifiers", """
                        import `set`.`policy`.name
                        policy "test" permit
                        """, "`set`.`policy`.name", "`set`.`policy`.name", 1, 8),
                arguments("spaces around the separator", """
                        import  some . nested.name
                        policy "test" permit
                        """, "some.nested.name", "some . nested.name", 1, 9));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("importsWithMoreThanTwoSegments")
    @DisplayName("An import with more than library and name is refused at the imported name")
    void whenImportHasMoreThanTwoSegmentsThenValidationErrorNamesImportAndLocation(String description, String document,
            String importedName, String highlightedText, int line, int column) {
        assertThat(validatePolicy(document)).containsExactly(
                expectedError(ERROR_INVALID_IMPORT.formatted(importedName), line, column, highlightedText));
    }

    // Valid Policy Tests (no validation errors expected)
    // Note: Reserved words as variable names (subject, action, resource,
    // environment) are caught at SYNTAX level (see
    // SAPLParserTests.whenUsingReservedWordAsVariableName)
    // because the grammar uses ID token which doesn't match reserved word tokens.

    static Stream<Arguments> validPolicies() {
        return Stream.of(arguments("simple permit policy", """
                policy "test" permit
                """), arguments("policy with operators in body", """
                policy "test"
                permit
                    subject == "admin" && action == "read";
                    subject == "user" || subject == "guest";
                """), arguments("attributes in policy body", """
                policy "test"
                permit
                    <time.now> != undefined;
                    subject.<pip.attribute> == "value";
                    |<clock.ticker> != undefined;
                    subject.|<pip.stream> == "value";
                """), arguments("policy set with valid structure", """
                set "test" priority deny or abstain errors propagate
                var globalVar = "value";
                policy "p1" permit subject == "admin";
                policy "p2" deny resource == "secret";
                """), arguments("static schema expressions", """
                subject schema { "type": "object" }
                action enforced schema { "type": "string" }
                resource schema { "required": ["id"] }
                environment schema { "type": "object" }

                policy "test" permit
                    var x = 123 schema { "type": "number" };
                """), arguments("normal variable names", """
                policy "test" permit
                    var mySubject = subject;
                    var actionName = action;
                    var resourceId = resource.id;
                    var envValue = environment.value;
                """), arguments("reserved words as field access", """
                policy "test" permit
                    subject.subject == "value";
                    action.action == "read";
                    resource.resource == "data";
                    environment.environment == "prod";
                """), arguments("imports of library and name with and without alias", """
                import filter.blacken
                import time.now as currentTime
                import `set`.`policy`

                policy "test" permit
                """), arguments("complex policy with all features", """
                import filter.blacken

                subject enforced schema { "type": "object", "required": ["id"] }

                policy "complex"
                permit
                    var userId = subject.id;
                    userId != null;
                    subject.role == "admin";
                    action == "read";
                    <time.now> != undefined;
                    subject.<acl.check(resource.id)> == true;
                obligation
                    { "type": "log", "userId": subject.id }
                advice
                    { "type": "cache", "duration": 300 }
                transform
                    resource |- { @.secret : blacken }
                """));
    }

    @MethodSource("validPolicies")
    @ParameterizedTest(name = "{0}")
    @DisplayName("when valid policy then no validation errors")
    void whenValidPolicyThenNoValidationErrors(String description, String policy) {
        val errors = validatePolicy(policy);

        assertThat(errors).as("Valid policy '%s' should have no validation errors", description).isEmpty();
    }

    // Validation Error Details Tests

    @Test
    @DisplayName("when validation error then error contains line and column")
    void whenValidationErrorThenErrorContainsLineAndColumn() {
        val policy = """
                subject schema <time.now>
                policy "test" permit
                """;

        val errors = validatePolicy(policy);

        assertThat(errors).containsExactly(expectedError(ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA, 1, 16, "<time.now>"));
    }

    @Test
    @DisplayName("when validation error then to string formats correctly")
    void whenValidationErrorThenToStringFormatsCorrectly() {
        val policy = """
                subject schema <time.now>
                policy "test" permit
                """;

        val errors = validatePolicy(policy);

        assertThat(errors).singleElement().hasToString(
                ValidationError.ERROR_AT_POSITION.formatted(1, 16, ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA.message()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("escapesThatDenoteNoText")
    @DisplayName("an escape that denotes half a surrogate pair or a bidirectional control is refused where it stands")
    void whenEscapeDenotesNoTextThenValidationError(String description, String expression, Problem message,
            String escape, int column) {
        val errors = validatePolicy("policy \"p\" permit " + expression + ";");

        assertThat(errors).containsExactly(expectedError(message.formatted(escape), 1, column, escape));
    }

    static Stream<Arguments> escapesThatDenoteNoText() {
        return Stream.of(arguments("the first half alone", "\"\\uD83D\"", ERROR_LONE_SURROGATE_ESCAPE, "\\uD83D", 20),
                arguments("the second half alone", "\"\\uDE00\"", ERROR_LONE_SURROGATE_ESCAPE, "\\uDE00", 20),
                arguments("the first half before a character", "\"\\uD83Dx\"", ERROR_LONE_SURROGATE_ESCAPE, "\\uD83D",
                        20),
                arguments("the first half twice", "\"\\uD83D\\uD83D\\uDE00\"", ERROR_LONE_SURROGATE_ESCAPE, "\\uD83D",
                        20),
                arguments("the halves in the wrong order", "\"\\uDE00\\uD83D\"", ERROR_LONE_SURROGATE_ESCAPE, "\\uDE00",
                        20),
                arguments("half a pair in single quotes", "'a\\uD83D'", ERROR_LONE_SURROGATE_ESCAPE, "\\uD83D", 21),
                arguments("half a pair in a name in backticks", "subject.`\\uD83D`", ERROR_LONE_SURROGATE_ESCAPE,
                        "\\uD83D", 28),
                arguments("a bidirectional embedding", "\"a\\u202Ab\"", ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, "\\u202A",
                        21),
                arguments("a bidirectional isolate in lower case", "\"\\u2069\"", ERROR_ESCAPED_BIDIRECTIONAL_CONTROL,
                        "\\u2069", 20),
                arguments("a bidirectional control after an escaped backslash", "\"a\\\\\\u202Eb\"",
                        ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, "\\u202E", 23),
                arguments("a bidirectional control in a name in backticks", "subject.`a\\u202Ab`",
                        ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, "\\u202A", 29),
                arguments("a bidirectional control in the key of an object", "{ \"k\\u2069\": 1 }",
                        ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, "\\u2069", 23));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("escapesThatDenoteText")
    @DisplayName("a surrogate pair and an escaped backslash before the letter u are accepted")
    void whenEscapeDenotesTextThenNoValidationError(String description, String expression) {
        assertThat(validatePolicy("policy \"p\" permit " + expression + ";")).isEmpty();
    }

    static Stream<Arguments> escapesThatDenoteText() {
        return Stream.of(arguments("a surrogate pair", "\"\\uD83D\\uDE00\""),
                arguments("two surrogate pairs", "\"\\uD83D\\uDE00\\uD83D\\uDE00\""),
                arguments("an escaped backslash before u202A", "\"a\\\\u202Ab\""),
                arguments("an escaped backslash before uD83D", "subject.`\\\\uD83D`"),
                arguments("other escapes", "\"\\u0041\\n\\t\\\\\""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("subscriptsThatAreNoIndex")
    @DisplayName("an index, a slice bound or a slice step that is no 32 bit integer is refused where it stands")
    void whenSubscriptIsNoIndexThenValidationError(String description, String expression, String subscript, int column,
            Problem expectedMessage) {
        val errors = validatePolicy("policy \"p\" permit " + expression + ";");

        assertThat(errors).containsExactly(expectedError(expectedMessage, 1, column, subscript));
    }

    static Stream<Arguments> subscriptsThatAreNoIndex() {
        return Stream.of(tooLarge("an index above the largest", "subject[2147483648]", "2147483648", 27),
                tooLarge("an index below the smallest", "subject[-2147483649]", "-2147483649", 27),
                notWhole("an index with a fraction", "subject[1.5]", "1.5", 27),
                notWhole("an index with an exponent", "subject[1e2]", "1e2", 27),
                notWhole("a negative index with a fraction", "subject[-2.0]", "-2.0", 27),
                notWhole("a fraction that is also too large", "subject[2147483648.5]", "2147483648.5", 27),
                tooLarge("a recursive index", "subject..[2147483648]", "2147483648", 29),
                tooLarge("the start of a slice", "subject[2147483648:]", "2147483648", 27),
                tooLarge("the end of a slice", "subject[:2147483648]", "2147483648", 28),
                tooLarge("the step of a slice", "subject[::2147483648]", "2147483648", 29),
                tooLarge("an index of a union", "subject[0, 2147483648]", "2147483648", 30),
                tooLarge("an index in a filter target", "subject |- { @[2147483648] : f.g }", "2147483648", 34),
                notWhole("an index in a condition", "subject[?(@[1.5] > 0)]", "1.5", 31));
    }

    private static Arguments tooLarge(String description, String expression, String subscript, int column) {
        return arguments(description, expression, subscript, column,
                ERROR_INDEX_TOO_LARGE.formatted(subscript, Integer.MIN_VALUE, Integer.MAX_VALUE));
    }

    private static Arguments notWhole(String description, String expression, String subscript, int column) {
        return arguments(description, expression, subscript, column, ERROR_INDEX_NOT_WHOLE.formatted(subscript));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("attributeFindersInFilterTargets")
    @DisplayName("an attribute finder step in the target of a filter statement is refused where it stands")
    void whenFilterTargetHasAttributeFinderStepThenValidationError(String description, String expression, String finder,
            int column) {
        val errors = validatePolicy("policy \"p\" permit " + expression + ";");

        assertThat(errors).containsExactly(expectedError(ERROR_ATTRIBUTE_IN_FILTER_TARGET, 1, column, finder));
    }

    static Stream<Arguments> attributeFindersInFilterTargets() {
        return Stream.of(arguments("an attribute finder step", "subject |- { @.<a.b> : f.g }", "<a.b>", 34),
                arguments("an attribute finder step after a key", "subject |- { @.x.<a.b> : f.g }", "<a.b>", 36),
                arguments("a head attribute finder step", "subject |- { @.|<a.b> : f.g }", "|<a.b>", 34),
                arguments("an attribute finder step with each", "subject |- { each @.<a.b> : f.g }", "<a.b>", 39),
                arguments("in the second statement", "subject |- { @.x : f.g, @.<a.b> : f.g }", "<a.b>", 45));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("indicesAndFilterTargetsThatAreAccepted")
    @DisplayName("an index in the range of 32 bit and an attribute finder outside of a filter target are accepted")
    void whenIndexIsInRangeOrAttributeFinderIsOutsideFilterTargetThenNoValidationError(String description,
            String expression) {
        assertThat(validatePolicy("policy \"p\" permit " + expression + ";")).isEmpty();
    }

    static Stream<Arguments> indicesAndFilterTargetsThatAreAccepted() {
        return Stream.of(arguments("the largest index", "subject[2147483647]"),
                arguments("the smallest index", "subject[-2147483648]"),
                arguments("a slice with a step", "subject[1:2:3]"),
                arguments("a number that is no subscript", "subject[(2147483648)] == 1.5"),
                arguments("an attribute finder on the filtered value", "subject.<a.b> |- { @.x : f.g }"),
                arguments("an attribute finder in an argument", "subject |- { @.x : f.g(<a.b>) }"),
                arguments("an attribute finder in an expression of the target", "subject |- { @[(<a.b>)] : f.g }"));
    }

    private static ValidationError expectedError(Problem problem, int line, int column, String text) {
        return new ValidationError(problem.code(), new SourcePosition(line, column),
                new SourcePosition(line, column + text.length()), problem.message());
    }

    private List<ValidationError> validatePolicy(String input) {
        val charStream  = CharStreams.fromString(input);
        val lexer       = new SAPLLexer(charStream);
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLParser(tokenStream);

        // Remove default error listeners to avoid console output
        lexer.removeErrorListeners();
        parser.removeErrorListeners();

        val tree      = parser.sapl();
        val validator = new SAPLValidator();

        return validator.validate(tree);
    }

}
