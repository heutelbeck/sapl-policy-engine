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

import graphql.language.FragmentDefinition;
import graphql.language.OperationDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.idl.errors.NotAnOutputTypeError;
import graphql.schema.validation.InvalidSchemaException;
import graphql.validation.Validator;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.graphql.RequestTests.Case;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import static graphql.parser.Parser.parse;
import static graphql.schema.idl.RuntimeWiring.newRuntimeWiring;
import static io.sapl.api.model.Value.TRUE;
import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.GraphQLLibrary.*;
import static io.sapl.graphql.RequestTests.read;
import static java.util.function.Function.identity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("GraphQL language and static validation compared with graphql-java")
class DifferentialTests {
    private static final String SCHEMA = "type Query{x:Int next:Query ssn:String}";

    private static final Set<String> STRICT_SCHEMAS   = Set.of("invalid object declared as scalar name",
            "reserved type", "redefined scalar", "required self cycle", "required mutual cycle", "duplicate location",
            "built in override", "directive input cycle", "implementation alone deprecated",
            "explicit root missing query", "shared operation roots");
    private static final Set<String> STRICT_DOCUMENTS = Set.of("conditional subscription", "conditional root spread",
            "null choice", "nullable choice variable", "non finite Float",
            "empty intersection on unimplemented interface");

    static Stream<Arguments> documents() throws IOException {
        val collected = Stream.of(read("syntax"), read("inspection"), read("validation")).flatMap(identity())
                .map(c -> arguments(c.name(), c.source().value()));
        val generated = Stream.of("query", "mutation", "subscription")
                .flatMap(kind -> Stream.of("", " Q", " Q($id:ID!)", " Q($id:Int=3)", " Q($id:Int=$x)", " Q()")
                        .flatMap(header -> Stream
                                .of("x", "... on Query { x }", "x(id:$id)", "x(id:1) @include(if:true)", "...F", "x:",
                                        "x()", "x: x { }", "")
                                .map(body -> kind + header + " { " + body + " }")
                                .map(query -> arguments(query, query))));
        return Stream.concat(collected, generated);
    }

    @MethodSource("documents")
    @DisplayName("Only executable definitions belong in a request")
    @ParameterizedTest(name = "{0}")
    void whenParsingRequestThenAgreesOnExecutableSyntax(String name, String source) {
        val actual    = isExecutable(of(source));
        val reference = executable(source);
        switch (name) {
        case "description before operation and variable", "exponent overflow" ->
            assertThat(List.of(TRUE.equals(actual), reference)).as(name).containsExactly(true, false);
        case "variable in variable directive"                                 ->
            assertThat(List.of(TRUE.equals(actual), reference)).as(name).containsExactly(false, true);
        default                                                               ->
            assertThat(TRUE.equals(actual)).as(name).isEqualTo(reference);
        }
    }

    private static boolean executable(String source) {
        try {
            val doc = parse(source);
            return doc.getDefinitions().stream()
                    .allMatch(d -> d instanceof OperationDefinition || d instanceof FragmentDefinition);
        } catch (InvalidSyntaxException | NumberFormatException ignored) {
            return false;
        }
    }

    static Stream<Arguments> schemas() throws IOException {
        val collected = read("schema").map(c -> arguments(c.name(), c.source().value()));
        val generated = Stream.of("Int", "String", "ID", "Float", "Boolean", "[Int!]", "Missing", "Query", "Filter")
                .flatMap(type -> Stream.of("", "!", "=1", "=true", "=null", "! =null", "=[1,2]", "=\"s\"", "={n:1}")
                        .map(suffix -> "input Filter{n:Int} type Query{x(a:" + type + suffix + "):Int}")
                        .map(s -> arguments(s, s)));
        return Stream.concat(collected, generated);
    }

    @MethodSource("schemas")
    @DisplayName("SDL declarations must form a valid schema")
    @ParameterizedTest(name = "{0}")
    void whenCheckingSchemaThenAgreesOnTypeSafety(String name, String source) {
        val actual    = TRUE.equals(((ObjectValue) parseSchema(of(source))).get("isValid"));
        val reference = accepted(source);
        if (STRICT_SCHEMAS.contains(name)) {
            assertThat(List.of(actual, reference)).as(name).containsExactly(false, true);
        } else if (Set.of("declarations for authorization", "custom scalar argument", "external scalar specification")
                .contains(name)) {
            assertThat(List.of(actual, reference)).as(name).containsExactly(true, false);
        } else {
            assertThat(actual).as(name).isEqualTo(reference);
        }
    }

    private static boolean accepted(String source) {
        try {
            executableSchema(source);
            return true;
        } catch (ClassCastException invalidType) {
            assertThat(source).matches(s -> s.contains("enum Query") || s.contains("a:Query"));
            return false;
        } catch (SchemaProblem | InvalidSchemaException | InvalidSyntaxException | NotAnOutputTypeError ignored) {
            return false;
        }
    }

    private static GraphQLSchema executableSchema(String source) {
        val registry = new SchemaParser().parse(source);
        val wiring   = newRuntimeWiring();
        for (val name : List.of("N", "A", "Result")) {
            if (registry.types().containsKey(name))
                wiring.type(name, t -> t.typeResolver(env -> null));
        }
        return new SchemaGenerator().makeExecutableSchema(registry, wiring.build());
    }

    static Stream<Arguments> operations() throws IOException {
        val collected = Stream.concat(read("validation"), read("inspection"))
                .filter(c -> "graphql.validateQuery".equals(c.function())).map(DifferentialTests::request);
        val generated = Stream
                .of("Int", "Float", "ID", "String", "Boolean", "[Int!]", "[ID]", "[[Int]!]!", "Int!", "Status", "Input")
                .flatMap(type -> Stream
                        .of("1", "-1", "1.5", "true", "null", "\"a\"", "A", "[1,2]", "[]", "[null]", "{v:1}", "{}",
                                "2147483648", "$missing")
                        .map(value -> arguments(type + " with " + value, "{x(v:" + value + ")}",
                                "enum Status{A B} input Input{v:Int!} type Query{x(v:" + type + "):Int}")));
        val probes    = Stream.of("{...F} fragment F on Query {ssn}", "{... on Query{x}}",
                "{...A} fragment A on Query{...B} fragment B on Query{...A}", "{ a:x b:x x }",
                "query A{x} mutation B{y}", "{next{...F}} fragment F on Query{next{x}}",
                "{...F} fragment F on Query{__typename}", "{next{x}}", "{next}", "{__schema{queryType{name}}}",
                "{unknown x{y}}").map(query -> arguments(query, query, SCHEMA));
        return Stream.of(collected, generated, probes).flatMap(identity());
    }

    private static Arguments request(Case c) {
        return arguments(c.name(), c.source().value(), ((TextValue) c.parameters().get(1)).value());
    }

    @MethodSource("operations")
    @DisplayName("Every operation must validate, including reads through fragments")
    @ParameterizedTest(name = "{0}")
    void whenValidatingDocumentThenAgreesOnPermittedReads(String name, String query, String schema) {
        val actual   = TRUE.equals(validateQuery(of(query), of(schema)));
        val accepted = new Validator().validateDocument(executableSchema(schema), parse(query), Locale.ROOT).isEmpty();
        if (STRICT_DOCUMENTS.contains(name)) {
            assertThat(List.of(actual, accepted)).as(name).containsExactly(false, true);
        } else {
            assertThat(actual).as(name).isEqualTo(accepted);
        }
    }
}
