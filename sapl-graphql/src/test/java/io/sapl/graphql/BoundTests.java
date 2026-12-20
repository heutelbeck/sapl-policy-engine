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

import static io.sapl.api.model.Value.EMPTY_OBJECT;
import static io.sapl.api.model.Value.FALSE;
import static io.sapl.api.model.Value.NULL;
import static io.sapl.api.model.Value.TRUE;
import static io.sapl.api.model.Value.UNDEFINED;
import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.of;
import static io.sapl.api.model.Value.ofArray;
import static io.sapl.api.model.Value.ofObject;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.GraphQLLibrary.*;
import static io.sapl.graphql.Lexer.MAX_INPUT_BYTES;
import static io.sapl.graphql.Output.MAX_EXPONENT_MAGNITUDE;
import static io.sapl.graphql.Parser.MAX_LIST_LEVELS;
import static io.sapl.graphql.RequestTests.invalid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("GraphQL input handling")
class BoundTests {

    private static final TextValue QUERY  = of("{x}");
    private static final TextValue SCHEMA = of("type Query{x:Int}");

    @Nested
    @DisplayName("Resource limits")
    class ResourceLimits {

        static Stream<Arguments> oversizedQueries() {
            val numeric   = "{" + "...F ".repeat(1200) + "} fragment F on Query{x(v:1e" + MAX_EXPONENT_MAGNITUDE + ")}";
            val fragments = new StringBuilder("{ ...F0 }");
            for (int i = 0; i < 20; i++)
                fragments.append(" fragment F%s on Query { ...F%s ...F%s }".formatted(i, i + 1, i + 1));
            fragments.append(" fragment F20 on Query { secret }");
            return Stream.of(arguments("Repeated large exponents", numeric),
                    arguments("An exponential fragment graph", fragments.toString()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("oversizedQueries")
        @DisplayName("Oversized expansions return no partial facts")
        void whenQueryExpandsBeyondBudgetThenReject(String name, String query) {
            assertThat(analyzeQuery(of(query))).as(name).isEqualTo(invalid(ERROR_LIMIT));
        }

        @Test
        @DisplayName("Recursive list coercion has its own depth limit")
        void whenInputCoercionExceedsBoundThenFailClosed() {
            val query  = "{x(n:" + "{v:".repeat(6) + "{}" + "}".repeat(6) + ")}";
            val schema = "type Query{x(n:N):Int} input N{v:" + "[".repeat(MAX_LIST_LEVELS) + "N"
                    + "]".repeat(MAX_LIST_LEVELS) + "}";
            assertThat(validateQuery(of(query), of(schema))).isEqualTo(FALSE);
        }

        @CsvSource({ "1800,true", "2100,false" })
        @ParameterizedTest(name = "{0} aliases give {1}")
        @DisplayName("Large argument lists also count towards validation work")
        void whenManyArgumentsMustBeCheckedThenLimitValidationWork(int count, boolean allowed) {
            val schema = new StringBuilder("type Query{x(");
            for (int i = 0; i < 100; i++)
                schema.append("a%s:Int ".formatted(i));
            val source = of(schema.append("):Int}").toString());
            val query  = new StringBuilder("{");
            for (int i = 0; i < count; i++)
                query.append("a%s:x ".formatted(i));
            assertThat(validateQuery(of(query + "}"), source)).isEqualTo(of(allowed));
        }

        @Test
        @DisplayName("Oversized SDL is rejected even when all excess bytes are comments")
        void whenSchemaExceedsByteLimitThenNoRegistryIsReturned() {
            assertThat(parseSchema(of("type Query{x:Int}#" + "x".repeat(MAX_INPUT_BYTES))))
                    .isEqualTo(invalid(ERROR_LIMIT));
        }

        @Test
        @DisplayName("Ignored variable values still consume the request byte budget")
        void whenVariablesExceedByteLimitThenNoPartialFactsAreReturned() {
            val supplied = ofObject(Map.of("v", of("x".repeat(MAX_INPUT_BYTES))));
            assertThat(analyzeOperation(QUERY, NULL, supplied, SCHEMA)).isEqualTo(invalid(ERROR_LIMIT));
        }

    }

    @Nested
    @DisplayName("Incomplete documents and invalid arguments")
    class InvalidInputs {

        static Stream<Arguments> documents() {
            return Stream.of(arguments("executable", false, """
                    query Q($v:[Int!]=[2]){x(s:"\\uD83D\\uDE80" v:$v) ...on Query{secret}}"""),
                    arguments("schema", true, """
                            type Query{patient(id:ID!):String @deprecated(reason:"new")}"""));
        }

        @MethodSource("documents")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Truncation cannot conceal a forbidden selection or declaration")
        void whenDocumentIsTruncatedThenRejectEveryIncompletePrefix(String name, boolean schema, String source) {
            for (int i = 0; i < source.length(); i++) {
                val prefix = of(source.substring(0, i));
                assertThat((ObjectValue) (schema ? parseSchema(prefix) : analyzeQuery(prefix))).as(name)
                        .containsEntry("isValid", FALSE);
            }
            assertThat((ObjectValue) (schema ? parseSchema(of(source)) : analyzeQuery(of(source)))).as(name)
                    .containsEntry("isValid", TRUE);
        }

        static Stream<Arguments> invalidArguments() {
            return Stream.of(rejected("executable without query", () -> isExecutable(null), FALSE),
                    rejected("validation without query", () -> validateQuery(null, of("")), FALSE),
                    rejected("validation without schema", () -> validateQuery(of(""), null), FALSE),
                    rejected("analysis without query", () -> analyzeQuery(null), error(ERROR_INPUT)),
                    rejected("schema analysis without query", () -> analyzeQuery(null, SCHEMA), error(ERROR_INPUT)),
                    rejected("query analysis without schema", () -> analyzeQuery(of(""), null), error(ERROR_INPUT)),
                    rejected("schema parsing without schema", () -> parseSchema(null), error(ERROR_INPUT)),
                    rejected("operation without query", () -> analyzeOperation(null, NULL, EMPTY_OBJECT, SCHEMA),
                            error(ERROR_INPUT)),
                    rejected("non-text operation name", () -> analyzeOperation(QUERY, TRUE, EMPTY_OBJECT, SCHEMA),
                            error(ERROR_INPUT)),
                    rejected("operation without variables", () -> analyzeOperation(QUERY, NULL, null, SCHEMA),
                            error(ERROR_INPUT)),
                    rejected("operation without schema", () -> analyzeOperation(QUERY, NULL, EMPTY_OBJECT, null),
                            error(ERROR_INPUT)),
                    rejected("cost without query", () -> complexity(null, of(""), EMPTY_OBJECT), error(ERROR_INPUT)),
                    rejected("cost without schema", () -> complexity(QUERY, null, EMPTY_OBJECT), error(ERROR_INPUT)),
                    rejected("cost without weights", () -> complexity(of(""), of(""), null), error(ERROR_INPUT)),
                    rejected("unpaired surrogate", () -> analyzeQuery(of("{x}#\uD800")), invalid(ERROR_SYNTAX)));
        }

        private static Arguments rejected(String name, Supplier<Value> call, Value expected) {
            return arguments(name, call, expected);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidArguments")
        @DisplayName("Invalid Java inputs are reported as values")
        void whenArgumentsAreMissingOrMalformedThenReject(String name, Supplier<Value> call, Value expected) {
            assertThat(call.get()).as(name).isEqualTo(expected);
        }
    }

    static Stream<Arguments> unnamedOperations() {
        return Stream.of(arguments("undefined", UNDEFINED), arguments("null", NULL));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unnamedOperations")
    @DisplayName("A missing name selects the only operation")
    void whenNameIsAbsentThenSelectSingleOperation(String name, Value operationName) {
        val report = analyzeOperation(of("query Q{x}"), operationName, EMPTY_OBJECT, SCHEMA);
        assertThat((ObjectValue) report).as(name).containsEntry("isValid", TRUE).containsEntry("fields",
                ofArray(of("x")));
    }
}
