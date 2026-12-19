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
import static io.sapl.test.grammar.antlr.validation.SAPLTestValidator.*;
import static java.util.Map.entry;
import static java.util.stream.Collectors.joining;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.sapl.grammar.antlr.validation.SharedProblems;
import lombok.val;

/** The public reports expose rendered messages. Match whole production templates, including their fixed suffixes. */
record ReportedProblem(String code, Pattern template) {

    static final String ERROR_PROBLEM_CLASS = "Expected one problem class for %s, found %s.";

    private static final Pattern PARAMETER = Pattern.compile("%(?:[0-9]+[$])?0?[0-9]*[sdX]");
    private static final Map<String, String> TEMPLATES = Map.ofEntries(
            entry(ERROR_DUPLICATE_REQUIREMENT_NAME, "duplicate-requirement-name"),
            entry(ERROR_DUPLICATE_SCENARIO_NAME, "duplicate-scenario-name"),
            entry(ERROR_EMPTY_DOCUMENT, "empty-document"), entry(ERROR_EMPTY_REQUIREMENT, "empty-requirement"),
            entry(ERROR_INCOMPLETE_VOTING_MODE, "incomplete-voting-mode"),
            entry(ERROR_INVALID_MULTIPLE_AMOUNT, "invalid-multiple-amount"),
            entry(ERROR_INVALID_REGEX, "invalid-regex"), entry(ERROR_INVALID_STRING_LENGTH, "invalid-string-length"),
            entry(ERROR_INVALID_VERIFICATION_AMOUNT, "invalid-verification-amount"),
            entry(ERROR_MISSING_ANGLE_BRACKET, "missing-angle-bracket"),
            entry(ERROR_MISSING_ATTEMPTS, "missing-attempts"), entry(ERROR_MISSING_COLON, "missing-colon"),
            entry(ERROR_MISSING_COMMA_IN_ARRAY, "missing-comma-in-array"),
            entry(ERROR_MISSING_COMMA_IN_OBJECT, "missing-comma-in-object"),
            entry(ERROR_MISSING_DECISION, "missing-decision"),
            entry(ERROR_MISSING_DEFAULT_DECISION, "missing-default-decision"),
            entry(ERROR_MISSING_DOCUMENT_NAME, "missing-document-name"), entry(ERROR_MISSING_EXPECT, "missing-expect"),
            entry(ERROR_MISSING_GIVEN_DASH, "missing-given-dash"), entry(ERROR_MISSING_IS, "missing-is"),
            entry(ERROR_MISSING_MAPS_TO, "missing-maps-to"), entry(ERROR_MISSING_MOCK_ID, "missing-mock-id"),
            entry(ERROR_MISSING_OBJECT, "missing-object"), entry(ERROR_MISSING_ON, "missing-on"),
            entry(ERROR_MISSING_OR, "missing-or"), entry(ERROR_MISSING_REQUIREMENT, "missing-requirement"),
            entry(ERROR_MISSING_REQUIREMENT_BRACE, "missing-requirement-brace"),
            entry(ERROR_MISSING_REQUIREMENT_NAME, "missing-requirement-name"),
            entry(ERROR_MISSING_SCENARIO_NAME, "missing-scenario-name"),
            entry(ERROR_MISSING_SEMICOLON, "missing-semicolon"), entry(ERROR_MISSING_THEN_DASH, "missing-then-dash"),
            entry(ERROR_MISSING_TIMES, "missing-times"), entry(ERROR_MISSING_TO, "missing-to"),
            entry(ERROR_MISSING_VALUE, "missing-value"), entry(ERROR_MISSING_VERIFY_DASH, "missing-verify-dash"),
            entry(ERROR_MISSING_WHEN, "missing-when"), entry(ERROR_MISSPELLED_DECISION, "misspelled-decision"),
            entry(ERROR_MISSPELLED_GIVEN_ITEM, "misspelled-given-item"),
            entry(ERROR_NESTED_REQUIREMENT, "nested-requirement"),
            entry(ERROR_OBLIGATIONS_IN_DECISION, "obligations-in-decision"),
            entry(ERROR_OBLIGATION_IN_MATCHER, "obligation-in-matcher"),
            entry(ERROR_SCENARIO_OUTSIDE_REQUIREMENT, "scenario-outside-requirement"),
            entry(ERROR_SUPERFLUOUS_SEMICOLON, "superfluous-semicolon"), entry(ERROR_TRAILING_COMMA, "trailing-comma"),
            entry(ERROR_UNCLOSED_ATTRIBUTE, "unclosed-attribute"), entry(ERROR_UNKNOWN_AMOUNT, "unknown-amount"),
            entry(ERROR_UNKNOWN_DECISION, "unknown-decision"), entry(ERROR_UNKNOWN_GIVEN_ITEM, "unknown-given-item"),
            entry(ERROR_UNQUOTED_DOCUMENT_NAME, "unquoted-document-name"),
            entry(ERROR_UNQUOTED_OBJECT_KEY, "unquoted-object-key"),
            entry(ERROR_UNQUOTED_REQUIREMENT_NAME, "unquoted-requirement-name"),
            entry(ERROR_UNQUOTED_SCENARIO_NAME, "unquoted-scenario-name"), entry(ERROR_UNQUOTED_TEXT, "unquoted-text"));

    private static final List<ReportedProblem> PROBLEMS = Stream.of(TEMPLATES, SharedProblems.TEMPLATES)
            .flatMap(map -> map.entrySet().stream())
            .map(entry -> new ReportedProblem(entry.getValue(),
                    Pattern.compile(
                            Stream.of(PARAMETER.split(entry.getKey(), -1)).map(Pattern::quote).collect(joining(".*?")),
                            Pattern.DOTALL)))
            .toList();

    static String mark(String message, int line, int column, String text) {
        val matches = PROBLEMS.stream().filter(problem -> problem.template().matcher(message).matches())
                .map(ReportedProblem::code).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException(ERROR_PROBLEM_CLASS.formatted(message, matches));
        }
        return region(matches.getFirst(), line, column, text);
    }

    static String region(String code, int line, int column, String text) {
        val lines     = text.split("\\r\\n|[\\r\\n]", -1);
        val last      = lines[lines.length - 1];
        val endColumn = (lines.length == 1 ? column : 1) + last.codePointCount(0, last.length());
        return "%s %d:%d-%d:%d".formatted(code, line, column, line + lines.length - 1, endColumn);
    }
}
