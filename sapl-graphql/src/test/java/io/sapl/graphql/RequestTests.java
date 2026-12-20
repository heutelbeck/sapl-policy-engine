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
package io.sapl.graphql;

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.GraphQLLibrary.*;
import static io.sapl.graphql.Inspection.MAX_EXPANDED_SELECTIONS;
import static io.sapl.graphql.Lexer.*;
import static io.sapl.graphql.Parser.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;
import static java.util.function.Function.identity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.*;
import lombok.val;

@DisplayName("GraphQL authorization facts")
class RequestTests {
    private static final Map<String, String> MESSAGES = Map.ofEntries(
            Map.entry("ERROR_BUILTIN_SCALAR", ERROR_BUILTIN_SCALAR), Map.entry("ERROR_DIRECTIVE", ERROR_DIRECTIVE),
            Map.entry("ERROR_DUPLICATE", ERROR_DUPLICATE), Map.entry("ERROR_FIELD", ERROR_FIELD),
            Map.entry("ERROR_FRAGMENT", ERROR_FRAGMENT), Map.entry("ERROR_INPUT", ERROR_INPUT),
            Map.entry("ERROR_INTROSPECTION_TYPE", ERROR_INTROSPECTION_TYPE), Map.entry("ERROR_LIMIT", ERROR_LIMIT),
            Map.entry("ERROR_NUMBER", ERROR_NUMBER), Map.entry("ERROR_OPERATION", ERROR_OPERATION),
            Map.entry("ERROR_SCHEMA", ERROR_SCHEMA), Map.entry("ERROR_SYNTAX", ERROR_SYNTAX),
            Map.entry("ERROR_VARIABLE", ERROR_VARIABLE), Map.entry("ERROR_WEIGHTS", ERROR_WEIGHTS));

    private record Case(String name, String function, List<Value> parameters, String expected) {
        TextValue source() {
            return (TextValue) parameters.getFirst();
        }

        Value evaluate() {
            return switch (function) {
            case "graphql.isExecutable"     -> isExecutable(parameters.getFirst());
            case "graphql.analyzeQuery"     ->
                parameters.size() == 1 ? analyzeQuery(source()) : analyzeQuery(source(), (TextValue) parameters.get(1));
            case "graphql.analyzeOperation" -> analyzeOperation(source(), parameters.get(1),
                    (ObjectValue) parameters.get(2), (TextValue) parameters.get(3));
            case "graphql.validateQuery"    -> validateQuery(parameters.getFirst(), parameters.get(1));
            case "graphql.parseSchema"      -> parseSchema(source());
            case "graphql.complexity"       ->
                complexity(source(), (TextValue) parameters.get(1), (ObjectValue) parameters.get(2));
            default                         -> throw new AssertionError(function);
            };
        }
    }

    private static Stream<Case> read(String topic) throws IOException {
        try (val stream = requireNonNull(
                RequestTests.class.getResourceAsStream("/conformance/graphql/" + topic + ".cases"))) {
            return Arrays.stream(new String(stream.readAllBytes(), UTF_8).split("\n=== ")).skip(1).map(body -> {
                val parts = body.stripTrailing().split("\n---\n");
                val lines = parts[0].lines().toList();
                return new Case(lines.getFirst(), lines.get(1), lines.stream().skip(2).map(Value::ofJson).toList(),
                        parts[1]);
            });
        }
    }

