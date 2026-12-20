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

import io.sapl.api.model.*;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.of;
import static io.sapl.api.model.Value.ofJson;
import static io.sapl.graphql.Check.ERROR_LIMIT;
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

@DisplayName("GraphQL authorization facts")
class RequestTests {
    record Case(String name, String function, List<Value> parameters, String expected) {
        TextValue source() {
            return (TextValue) parameters.getFirst();
        }

        Value evaluate() {
            return switch (function) {
            case "graphql.isExecutable"  -> isExecutable(parameters.getFirst());
            case "graphql.analyzeQuery"  ->
                parameters.size() == 1 ? analyzeQuery(source()) : analyzeQuery(source(), (TextValue) parameters.get(1));
            case "graphql.validateQuery" -> validateQuery(parameters.getFirst(), parameters.get(1));
            case "graphql.parseSchema"   -> parseSchema(source());
            case "graphql.complexity"    ->
                complexity(source(), (TextValue) parameters.get(1), (ObjectValue) parameters.get(2));
            default                      -> throw new AssertionError(function);
            };
        }
    }

    static Stream<Case> read(String topic) throws IOException {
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
        return Stream.of(read("syntax"), read("inspection"), read("schema"), read("validation"), read("features"),
                read("cost")).flatMap(identity()).map(c -> arguments(c.name(), c));
    }

    @MethodSource("cases")
    @DisplayName("Shared SAPL answers")
    @ParameterizedTest(name = "{0}")
    void whenPolicyAsksAboutRequestThenReturnsSpecifiedAnswer(String name, Case scenario) {
        assertAnswer(scenario);
    }

    private static void assertAnswer(Case scenario) {
        val name   = scenario.name();
        val result = scenario.evaluate();
        if ("error: limit".equals(scenario.expected()))
            assertThat(result).as(name).isEqualTo(error(ERROR_LIMIT));
        else if (scenario.expected().startsWith("error: "))
            assertThat(result).as(name).isInstanceOf(ErrorValue.class);
        else
            assertThat(result).as(name).isNotInstanceOf(ErrorValue.class)
                    .isEqualTo(ofJson(scenario.expected().substring("value: ".length())));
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
                        "query Q($x:" + "[".repeat(MAX_LIST_LEVELS) + "Int" + "]".repeat(MAX_LIST_LEVELS) + "){x}",
                        "query Q($x:" + "[".repeat(MAX_LIST_LEVELS + 1) + "Int" + "]".repeat(MAX_LIST_LEVELS + 1)
                                + "){x}"));
    }

    private static String repeated(int count, String data) {
        return "{ " + "...F ".repeat(count) + "} fragment F on Query { x(v:\"" + data + "\") }";
    }

    @MethodSource("limits")
    @DisplayName("Inspection bounds are inclusive")
    @ParameterizedTest(name = "{0}")
    void whenRequestCrossesBoundThenFailsWithoutPartialFacts(String name, String accepted, String rejected) {
        assertThat(analyzeQuery(of(accepted))).as(name).isInstanceOf(ObjectValue.class);
        assertThat(analyzeQuery(of(rejected))).as(name).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("The token limit counts significant tokens")
    void whenTokenLimitExceededThenSyntaxVerdictIsFalse() {
        assertThat(isExecutable(of("{" + "x ".repeat(MAX_TOKENS - 2) + "}"))).isEqualTo(Value.TRUE);
        assertThat(isExecutable(of("{" + "x ".repeat(MAX_TOKENS - 1) + "}"))).isEqualTo(Value.FALSE);
    }

    @Test
    @DisplayName("An exponential fragment graph returns no partial facts")
    void whenFragmentsDoubleThenRejectExpansion() {
        val query = new StringBuilder("{ ...F0 }");
        for (int i = 0; i < 20; i++)
            query.append(" fragment F%s on Query { ...F%s ...F%s }".formatted(i, i + 1, i + 1));
        query.append(" fragment F20 on Query { secret }");
        assertThat(analyzeQuery(of(query.toString()))).isInstanceOf(ErrorValue.class);
    }
}
