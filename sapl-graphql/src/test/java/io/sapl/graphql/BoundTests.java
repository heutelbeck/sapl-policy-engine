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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.GraphQLLibrary.*;
import static io.sapl.graphql.RequestTests.invalid;
import static io.sapl.graphql.Lexer.MAX_INPUT_BYTES;
import static io.sapl.graphql.Output.MAX_EXPONENT_MAGNITUDE;
import static io.sapl.graphql.Parser.MAX_LIST_LEVELS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Resource limits for untrusted GraphQL input")
class BoundTests {
    @Test
    @DisplayName("A concise literal cannot expand into an oversized numeric report")
    void whenManyLargeExponentsThenRejectOutput() {
        val query = "{" + "...F ".repeat(1200) + "} fragment F on Query{x(v:1e" + MAX_EXPONENT_MAGNITUDE + ")}";
        assertThat(analyzeQuery(of(query))).isEqualTo(invalid(ERROR_LIMIT));
    }

    @Test
    @DisplayName("Recursive list coercion has its own depth limit")
    void whenInputCoercionExceedsBoundThenFailClosed() {
        val query  = "{x(n:" + "{v:".repeat(6) + "{}" + "}".repeat(6) + ")}";
        val schema = "type Query{x(n:N):Int} input N{v:" + "[".repeat(MAX_LIST_LEVELS) + "N"
                + "]".repeat(MAX_LIST_LEVELS) + "}";
        assertThat(validateQuery(of(query), of(schema))).isEqualTo(Value.FALSE);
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
        assertThat(parseSchema(of("type Query{x:Int}#" + "x".repeat(MAX_INPUT_BYTES)))).isEqualTo(invalid(ERROR_LIMIT));
    }

    static Stream<Arguments> documents() {
        return Stream.of(
                arguments("executable", false,
                        "query Q($v:[Int!]=[2]){x(s:\"\\uD83D\\uDE80\" v:$v) ...on Query{secret}}"),
                arguments("schema", true, "type Query{patient(id:ID!):String @deprecated(reason:\"new\")}"));
    }

    @MethodSource("documents")
    @DisplayName("Truncation cannot conceal a forbidden selection or declaration")
    @ParameterizedTest(name = "{0}")
    void whenDocumentIsTruncatedThenRejectEveryIncompletePrefix(String name, boolean schema, String source) {
        for (int i = 0; i < source.length(); i++) {
            val prefix = of(source.substring(0, i));
            assertThat((ObjectValue) (schema ? parseSchema(prefix) : analyzeQuery(prefix))).as(name)
                    .containsEntry("isValid", Value.FALSE);
        }
        assertThat((ObjectValue) (schema ? parseSchema(of(source)) : analyzeQuery(of(source)))).as(name)
                .containsEntry("isValid", Value.TRUE);
    }

    @Test
    @DisplayName("An undefined operation name selects the only operation")
    void whenNameIsUndefinedThenSelectSingleOperation() {
        val query  = of("query Q{x}");
        val schema = of("type Query{x:Int}");
        assertThat(analyzeOperation(query, Value.UNDEFINED, Value.EMPTY_OBJECT, schema))
                .isEqualTo(analyzeOperation(query, Value.NULL, Value.EMPTY_OBJECT, schema));
    }

    @Test
    @DisplayName("Ignored variable values still consume the request byte budget")
    void whenVariablesExceedByteLimitThenNoPartialFactsAreReturned() {
        val supplied = Value.ofObject(Map.of("v", of("x".repeat(MAX_INPUT_BYTES))));
        assertThat(analyzeOperation(of("{x}"), Value.NULL, supplied, of("type Query{x:Int}")))
                .isEqualTo(invalid(ERROR_LIMIT));
    }

    @Test
    @DisplayName("Invalid Java inputs are reported as values")
    void whenArgumentsAreMissingOrMalformedThenReject() {
        assertThat(List.of(isExecutable(null), validateQuery(null, of("")), validateQuery(of(""), null)))
                .containsOnly(Value.FALSE);
        assertThat(List.of(analyzeQuery(null), analyzeQuery(of(""), null), parseSchema(null),
                analyzeOperation(of("{x}"), Value.TRUE, Value.EMPTY_OBJECT, of("type Query{x:Int}")),
                analyzeOperation(of("{x}"), Value.NULL, null, of("type Query{x:Int}")),
                complexity(null, of(""), Value.EMPTY_OBJECT), complexity(of(""), of(""), null)))
                .containsOnly(Value.error(ERROR_INPUT));
        assertThat(analyzeQuery(of("{x}#\uD800"))).isEqualTo(invalid(ERROR_SYNTAX));
    }
}