    static Stream<Arguments> cases() throws IOException {
        return Stream
                .of(read("syntax"), read("inspection"), read("schema"), read("validation"), read("features"),
                        read("cost"), read("rules"), read("operation"))
                .flatMap(identity()).map(scenario -> arguments(scenario.name(), scenario));
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Shared SAPL answers")
    void whenPolicyAsksAboutRequestThenReturnsSpecifiedAnswer(String name, Case scenario) {
        assertAnswer(scenario);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("Introspection exposes arguments under the GraphQL field name args")
    @ValueSource(strings = { "{__type(name:\"Query\"){fields{args{name}}}}", "{__schema{directives{args{name}}}}" })
    void whenInspectingFieldOrDirectiveArgumentsThenAcceptArgs(String query) {
        assertThat(validateQuery(of(query), of("type Query{x:Int}"))).isEqualTo(TRUE);
    }

    @Test
    @DisplayName("Hostile documents stay within the analysis budget")
    void whenSelectionsOrArgumentsMultiplyThenAnalysisStaysBounded() throws IOException {
        val cases = read("hostile").toList();
        assertTimeout(Duration.ofSeconds(10), () -> {
            for (val scenario : cases)
                assertAnswer(scenario);
        });
    }

    private static void assertAnswer(Case scenario) {
        val expected = ofJson(scenario.expected().substring("value: ".length()));
        assertThat(scenario.evaluate()).as(scenario.name()).isEqualTo(resolveMessages(expected));
    }

    private static Value resolveMessages(Value expected) {
        if (!(expected instanceof ObjectValue report) || !(report.get("errors") instanceof ArrayValue codes))
            return expected;
        val fields = new TreeMap<String, Value>(report);
        fields.put("errors", ofArray(codes.stream().map(RequestTests::message).toList()));
        return ofObject(fields);
    }

    private static Value message(Value code) {
        return of(requireNonNull(MESSAGES.get(((TextValue) code).value())));
    }

    static Value invalid(String message) {
        return ofObject(Map.of("isValid", FALSE, "errors", ofArray(of(message))));
    }

    @Nested
    @DisplayName("Document size and nesting")
    class DocumentLimits {

        static Stream<Arguments> limits() {
            return Stream.of(
                    arguments("expanded selections", repeated(MAX_EXPANDED_SELECTIONS / 2, ""),
                            repeated(MAX_EXPANDED_SELECTIONS / 2 + 1, "")),
                    arguments("output size", repeated(64, "x".repeat(9000)), repeated(128, "x".repeat(9000))),
                    arguments("input bytes", "{x}#" + "a".repeat(MAX_INPUT_BYTES - 4),
                            "{x}#" + "a".repeat(MAX_INPUT_BYTES - 3)),
                    arguments("name bytes", "{" + "x".repeat(MAX_NAME_BYTES) + "}",
                            "{" + "x".repeat(MAX_NAME_BYTES + 1) + "}"),
                    arguments("number bytes", "{x(a:" + "9".repeat(MAX_NUMBER_BYTES) + ")}",
                            "{x(a:" + "9".repeat(MAX_NUMBER_BYTES + 1) + ")}"),
                    arguments("selection levels",
                            "{x ".repeat(MAX_SELECTION_LEVELS) + "x" + "}".repeat(MAX_SELECTION_LEVELS),
                            "{x ".repeat(MAX_SELECTION_LEVELS + 1) + "x" + "}".repeat(MAX_SELECTION_LEVELS + 1)),
                    arguments("list values",
                            "{x(a:" + "[".repeat(MAX_VALUE_LEVELS) + "0" + "]".repeat(MAX_VALUE_LEVELS) + ")}",
                            "{x(a:" + "[".repeat(MAX_VALUE_LEVELS + 1) + "0" + "]".repeat(MAX_VALUE_LEVELS + 1) + ")}"),
                    arguments("list types",
                            "query Q($x:" + "[".repeat(MAX_LIST_LEVELS) + "Int" + "]".repeat(MAX_LIST_LEVELS)
                                    + "){x(a:$x)}",
                            "query Q($x:" + "[".repeat(MAX_LIST_LEVELS + 1) + "Int" + "]".repeat(MAX_LIST_LEVELS + 1)
                                    + "){x(a:$x)}"));
        }

        private static String repeated(int count, String data) {
            return """
                    { %s} fragment F on Query { x(v:"%s") }""".formatted("...F ".repeat(count), data);
        }

        @MethodSource("limits")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Inspection bounds are inclusive")
        void whenRequestCrossesBoundThenFailsWithoutPartialFacts(String name, String accepted, String rejected) {
            assertThat((ObjectValue) analyzeQuery(of(accepted))).as(name).containsEntry("isValid", TRUE)
                    .containsEntry("errors", EMPTY_ARRAY);
            assertThat(analyzeQuery(of(rejected))).as(name).isEqualTo(invalid(ERROR_LIMIT));
        }

        static Stream<Arguments> tokenCounts() {
            return Stream.of(arguments(MAX_TOKENS, TRUE), arguments(MAX_TOKENS + 1, FALSE));
        }

        @MethodSource("tokenCounts")
        @ParameterizedTest(name = "{0} tokens")
        @DisplayName("The token limit counts significant tokens")
        void whenCountingTokensThenIncludeBothBraces(int count, Value expected) {
            assertThat(isExecutable(of("{" + "x ".repeat(count - 2) + "}"))).isEqualTo(expected);
        }
    }
}
