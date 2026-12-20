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
package io.sapl.functions.libraries;

import static io.sapl.api.model.Value.error;
import static io.sapl.functions.libraries.GraphQLFunctionLibrary.ERROR_SHA256_NOT_AVAILABLE;
import static io.sapl.functions.libraries.GraphQLFunctionLibrary.MAX_QUERY_SIZE_BYTES;
import static io.sapl.functions.libraries.GraphQLFunctionLibrary.MAX_SCHEMA_SIZE_BYTES;
import static io.sapl.functions.libraries.GraphQLFunctionLibrary.validateQuery;
import static java.security.Security.getProviders;
import static java.security.Security.insertProviderAt;
import static java.security.Security.removeProvider;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Isolated
@DisplayName("GraphQL queries and schemas in authorization policies")
class GraphQLFunctionLibraryTests {

    private static final String MULTI_QUERY       = """
            query {
              shallowBranch: investigator(id: "1") {
                name
                sanity
              }
              deepBranch: investigator(id: "2") {
                tomes {
                  rituals {
                    name
                    consequences
                  }
                }
              }
              mediumBranch: cultist(name: "Cthulhu") {
                rituals {
                  name
                }
              }
            }
            """;
    private static final String OVERSIZED_INTEGER = "9".repeat(NumberValueLimits.MAX_DIGITS + 1);

    private static final String BASIC_SCHEMA = """
            type Query {
              investigator(id: ID!): Investigator
              investigators(first: Int, last: Int, limit: Int): [Investigator]
              tome(title: String!): Tome
              tomes(first: Int, last: Int, limit: Int): [Tome]
              cultist(name: String!): Cultist
              ritual(name: String!): Ritual
            }

            type Mutation {
              performRitual(name: String!, participants: Int!): RitualResult
              banishEntity(name: String!): Boolean
              sealTome(title: String!): Tome
            }

            type Subscription {
              madnessIncreased: MadnessEvent
              entitySummoned: Entity
            }

            type Investigator {
              id: ID!
              name: String!
              sanity: Int!
              forbiddenKnowledge: String
              tomes(first: Int, last: Int, limit: Int): [Tome]
              encounteredEntities(first: Int, last: Int, limit: Int): [Entity]
            }

            type Tome {
              title: String!
              author: String
              dangerLevel: Int!
              contents: String
              rituals: [Ritual]
            }

            type Cultist {
              name: String!
              allegiance: String!
              rituals: [Ritual]
            }

            type Ritual {
              name: String!
              requirements: String!
              consequences: String
            }

            type Entity {
              name: String!
              realm: String!
              power: Int!
            }

            type RitualResult {
              success: Boolean!
              message: String!
            }

            type MadnessEvent {
              investigatorId: ID!
              newSanity: Int!
            }
            """;

    @Test
    @DisplayName("Query validation returns an error value when SHA-256 is unavailable")
    void whenSha256IsUnavailableThenValidationReturnsAnErrorValue() {
        val providers       = List.of(getProviders());
        val sha256Providers = getProviders("MessageDigest.SHA-256");
        try {
            for (val provider : sha256Providers) {
                removeProvider(provider.getName());
            }
            val result = validateQuery(Value.of("{ investigators { name } }"), Value.of(BASIC_SCHEMA));
            assertThat(result).isEqualTo(error(ERROR_SHA256_NOT_AVAILABLE));
        } finally {
            for (val provider : sha256Providers) {
                insertProviderAt(provider, providers.indexOf(provider) + 1);
            }
        }
    }

    @Test
    @DisplayName("The function broker accepts the GraphQL library")
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new GraphQLFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideBasicParsingTestCases")
    @DisplayName("Query analysis reports validity, operation kind and field count")
    void whenParseQueryThenReturnsExpectedResult(String query, String schema, boolean useSchema, boolean expectedValid,
            String expectedOperation, int minFieldCount, String scenario) {
        val result = useSchema ? GraphQLFunctionLibrary.validateQuery(Value.of(query), Value.of(schema))
                : GraphQLFunctionLibrary.analyzeQuery(Value.of(query));

        val parsed = ValueJsonMarshaller.toJsonNode(result);
        assertThat(parsed.get("valid").asBoolean()).isEqualTo(expectedValid);

        if (expectedValid) {
            assertThatObject(parsed).satisfies(
                    actual -> assertThat(actual.get("operation").asString()).isEqualTo(expectedOperation),
                    actual -> assertThat(actual.get("fields").size()).isGreaterThanOrEqualTo(minFieldCount));
        } else {
            assertThat(parsed.get("errors").size()).isGreaterThan(0);
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "analyze, false", "validate, true" })
    @DisplayName("Oversized queries are rejected before parsing")
    void whenQueryExceedsPreparseLimitThenErrorResult(String scenario, boolean useSchema) {
        val oversizedQuery = "query { " + "x".repeat(MAX_QUERY_SIZE_BYTES) + " }";
        val result         = useSchema
                ? GraphQLFunctionLibrary.validateQuery(Value.of(oversizedQuery), Value.of(BASIC_SCHEMA))
                : GraphQLFunctionLibrary.analyzeQuery(Value.of(oversizedQuery));
        val message        = GraphQLFunctionLibrary.ERROR_QUERY_TOO_LARGE.formatted(MAX_QUERY_SIZE_BYTES);
        assertThat(assertInvalidAnalysis(result)).as(scenario)
                .containsExactly(Value.of(GraphQLFunctionLibrary.ERROR_QUERY_PARSE_FAILED.formatted(message)));
    }

    static Stream<Arguments> provideBasicParsingTestCases() {
        return Stream.of(
                // Valid queries with schema
                arguments("query { investigator(id: \"1\") { name sanity } }", BASIC_SCHEMA, true, true, "query", 3,
                        "valid query with schema"),
                arguments("mutation { performRitual(name: \"Summon\", participants: 13) { success } }", BASIC_SCHEMA,
                        true, true, "mutation", 2, "valid mutation with schema"),
                arguments("subscription { madnessIncreased { investigatorId } }", BASIC_SCHEMA, true, true,
                        "subscription", 2, "valid subscription with schema"),

                // Valid queries without schema
                arguments("query { investigator(id: \"1\") { name sanity } }", BASIC_SCHEMA, false, true, "query", 3,
                        "valid query without schema"),
                arguments("{ investigator(id: \"1\") { name } }", BASIC_SCHEMA, false, true, "query", 2,
                        "shorthand query syntax"),

                // Invalid queries
                arguments("query { investigator(id: ", BASIC_SCHEMA, true, false, "", 0, "incomplete query"),
                arguments("query { investigator(id: \"1\") { nonExistentField } }", BASIC_SCHEMA, true, false, "", 0,
                        "invalid field"),
                arguments("type Query { invalid syntax }", BASIC_SCHEMA, true, false, "", 0, "invalid schema syntax"));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("The first operation supplies the operation name")
    @CsvSource({ "query InvestigateArkham { investigator(id: \"1\") { name } }, InvestigateArkham",
            "query { investigator(id: \"1\") { name } }, ''" })
    void whenParseOperationWithNameThenExtractsCorrectName(String query, String expectedName) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("ast").get("operationName").asString()).isEqualTo(expectedName);
    }

    @Test
    @DisplayName("Nested selections expose all requested fields")
    void whenParseNestedFieldsThenExtractsAllFields() {
        val query  = """
                query {
                  investigator(id: "1") {
                    name
                    sanity
                    tomes {
                      title
                      rituals {
                        name
                      }
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val fields = parsed.get("fields");
        assertThat(fields).hasSize(7);

        val fieldNames = new ArrayList<String>();
        fields.forEach(node -> fieldNames.add(node.asString()));

        assertThat(fieldNames).containsExactlyInAnyOrder("investigator", "name", "sanity", "tomes", "title", "rituals",
                "name");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideMetricCalculationTestCases")
    @DisplayName("Selections contribute to the query metrics")
    void whenParseQueryThenCalculatesMetricsCorrectly(String query, String metricName, int expectedValue,
            String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        // Handle nested paths like "security.aliasCount" or "ast.fragmentCount"
        val parts = metricName.split("\\.");
        var node  = parsed;
        for (String part : parts) {
            node = node.get(part);
        }
        assertThat(node.asInt()).isEqualTo(expectedValue);
    }

    static Stream<Arguments> provideMetricCalculationTestCases() {
        return Stream.of(
                arguments("query { investigator(id: \"1\") { name sanity forbiddenKnowledge } }", "fieldCount", 4,
                        "field count"),
                arguments("query { investigator(id: \"1\") { name } tomes { title } }", "security.rootFieldCount", 2,
                        "root field count"),
                arguments(
                        "fragment Details on Investigator { name }\nfragment Info on Tome { title }\nquery { investigator(id: \"1\") { ...Details } }",
                        "ast.fragmentCount", 2, "fragment count"),
                arguments(
                        """
                                query { investigator(id: "1") { name @include(if: true) forbiddenKnowledge @skip(if: false) sanity @deprecated(reason: "test") } }""",
                        "security.directiveCount", 3, "directive count"),
                arguments("query { investigator(id: \"1\") { name } }", "security.aliasCount", 0, "no aliases"),
                arguments(
                        """
                                query { first: investigator(id: "1") { name } second: investigator(id: "2") { name } third: investigator(id: "3") { name } }""",
                        "security.aliasCount", 3, "multiple aliases"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideUnrepresentableNumberQueries")
    @DisplayName("a query with a number the value model cannot hold is an error as a whole")
    void whenQueryHoldsUnrepresentableNumberThenWholeResultIsError(String position, String query) {
        assertThat(GraphQLFunctionLibrary.analyzeQuery(Value.of(query))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> provideUnrepresentableNumberQueries() {
        val numbers   = Map.of("float too large", "1e2001", "negative float too large", "-1e2001",
                "float with too many decimal places", "1e-1001");
        val positions = Map.of("field argument", "{ a(x: %s) }", "nested list and object", "{ a(x: [{ y: [%s] }]) }",
                "pagination argument", "{ a(first: %s) }", "argument of a repeated field", "{ a(x: %s) b: a(x: 1) }",
                "directive argument", "{ a @d(x: %s) }", "inline fragment directive", "{ ... on T @d(x: %s) { a } }",
                "variable default", "query Q($v: Float = %s) { a }", "second operation",
                "query P { a } query Q { b(x: %s) }");
        return positions.entrySet().stream()
                .flatMap(position -> numbers.entrySet().stream()
                        .map(number -> arguments(number.getKey() + " as " + position.getKey(),
                                position.getValue().formatted(number.getValue()))));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("a float of the query keeps its exact value")
    @ValueSource(strings = { "2.50", "0.12345678901234567890123", "1234567890123456.789012345", "1e400", "-1e-400" })
    void whenQueryHoldsFloatThenItsValueIsExact(String literal) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("{ a(x: %s) }".formatted(literal)));

        assertThat(result.toString()).contains(Value.of(new BigDecimal(literal)).toString());
    }

    @Test
    @DisplayName("a valid query with a number the value model cannot hold is an error as a whole")
    void whenValidatedQueryHoldsUnrepresentableNumberThenWholeResultIsError() {
        val schema = Value.of("type Query { a(x: Float): Int }");
        val query  = Value.of("query Q($v: Float = 1e2001) { a(x: $v) }");

        assertThat(GraphQLFunctionLibrary.validateQuery(query, schema)).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideNumbersRefusedByParser")
    @DisplayName("a number the parser refuses makes the query invalid without a nested error")
    void whenParserRefusesNumberThenQueryIsInvalid(String description, String literal) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("{ a(x: %s) }".formatted(literal)));

        assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                analyzed -> assertThat(analyzed).containsEntry("valid", Value.FALSE));
        assertThatCode(() -> ValueJsonMarshaller.toJsonNode(result)).doesNotThrowAnyException();
    }

    static Stream<Arguments> provideNumbersRefusedByParser() {
        return Stream.of(arguments("integer out of bounds", OVERSIZED_INTEGER),
                arguments("negative integer out of bounds", "-" + OVERSIZED_INTEGER),
                arguments("float beyond the exponent range", "1e99999999999"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideLargeRepresentableNumbers")
    @DisplayName("a query with a large number the value model holds is analyzed")
    void whenQueryHoldsLargeRepresentableNumberThenAnalyzed(String description, String literal) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("{ a(x: %s) }".formatted(literal)));

        assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                analyzed -> assertThat(analyzed).containsEntry("valid", Value.TRUE));
    }

    static Stream<Arguments> provideLargeRepresentableNumbers() {
        return Stream.of(arguments("integer with 100 digits", "9".repeat(100)),
                arguments("largest double", "1.7976931348623157e308"));
    }

    @MethodSource("providePaginationOverflowCases")
    @DisplayName("Large pagination limits retain their magnitude")
    @ParameterizedTest(name = "pagination first:{0} reported as {1}")
    void whenPaginationLimitExceedsIntRangeThenReportedFaithfullyNotTruncated(String literal, long expected) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("{ users(first: " + literal + ") { id } }"));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("security").get("maxPaginationLimit").asLong()).isEqualTo(expected);
    }

    static Stream<Arguments> providePaginationOverflowCases() {
        return Stream.of(arguments("4294967297", 4294967297L), arguments("2147483648", 2147483648L));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideDepthTestCases")
    @DisplayName("Depth follows the longest selection path up to the limit")
    void whenParseQueryThenCalculatesDepth(String query, int expectedDepth, String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("depth").asInt()).isEqualTo(expectedDepth);
    }

    static Stream<Arguments> provideDepthTestCases() {
        return Stream.of(
                // Simple queries
                arguments("query { investigator(id: \"1\") { name } }", 2, "simple query"),
                arguments("query { investigator(id: \"1\") { tomes { rituals { name } } } }", 4, "nested query"),

                // Extreme depth (capped at 100)
                arguments(buildDeeplyNestedQuery(150), 100, "extreme depth 150 capped"),
                arguments(buildDeeplyNestedQuery(120), 100, "extreme depth 120 capped"),
                arguments(buildDeeplyNestedQuery(105), 100, "extreme depth 105 capped"),

                // Multiple branches with different depths
                arguments(MULTI_QUERY, 4, "mixed branch depths"));
    }

    private static String buildDeeplyNestedQuery(int nestingLevel) {
        return "query { investigator(id: \"1\") { " + "tomes { ".repeat(nestingLevel) + "title"
                + " }".repeat(nestingLevel) + " } }";
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideIntrospectionTestCases")
    @DisplayName("Introspection fields are distinguished from ordinary fields")
    void whenParseQueryThenDetectsIntrospectionCorrectly(String query, boolean expectedIntrospection, String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("security").get("isIntrospection").asBoolean()).isEqualTo(expectedIntrospection);
    }

    static Stream<Arguments> provideIntrospectionTestCases() {
        return Stream.of(arguments("query { __schema { types { name } } }", true, "schema introspection"),
                arguments("query { investigator(id: \"1\") { __typename name } }", true, "typename introspection"),
                arguments("query { investigator(id: \"1\") { name } }", false, "no introspection"));
    }

    @Test
    @DisplayName("Basic complexity includes field count and depth")
    void whenParseQueryThenCalculatesBasicComplexity() {
        val query  = """
                query {
                  investigator(id: "1") {
                    name
                    tomes {
                      title
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val fieldCount         = parsed.get("fieldCount").asInt();
        val depth              = parsed.get("depth").asInt();
        val expectedComplexity = fieldCount + (depth * GraphQLFunctionLibrary.DEPTH_COMPLEXITY_FACTOR);

        assertThat(parsed.get("complexity").asInt()).isEqualTo(expectedComplexity);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideComplexityTestCases")
    @DisplayName("Field weights contribute to query complexity")
    void whenCalculateWeightedComplexityThenAppliesWeightsCorrectly(String query, String weightsJson,
            int minExpectedComplexity, String scenario) throws JacksonException {
        val parsed     = (ObjectValue) GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val weights    = (ObjectValue) ValueJsonMarshaller
                .fromJsonNode(JsonMapper.builder().build().readTree(weightsJson));
        val complexity = GraphQLFunctionLibrary.complexity(parsed, weights);

        assertThat(complexity).isNotNull().satisfies(actual -> assertThat(((NumberValue) actual).value().intValue())
                .isGreaterThanOrEqualTo(minExpectedComplexity));
    }

    static Stream<Arguments> provideComplexityTestCases() {
        return Stream.of(arguments("""
                query {
                  investigator(id: "1") {
                    name
                    tomes {
                      title
                    }
                  }
                }
                """, """
                {
                  "tomes": 10,
                  "name": 1,
                  "title": 2
                }
                """, 10, "weighted fields"),

                arguments("query { investigator(id: \"1\") { name sanity } }", """
                        {
                          "name": 5
                        }
                        """, 5, "partial weights"),

                arguments("query { investigator(id: \"1\") { name sanity } }", "{}", 2, "no weights"));
    }

    @ParameterizedTest(name = "Weight {0}, depth {1}, complexity {2}")
    @DisplayName("Weighted complexity counts large whole numbers exactly")
    @CsvSource({ "2147483647, 1, 2147483649", "2, 2147483648, 4294967298",
            "9223372036854775808, 1, 9223372036854775810", "0, 0, 0", "3.00, 2.0, 7", "1E1000, 0, 1E1000" })
    void whenComplexityFitsThenReturnExactTotal(BigDecimal weight, BigDecimal depth, BigDecimal expected) {
        assertThat(weightedComplexity(weight, depth)).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> invalidCosts() {
        val invalidWeight = Value.error(GraphQLFunctionLibrary.ERROR_INVALID_FIELD_WEIGHT, "x");
        val invalidDepth  = Value.error(GraphQLFunctionLibrary.ERROR_INVALID_DEPTH);
        return Stream.of(arguments("-1", "1", invalidWeight), arguments("1.5", "1", invalidWeight),
                arguments("1", "-1", invalidDepth), arguments("1", "2.5", invalidDepth),
                arguments("1E1000", "1", Value.error(GraphQLFunctionLibrary.ERROR_COMPLEXITY_OUT_OF_RANGE)));
    }

    @MethodSource("invalidCosts")
    @ParameterizedTest(name = "Weight {0}, depth {1}")
    @DisplayName("Invalid costs and totals outside the SAPL number range yield an error")
    void whenComplexityIsInvalidThenReturnError(BigDecimal weight, BigDecimal depth, ErrorValue expected) {
        assertThat(weightedComplexity(weight, depth)).isEqualTo(expected);
    }

    private static Value weightedComplexity(BigDecimal weight, BigDecimal depth) {
        val parsed = Value.ofObject(Map.of("fields", Value.ofArray(Value.of("x")), "depth", Value.of(depth)));
        return GraphQLFunctionLibrary.complexity(parsed, Value.ofObject(Map.of("x", Value.of(weight))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideComplexityEdgeCases")
    @DisplayName("Complexity uses default costs for missing information")
    void whenCalculateComplexityWithEdgeCasesThenHandlesGracefully(String parsedJson, String weightsJson,
            int expectedComplexity) throws JacksonException {
        val parsed     = (ObjectValue) ValueJsonMarshaller
                .fromJsonNode(JsonMapper.builder().build().readTree(parsedJson));
        val weights    = (ObjectValue) ValueJsonMarshaller
                .fromJsonNode(JsonMapper.builder().build().readTree(weightsJson));
        val complexity = GraphQLFunctionLibrary.complexity(parsed, weights);

        assertThat(complexity).isNotNull().isEqualTo(Value.of(expectedComplexity));
    }

    static Stream<Arguments> provideComplexityEdgeCases() {
        return Stream.of(arguments("""
                {"fields": [], "depth": 0}""", "{}", 0), arguments("{}", "{}", 0), arguments("""
                {"fields": "not-an-array"}""", "{}", 0), arguments("""
                {"fields": ["name"]}""", "{}", 3), arguments("""
                {"fields": ["name", 42, "sanity", null], "depth": 2}""", "{}", 6));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideAliasBatchingTestCases")
    @DisplayName("Aliases contribute to the batching score")
    void whenParseQueryWithAliasesThenCalculatesBatchingMetrics(String query, int expectedAliasCount,
            int expectedBatchingScore, String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(
                actual -> assertThat(actual.get("security").get("aliasCount").asInt()).isEqualTo(expectedAliasCount),
                actual -> assertThat(actual.get("security").get("batchingScore").asInt())
                        .isEqualTo(expectedBatchingScore));
    }

    static Stream<Arguments> provideAliasBatchingTestCases() {
        return Stream.of(arguments("""
                query {
                  inv1: investigator(id: "1") { name }
                  inv2: investigator(id: "2") { name }
                }
                """, 2, 12, "two aliases"),

                arguments("""
                        query {
                          investigator(id: "1") { name }
                          tomes { title }
                        }
                        """, 0, 2, "no aliases"));
    }

    @Test
    @DisplayName("Field arguments are available to authorization policies")
    void whenParseQueryWithArgumentsThenExtractsArguments() {
        val query  = """
                query {
                  investigator(id: "cthulhu-cultist-42") {
                    name
                    tomes(first: 10) {
                      title
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val args = parsed.get("ast").get("arguments");
        assertThatObject(args).satisfies(actual -> assertThat(actual.has("investigator")).isTrue(),
                actual -> assertThat(actual.get("investigator").get("id").asString()).contains("cthulhu-cultist-42"));
    }

    @ResourceLock(Resources.LOCALE)
    @ParameterizedTest(name = "Locale {0}")
    @ValueSource(strings = { "en", "tr-TR" })
    @DisplayName("Pagination recognizes FIRST regardless of the JVM locale")
    void whenPaginationArgumentIsUppercaseThenLimitIsLocaleIndependent(String languageTag) {
        val previous = Locale.getDefault();
        val format   = Locale.getDefault(Locale.Category.FORMAT);
        val display  = Locale.getDefault(Locale.Category.DISPLAY);
        try {
            Locale.setDefault(Locale.forLanguageTag(languageTag));
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("{ f(FIRST: 25) }"));

            assertThat(ValueJsonMarshaller.toJsonNode(result).at("/security/maxPaginationLimit").asInt()).isEqualTo(25);
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.FORMAT, format);
            Locale.setDefault(Locale.Category.DISPLAY, display);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("providePaginationTestCases")
    @DisplayName("Pagination reports the largest requested limit")
    void whenParseQueryWithPaginationThenTracksMaxLimit(String query, int expectedMax, String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("security").get("maxPaginationLimit").asInt()).isEqualTo(expectedMax);
    }

    static Stream<Arguments> providePaginationTestCases() {
        return Stream.of(
                // Basic pagination
                arguments("query { investigators(first: 50) { name } tomes(limit: 100) { title } }", 100,
                        "mixed limits"),
                arguments("query { investigator(id: \"1\") { name } }", 0, "no pagination"),

                // Multiple pagination args
                arguments("query { investigators(first: 10, last: 20, limit: 50) { name } }", 50, "multiple args"),

                // Case-insensitive
                arguments("query { investigators(FIRST: 25) { name } tomes(First: 30) { title } }", 30,
                        "case insensitive"),

                // All pagination arg types
                arguments("query { investigators(first: 42) { name } }", 42, "first arg"),
                arguments("query { investigators(last: 42) { name } }", 42, "last arg"),
                arguments("query { investigators(limit: 42) { name } }", 42, "limit arg"),
                arguments("query { investigators(offset: 42) { name } }", 42, "offset arg"),
                arguments("query { investigators(skip: 42) { name } }", 42, "skip arg"),
                arguments("query { investigators(take: 42) { name } }", 42, "take arg"),

                // Edge cases
                arguments("query { investigators(first: \"not-a-number\") { name } }", 0, "invalid type"),
                arguments("query { investigators(limit: 2147483647) { name } }", Integer.MAX_VALUE, "max int"),
                arguments("query { investigators(first: 999999) { name } }", 999999, "attack scenario"));
    }

    @Test
    @DisplayName("Structured arguments retain their nested values")
    void whenParseArgumentsWithComplexTypesThenPreservesStructure() {
        val query  = """
                query {
                  investigator(
                    filters: {
                      sanityMin: 50,
                      hasKnowledge: true,
                      names: ["Carter", "Ward", "Armitage"]
                    }
                  ) {
                    name
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val args = parsed.get("ast").get("arguments").get("investigator");
        assertThat(args).isNotNull();

        val filters = args.get("filters");
        assertThatObject(filters).satisfies(actual -> assertThat(actual.isObject()).isTrue(),
                actual -> assertThat(actual.get("sanityMin").asInt()).isEqualTo(50),
                actual -> assertThat(actual.get("hasKnowledge").asBoolean()).isTrue(),
                actual -> assertThat(actual.get("names").isArray()).isTrue(),
                actual -> assertThat(actual.get("names")).hasSize(3),
                actual -> assertThat(actual.get("names").get(0).asString()).isEqualTo("Carter"));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("Argument values can be inspected as JSON")
    @ValueSource(strings = { "query { investigator(id: \"1\", filter: null) { name } }",
            "query { investigator(status: ACTIVE) { name } }",
            "query { investigator(coordinates: [[1, 2], [3, 4]]) { name } }",
            "query { investigator(id: $investigatorId) { name } }" })
    void whenParseArgumentsWithEdgeCasesThenHandlesCorrectly(String query) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("valid").asBoolean()).isTrue();
    }

    @Nested
    @DisplayName("Named fragments in query inspections")
    class NamedFragments {

        @Test
        @DisplayName("A validated query exposes a sensitive field selected only through a fragment")
        void whenFragmentSelectsSensitiveFieldThenPolicySeesIt() {
            val result = GraphQLFunctionLibrary.validateQuery(Value.of("{ ...F } fragment F on Query { ssn }"),
                    Value.of("type Query { ssn: String }"));

            assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                    query -> assertThat(query).containsEntry("valid", Value.TRUE)
                            .containsEntry("fields", Value.ofArray(Value.of("ssn")))
                            .containsEntry("fieldCount", Value.of(1)).containsEntry("depth", Value.of(1))
                            .containsEntry("complexity", Value.of(3)));
        }

        @Test
        @DisplayName("Repeated transitive spreads count at their own depth and preserve definition fields")
        void whenSpreadAtDifferentDepthsThenCountEverySelectionInOrder() {
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of("""
                    query Public { name ...Details }
                    query Private { owner { ...Details } email }
                    fragment Details on User { id ...Contact }
                    fragment Contact on User { address { street } }
                    fragment Unused on User { password }
                    """));

            assertThat(result).isInstanceOfSatisfying(ObjectValue.class, query -> {
                assertThat(query).containsEntry("valid", Value.TRUE).containsEntry("fieldCount", Value.of(9))
                        .containsEntry("depth", Value.of(3)).containsEntry("complexity", Value.of(15))
                        .containsEntry("fields",
                                Value.ofArray(Value.of("name"), Value.of("id"), Value.of("address"), Value.of("street"),
                                        Value.of("owner"), Value.of("id"), Value.of("address"), Value.of("street"),
                                        Value.of("email")))
                        .satisfies(actual -> assertThat((ObjectValue) actual.get("security"))
                                .containsEntry("rootFieldCount", Value.of(5)));
                assertThat(GraphQLFunctionLibrary.complexity(query, Value.ofObject(Map.of("street", Value.of(5)))))
                        .isEqualTo(Value.of(23));
                val fragments = ValueJsonMarshaller.toJsonNode(query).at("/ast/fragments");
                assertThatObject(fragments).satisfies(
                        actual -> assertThat(actual.propertyNames()).containsExactlyInAnyOrder("Details", "Contact",
                                "Unused"),
                        actual -> assertThat(actual.at("/Details/fields")).extracting(JsonNode::asString)
                                .containsExactly("id"));
            });
        }

        @Test
        @DisplayName("Spreads and their selections contribute directives, aliases, arguments and introspection")
        void whenRepeatedSpreadsThenSecurityMetricsMatchDirectSelections() {
            val schema = Value.of("type Query { users(first: Int): [User] } type User { id: ID }");
            val result = GraphQLFunctionLibrary.validateQuery(Value.of("""
                    { ...Page @include(if: true) users(first: 1) { id } ...Page }
                    fragment Page on Query { page: users(first: 80) @skip(if: false) { ... on User { __typename } } }
                    """), schema);
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            assertThatObject(parsed).satisfies(actual -> assertThat(actual.get("valid").asBoolean()).isTrue(),
                    actual -> assertThat(actual.get("depth").asInt()).isEqualTo(3),
                    actual -> assertThat(actual.at("/ast/arguments/users/first").asInt()).isEqualTo(80),
                    actual -> assertThat(actual.at("/ast/types")).extracting(JsonNode::asString).contains("User"),
                    actual -> assertThat(actual.at("/ast/directives")).extracting(d -> d.get("name").asString())
                            .containsExactly("include", "skip", "skip"),
                    actual -> assertThat(actual.at("/security/aliasCount").asInt()).isEqualTo(2),
                    actual -> assertThat(actual.at("/security/rootFieldCount").asInt()).isEqualTo(3),
                    actual -> assertThat(actual.at("/security/batchingScore").asInt()).isEqualTo(13),
                    actual -> assertThat(actual.at("/security/maxPaginationLimit").asInt()).isEqualTo(80),
                    actual -> assertThat(actual.at("/security/isIntrospection").asBoolean()).isTrue(),
                    actual -> assertThat(actual.at("/security/directiveCount").asInt()).isEqualTo(3),
                    actual -> assertThat(actual.at("/security/directivesPerField").asDouble()).isEqualTo(0.5));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("Unresolvable spreads invalidate the whole analysis")
        @ValueSource(strings = { "{ ...Missing }", "{ id ...Missing }", "{ user { ... on User { ...Missing } } }",
                "{ ...F } fragment F on Query { id ...Missing }",
                "query A { id } query B { ...F } fragment F on Query { user { ...Missing } }",
                "{ ...F } fragment F on Query { ...F }",
                "{ id ...F } fragment F on Query { ...G } fragment G on Query { ...F }",
                "{ ...F } fragment F on Query { user { ... on User { ...F } } }" })
        void whenUnknownOrCyclicSpreadThenNoPartialMetrics(String query) {
            assertInvalidAnalysis(GraphQLFunctionLibrary.analyzeQuery(Value.of(query)));
        }

        @Test
        @DisplayName("Schema validation rejects a missing fragment even at the end of a long chain")
        void whenDeepChainEndsInUnknownSpreadThenValidationFails() {
            val query = new StringBuilder("{ ...F0 }");
            for (var i = 0; i < 1400; i++) {
                query.append(" fragment F").append(i).append(" on Query { ...F").append(i + 1).append(" }");
            }

            assertInvalidAnalysis(GraphQLFunctionLibrary.validateQuery(Value.of(query.toString()),
                    Value.of("type Query { id: ID }")));
        }

        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "Validate against schema = {0}")
        @DisplayName("A fragment expansion of exactly 512 KiB includes every field")
        void whenExpansionReachesLimitThenAllOccurrencesCount(boolean validate) {
            val result = inspectExpansion(validate, "");

            assertThat(result).isInstanceOfSatisfying(ObjectValue.class, query -> assertThat(query)
                    .containsEntry("valid", Value.TRUE).containsEntry("fieldCount", Value.of(513)));
        }

        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "Validate against schema = {0}")
        @DisplayName("One extra byte across the expanded fragments invalidates the query")
        void whenExpansionExceedsLimitByOneByteThenRejectQuery(boolean validate) {
            assertExpansionLimitExceeded(inspectExpansion(validate, "x"));
        }

        private static Stream<Arguments> excessiveExpansions() {
            val repeatedDirective = """
                    query A { ...F }
                    query B { ...F }
                    fragment F on Query { id @tag(value: "payload") }
                    """.replace("payload", "x".repeat(MAX_QUERY_SIZE_BYTES / 2));
            return Stream.of(arguments("directive arguments across operations", repeatedDirective),
                    arguments("wide acyclic fragment graph", buildDiamondFragmentLattice(120)));
        }

        @Timeout(5)
        @ParameterizedTest(name = "{0}")
        @MethodSource("excessiveExpansions")
        @DisplayName("Repeated selections share a single expansion budget")
        void whenExpansionExceedsBudgetThenRejectQuery(String scenario, String query) {
            assertExpansionLimitExceeded(GraphQLFunctionLibrary.analyzeQuery(Value.of(query)));
        }

        private static Value inspectExpansion(boolean validate, String extra) {
            // Each compact branch takes 13 bytes. The tail fills the gap left by the last branch.
            val query = new StringBuilder("{ ...F0 ...Tail }");
            for (var i = 0; i < 9; i++) {
                query.append(" fragment F").append(i).append(" on Query { ...F").append(i + 1).append(" ...F")
                        .append(i + 1).append(" }");
            }
            val document = Value.of(query + " fragment F9 on Query { " + "x".repeat(1024 - 13 - 5) + ":id }"
                    + " fragment Tail on Query { lastPage" + extra + ":id }");
            return validate ? GraphQLFunctionLibrary.validateQuery(document, Value.of("type Query { id: ID }"))
                    : GraphQLFunctionLibrary.analyzeQuery(document);
        }
    }

    private static void assertExpansionLimitExceeded(Value result) {
        val message = GraphQLFunctionLibrary.ERROR_FRAGMENT_EXPANSION_TOO_LARGE.formatted(MAX_QUERY_SIZE_BYTES);
        assertThat(assertInvalidAnalysis(result))
                .containsExactly(Value.of(GraphQLFunctionLibrary.ERROR_QUERY_PARSE_FAILED.formatted(message)));
    }

    private static ArrayValue assertInvalidAnalysis(Value result) {
        assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                query -> assertThat(query).containsEntry("valid", Value.FALSE).containsEntry("fieldCount", Value.of(0))
                        .containsEntry("fields", Value.ofArray()).containsEntry("depth", Value.of(0))
                        .containsEntry("complexity", Value.of(0))
                        .satisfies(actual -> assertThat((ArrayValue) actual.get("errors")).isNotEmpty()));
        return (ArrayValue) ((ObjectValue) result).get("errors");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideFragmentCircularityTestCases")
    @DisplayName("Fragment cycles are distinguished from acyclic references")
    void whenParseQueryWithFragmentsThenDetectsCircularityCorrectly(String query, boolean expectedCircular,
            String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("security").get("hasCircularFragments").asBoolean()).isEqualTo(expectedCircular);
    }

    static Stream<Arguments> provideFragmentCircularityTestCases() {
        return Stream.of(arguments("""
                fragment InvestigatorWithTomes on Investigator {
                  name
                  tomes {
                    ...TomeWithRituals
                  }
                }

                fragment TomeWithRituals on Tome {
                  title
                  rituals {
                    name
                    investigator {
                      ...InvestigatorWithTomes
                    }
                  }
                }

                query {
                  investigator(id: "1") {
                    ...InvestigatorWithTomes
                  }
                }
                """, true, "circular fragments"),

                arguments("""
                        fragment SelfRef on Investigator {
                          name
                          ... SelfRef
                        }

                        query {
                          investigator(id: "1") {
                            ...SelfRef
                          }
                        }
                        """, true, "self-referencing fragment"),

                arguments("""
                        fragment BasicInfo on Investigator {
                          name
                          sanity
                        }

                        query {
                          investigator(id: "1") {
                            ...BasicInfo
                          }
                        }
                        """, false, "non-circular fragments"),

                arguments("query { investigator(id: \"1\") { name } }", false, "no fragments"));
    }

    @Test
    @DisplayName("Fragment definitions expose their type and fields")
    void whenParseQueryWithFragmentsThenExtractsFragmentDetails() {
        val query  = """
                fragment InvestigatorDetails on Investigator {
                  name
                  sanity
                }

                query {
                  investigator(id: "1") {
                    ...InvestigatorDetails
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val fragments = parsed.get("ast").get("fragments");
        assertThatObject(fragments).satisfies(actual -> assertThat(actual.has("InvestigatorDetails")).isTrue(),
                actual -> assertThat(actual.get("InvestigatorDetails").get("typeName").asString())
                        .isEqualTo("Investigator"),
                actual -> assertThat(actual.get("InvestigatorDetails").get("fields")).hasSize(2));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideDirectiveTestCases")
    @DisplayName("Directive metrics reflect directive use on selections")
    void whenParseQueryWithDirectivesThenAnalyzesCorrectly(String query, int expectedCount, double minRatio,
            String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(
                actual -> assertThat(actual.get("security").get("directiveCount").asInt()).isEqualTo(expectedCount),
                actual -> assertThat(actual.get("security").get("directivesPerField").asDouble())
                        .isGreaterThanOrEqualTo(minRatio));
    }

    static Stream<Arguments> provideDirectiveTestCases() {
        return Stream.of(
                // No directives
                arguments("query { investigator(id: \"1\") { name } }", 0, 0.0, "no directives"),

                // Multiple directives on fields
                arguments("""
                        query {
                          investigator(id: "1") {
                            name @include(if: true)
                            sanity @include(if: true) @skip(if: false)
                          }
                        }
                        """, 3, 1.0, "multiple directives on fields"),

                // Directives on inline fragments
                arguments("""
                        query {
                          investigator(id: "1") {
                            ... @include(if: true) @skip(if: false) {
                              name
                              sanity
                            }
                          }
                        }
                        """, 2, 0.5, "directives on inline fragments"),

                // Directive abuse (attack scenario)
                arguments("query { investigator(id: \"1\") { " + "name " + "@include(if: true) ".repeat(50) + "} }", 50,
                        10.0, "directive abuse attack"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideVariableTestCases")
    @DisplayName("Variable definitions expose their default values")
    void whenParseQueryWithVariablesThenExtractsDefaults(String query, Map<String, Object> expectedVariables,
            String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val variables = parsed.get("ast").get("variables");
        assertThat(variables).hasSize(expectedVariables.size());

        expectedVariables.forEach((name, value) -> {
            assertThat(variables.has(name)).isTrue();
            switch (value) {
            case Integer intVal   -> assertThat(variables.get(name).asInt()).isEqualTo(intVal);
            case String strVal    -> assertThat(variables.get(name).asString()).isEqualTo(strVal);
            case Boolean boolVal  -> assertThat(variables.get(name).asBoolean()).isEqualTo(boolVal);
            case Double doubleVal -> assertThat(variables.get(name).asDouble()).isEqualTo(doubleVal);
            default               -> {
                /* no-op */}
            }
        });
    }

    static Stream<Arguments> provideVariableTestCases() {
        return Stream.of(
                // With defaults
                arguments(
                        "query($id: ID = \"default-investigator\", $includeDetails: Boolean = true) { investigator(id: $id) { name } }",
                        Map.of("id", "default-investigator", "includeDetails", true), "with defaults"),

                // Without defaults (not included)
                arguments("query($id: ID!, $name: String!) { investigator(id: $id) { name } }", Map.of(),
                        "without defaults"),

                // Mixed types
                arguments(
                        """
                                query($intVar: Int = 42, $strVar: String = "test", $boolVar: Boolean = true, $floatVar: Float = 2.5) { investigator(id: "1") { name } }""",
                        Map.of("intVar", 42, "strVar", "test", "boolVar", true, "floatVar", 2.5), "mixed types"),

                // Partial defaults
                arguments(
                        "query($limit: Int, $offset: Int = 10, $nameFilter: String = \"default\") { investigators(limit: $limit, offset: $offset) { name } }",
                        Map.of("offset", 10, "nameFilter", "default"), "partial defaults"),

                // No variables
                arguments("query { investigator(id: \"1\") { name } }", Map.of(), "no variables"));
    }

    @Test
    @DisplayName("Inline fragment type conditions are visible to policies")
    void whenParseQueryWithInlineFragmentsThenExtractsTypes() {
        val query  = """
                query {
                  investigator(id: "1") {
                    ... on Investigator {
                      name
                      sanity
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val types = parsed.get("ast").get("types");
        assertThat(types.size()).isGreaterThan(0);
    }

    @Test
    @DisplayName("An investigation query exposes its requested data")
    void whenParseTypicalInvestigationQueryThenAnalyzesCorrectly() {
        val query  = """
                query InvestigateArkham($investigatorId: ID!) {
                  investigator(id: $investigatorId) {
                    name
                    sanity
                    tomes(first: 10) {
                      title
                      dangerLevel
                      author
                    }
                    encounteredEntities(limit: 5) {
                      name
                      realm
                      power
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.validateQuery(Value.of(query), Value.of(BASIC_SCHEMA));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(actual -> assertThat(actual.get("valid").asBoolean()).isTrue(),
                actual -> assertThat(actual.get("operation").asString()).isEqualTo("query"),
                actual -> assertThat(actual.get("depth").asInt()).isLessThanOrEqualTo(5),
                actual -> assertThat(actual.get("security").get("maxPaginationLimit").asInt()).isEqualTo(10),
                actual -> assertThat(actual.get("security").get("isIntrospection").asBoolean()).isFalse());
    }

    @Test
    @DisplayName("Sensitive fields can be detected across nested selections")
    void whenAnalyzeQueryForSensitiveFieldsThenDetectsForbiddenKnowledge() {
        val query  = """
                query {
                  investigator(id: "1") {
                    name
                    forbiddenKnowledge
                    sanity
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.validateQuery(Value.of(query), Value.of(BASIC_SCHEMA));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val fields = parsed.get("fields");
        assertThat(fields).extracting(JsonNode::asString).contains("forbiddenKnowledge");
    }

    @Test
    @DisplayName("Weighted complexity identifies queries over a policy limit")
    void whenEnforceComplexityLimitThenDetectsViolation() throws JacksonException {
        val query   = """
                query {
                  investigator(id: "1") {
                    tomes {
                      title
                      rituals {
                        name
                      }
                    }
                  }
                }
                """;
        val parsed  = (ObjectValue) GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val weights = (ObjectValue) ValueJsonMarshaller.fromJsonNode(JsonMapper.builder().build().readTree("""
                {
                  "tomes": 50,
                  "rituals": 30
                }
                """));

        val complexity = GraphQLFunctionLibrary.complexity(parsed, weights);

        assertThat(complexity).isNotNull()
                .satisfies(actual -> assertThat(((NumberValue) actual).value().intValue()).isGreaterThan(50));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideMaliciousQueryTestCases")
    @DisplayName("Repeated selections are reflected in security metrics")
    void whenParseMaliciousQueryThenDetectsThreatIndicators(String queryTemplate, int repetitions, String metric,
            int minExpectedValue, String scenario) {
        val query  = buildRepeatedQuery(queryTemplate, repetitions);
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        // Handle nested paths
        val parts = metric.split("\\.");
        var node  = parsed;
        for (String part : parts) {
            node = node.get(part);
        }
        assertThat(node.asInt()).isGreaterThanOrEqualTo(minExpectedValue);
    }

    static Stream<Arguments> provideMaliciousQueryTestCases() {
        return Stream.of(
                arguments("investigator%d: investigator(id: \"%d\") { name sanity }", 100, "security.aliasCount", 100,
                        "alias batching attack"),
                arguments("investigator%d: investigator(id: \"%d\") { name sanity }", 100, "security.batchingScore",
                        500, "batching score attack"),
                arguments("name ", 120, "fieldCount", 100, "field repetition attack"),
                arguments("tomes { ", 150, "depth", 100, "depth bomb attack"));
    }

    private static String buildRepeatedQuery(String template, int repetitions) {
        val queryBuilder = new StringBuilder("query {\n");

        if (template.contains("%d")) {
            for (int i = 1; i <= repetitions; i++) {
                queryBuilder.append("  ").append(String.format(template, i, i)).append('\n');
            }
        } else if (template.startsWith("tomes")) {
            queryBuilder.append("investigator(id: \"1\") { ");
            queryBuilder.append(template.repeat(repetitions));
            queryBuilder.append("title");
            queryBuilder.append(" }".repeat(repetitions));
            queryBuilder.append(" }");
        } else {
            queryBuilder.append("investigator(id: \"1\") { ");
            queryBuilder.append(template.repeat(repetitions));
            queryBuilder.append('}');
        }

        queryBuilder.append('}');
        return queryBuilder.toString();
    }

    @Test
    @DisplayName("A single document can trigger multiple security indicators")
    void whenParseCombinedAttackQueryThenDetectsMultipleThreatIndicators() {
        val query  = """
                query MaliciousQuery {
                  inv1: investigator(id: "1") {
                    name @include(if: true) @skip(if: false)
                    tomes(first: 999999) {
                      title
                      rituals {
                        name
                        cultist {
                          name
                          rituals {
                            name
                          }
                        }
                      }
                    }
                  }
                  inv2: investigator(id: "2") {
                    name @include(if: true)
                    tomes(limit: 888888) {
                      title
                    }
                  }
                }
                """;
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(actual -> assertThat(actual.get("depth").asInt()).isGreaterThan(4),
                actual -> assertThat(actual.get("security").get("aliasCount").asInt()).isGreaterThan(0),
                actual -> assertThat(actual.get("security").get("directiveCount").asInt()).isGreaterThan(0),
                actual -> assertThat(actual.get("security").get("maxPaginationLimit").asInt()).isGreaterThan(800000));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideEdgeCaseTestCases")
    @DisplayName("GraphQL syntax distinguishes names from string content")
    void whenParseEdgeCasesThenHandlesCorrectly(String query, boolean shouldBeValid, String scenario) {
        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("valid").asBoolean()).isEqualTo(shouldBeValid);
    }

    static Stream<Arguments> provideEdgeCaseTestCases() {
        return Stream.of(
                // Comments
                arguments("""
                        # This is a comment about Cthulhu
                        query {
                          # Query the investigator
                          investigator(id: "1") {
                            name # The investigator's name
                            sanity
                          }
                        }
                        """, true, "query with comments"),

                // Special characters in strings
                arguments("query { investigator(id: \"The \\\"Dreamer\\\" of R'lyeh\") { name } }", true,
                        "escaped quotes"),
                arguments("query { investigator(id: \"克苏鲁\") { name } }", true, "Chinese characters in string"),
                arguments("query { investigator(id: \"ℵ查询א\") { name } }", true, "unicode in string"),
                arguments("query { investigator(id: \"Поиск\") { name } }", true, "Cyrillic in string"),
                arguments("query { investigator(id: \"🔮\") { name } }", true, "emoji in string"),

                // Invalid unicode in operation names (per GraphQL spec)
                arguments("query ℵ查询 { investigator(id: \"1\") { name } }", false,
                        "unicode in operation name (invalid)"),
                arguments("query Поиск { investigator(id: \"1\") { name } }", false,
                        "Cyrillic in operation name (invalid)"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideInvalidSchemaTestCases")
    @DisplayName("Query validation rejects malformed schemas")
    void whenParseWithInvalidSchemaThenReturnsError(String query, String schema) {
        val result = GraphQLFunctionLibrary.validateQuery(Value.of(query), Value.of(schema));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThat(parsed.get("valid").asBoolean()).isFalse();
    }

    static Stream<Arguments> provideInvalidSchemaTestCases() {
        return Stream.of(arguments("query { investigator(id: \"1\") { name } }", ""),
                arguments("query { investigator(id: \"1\") { name } }", "type Query { investigator(id: ID! }"));
    }

    @Test
    @DisplayName("A valid schema is accepted")
    void whenParseValidSchemaThenReturnsValidResult() {
        val result = GraphQLFunctionLibrary.parseSchema(Value.of(BASIC_SCHEMA));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(actual -> assertThat(actual.get("valid").asBoolean()).isTrue(),
                actual -> assertThat(actual.get("ast")).isNotNull());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @DisplayName("Invalid schemas produce validation errors")
    @ValueSource(strings = { "type Query { invalid syntax }", "type Query {", "", "   \n\t  " })
    void whenParseInvalidSchemaThenReturnsError(String schema) {
        val result = GraphQLFunctionLibrary.parseSchema(Value.of(schema));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        assertThatObject(parsed).satisfies(actual -> assertThat(actual.get("valid").asBoolean()).isFalse(),
                actual -> assertThat(actual.get("errors").size()).isGreaterThan(0));
    }

    @Test
    @DisplayName("Schema analysis exposes type definitions")
    void whenParseSchemaThenExtractsTypes() {
        val result = GraphQLFunctionLibrary.parseSchema(Value.of(BASIC_SCHEMA));
        val parsed = ValueJsonMarshaller.toJsonNode(result);

        val ast = parsed.get("ast");
        assertThatObject(ast).satisfies(actual -> assertThat(actual.has("types")).isTrue(),
                actual -> assertThat(actual.get("types").size()).isGreaterThan(0));
    }

    @Test
    @DisplayName("Schema analysis exposes directive definitions")
    void whenParseSchemaWithDirectivesThenExtractsDirectives() {
        val schemaWithDirectives = """
                directive @auth(requires: String!) on FIELD_DEFINITION

                type Query {
                  investigator(id: ID!): Investigator
                }

                type Investigator {
                  id: ID!
                  name: String!
                }
                """;
        val result               = GraphQLFunctionLibrary.parseSchema(Value.of(schemaWithDirectives));

        val parsed = ValueJsonMarshaller.toJsonNode(result);
        assertThat(parsed.get("valid").asBoolean()).isTrue();
        val ast = parsed.get("ast");
        assertThat(ast.has("directives")).isTrue();
    }

    @Test
    @DisplayName("Custom scalar declarations are accepted")
    void whenParseSchemaWithScalarsThenIncludesScalars() {
        val schemaWithScalars = """
                scalar DateTime
                scalar JSON

                type Query {
                  investigator(id: ID!): Investigator
                }

                type Investigator {
                  id: ID!
                  lastSeen: DateTime
                  metadata: JSON
                }
                """;
        val result            = GraphQLFunctionLibrary.parseSchema(Value.of(schemaWithScalars));

        val parsed = ValueJsonMarshaller.toJsonNode(result);
        assertThat(parsed.get("valid").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("A schema over the byte limit returns a schema error")
    void whenParseSchemaExceedsMaximumSizeThenReturnsError() {
        val schema  = Value.of("#" + "x".repeat(MAX_SCHEMA_SIZE_BYTES));
        val message = GraphQLFunctionLibrary.ERROR_SCHEMA_TOO_LARGE.formatted(MAX_SCHEMA_SIZE_BYTES);

        assertThat(GraphQLFunctionLibrary.parseSchema(schema)).isInstanceOfSatisfying(ObjectValue.class,
                result -> assertThat(result).containsEntry("valid", Value.FALSE)
                        .containsEntry("ast", Value.EMPTY_OBJECT)
                        .containsEntry("errors", Value.ofArray(Value.of(message))));
    }

    @Test
    @DisplayName("Validation rejects an oversized schema before computing metrics")
    void whenValidatingWithOversizedSchemaThenNoMetrics() {
        val schema  = Value.of("#" + "x".repeat(MAX_SCHEMA_SIZE_BYTES));
        val message = GraphQLFunctionLibrary.ERROR_SCHEMA_TOO_LARGE.formatted(MAX_SCHEMA_SIZE_BYTES);
        val result  = GraphQLFunctionLibrary.validateQuery(Value.of("{ x }"), schema);

        assertThat(assertInvalidAnalysis(result))
                .containsExactly(Value.of(GraphQLFunctionLibrary.ERROR_QUERY_PARSE_FAILED.formatted(message)));
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    @DisplayName("A query with many nested selections completes within the deadline")
    void whenParseComplexQueryThenCompletesQuickly() {
        val queryBuilder = new StringBuilder("query ComplexQuery {\n");
        for (int i = 0; i < 20; i++) {
            queryBuilder.append(String.format("""
                    investigator%d: investigator(id: "%d") {
                      name
                      sanity
                      tomes(first: 10) {
                        title
                        dangerLevel
                        rituals {
                          name
                        }
                      }
                    }
                    """, i, i));
        }
        queryBuilder.append('}');

        val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(queryBuilder.toString()));

        assertThat(ValueJsonMarshaller.isJsonCompatible(result)).isTrue();
    }

    @Test
    @Timeout(value = 1, unit = TimeUnit.SECONDS)
    @DisplayName("Repeated query analysis completes within the deadline")
    void whenParseMultipleTimesThenCompletesQuickly() {
        val query = """
                query {
                  investigator(id: "1") {
                    name
                    sanity
                    tomes {
                      title
                    }
                  }
                }
                """;

        for (int i = 0; i < 100; i++) {
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));

            assertThat(ValueJsonMarshaller.isJsonCompatible(result)).isTrue();
        }
    }

    @Nested
    @DisplayName("Multi-operation documents reflect worst-case security metrics")
    class MultiOperationAggregation {

        private static final String SCHEMA = "type Query { x: Int } type Mutation { y: Int } type Subscription { z: Int }";

        @ParameterizedTest(name = "Validate against schema = {0}, {1}")
        @DisplayName("Mixed operation kinds invalidate the whole document")
        @CsvSource({ "false, query A { x } mutation B { y }", "true, query A { x } mutation B { y }",
                "false, mutation A { y } subscription B { z }", "true, mutation A { y } subscription B { z }",
                "false, subscription A { z } subscription B { z } query C { x }",
                "true, subscription A { z } subscription B { z } query C { x }" })
        void whenOperationKindsDifferThenDocumentIsInvalid(boolean validate, String document) {
            val query  = Value.of(document);
            val result = validate ? GraphQLFunctionLibrary.validateQuery(query, Value.of(SCHEMA))
                    : GraphQLFunctionLibrary.analyzeQuery(query);

            assertThat(assertInvalidAnalysis(result))
                    .containsExactly(Value.of(GraphQLFunctionLibrary.ERROR_MIXED_OPERATION_KINDS));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource({ "query, x", "mutation, y", "subscription, z" })
        @DisplayName("Operations of the same kind share one operation value")
        void whenOperationKindsMatchThenDocumentIsValid(String kind, String field) {
            val query = Value.of("%1$s A { %2$s } %1$s B { %2$s }".formatted(kind, field));

            assertThat(new Value[] { GraphQLFunctionLibrary.analyzeQuery(query),
                    GraphQLFunctionLibrary.validateQuery(query, Value.of(SCHEMA)) })
                    .allSatisfy(result -> assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                            parsed -> assertThat(parsed).containsEntry("valid", Value.TRUE)
                                    .containsEntry("operation", Value.of(kind))
                                    .containsEntry("fieldCount", Value.of(2))));
        }

        @Test
        @DisplayName("depth reflects the deepest operation, not the first")
        void whenDocumentHasMultipleOperationsThenDepthIsWorstCase() {
            val query  = """
                    query Safe {
                      investigator(id: "1") {
                        name
                      }
                    }

                    query Attack {
                      investigator(id: "1") {
                        tomes {
                          rituals {
                            investigator {
                              tomes {
                                title
                              }
                            }
                          }
                        }
                      }
                    }
                    """;
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            assertThat(parsed.get("depth").asInt()).isGreaterThanOrEqualTo(6);
        }

        @Test
        @DisplayName("fields are the union across all operations")
        void whenDocumentHasMultipleOperationsThenFieldsAreUnion() {
            val query  = """
                    query Safe {
                      investigator(id: "1") {
                        name
                      }
                    }

                    query Attack {
                      investigator(id: "1") {
                        ssn
                      }
                    }
                    """;
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            val fieldNames = new ArrayList<String>();
            parsed.get("fields").forEach(node -> fieldNames.add(node.asString()));
            assertThat(fieldNames).contains("name", "ssn");
        }

        @Test
        @DisplayName("introspection is flagged when any operation is introspective")
        void whenAnyOperationIsIntrospectionThenFlagged() {
            val query  = """
                    query Safe {
                      investigator(id: "1") {
                        name
                      }
                    }

                    query Probe {
                      __schema {
                        types {
                          name
                        }
                      }
                    }
                    """;
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            assertThat(parsed.get("security").get("isIntrospection").asBoolean()).isTrue();
        }

        @Test
        @DisplayName("pagination limit reflects the largest across all operations")
        void whenOperationsHaveDifferentPaginationThenMaxIsWorstCase() {
            val query  = """
                    query Safe {
                      investigator(id: "1") {
                        tomes(first: 5) {
                          title
                        }
                      }
                    }

                    query Attack {
                      investigator(id: "1") {
                        tomes(first: 9999) {
                          title
                        }
                      }
                    }
                    """;
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            assertThat(parsed.get("security").get("maxPaginationLimit").asInt()).isEqualTo(9999);
        }

        @Test
        @DisplayName("circular fragments are flagged when any operation reaches them")
        void whenCircularFragmentReachableFromAnyOperationThenFlagged() {
            val query  = """
                    fragment Loop on Investigator {
                      name
                      ...Loop
                    }

                    query Safe {
                      investigator(id: "1") {
                        name
                      }
                    }

                    query Attack {
                      investigator(id: "1") {
                        ...Loop
                      }
                    }
                    """;
            val result = GraphQLFunctionLibrary.analyzeQuery(Value.of(query));
            val parsed = ValueJsonMarshaller.toJsonNode(result);

            assertThat(parsed.get("security").get("hasCircularFragments").asBoolean()).isTrue();
        }
    }

    private static String buildDiamondFragmentLattice(int levels) {
        val builder = new StringBuilder("query { investigator(id: \"1\") { ...A0 ...B0 } }\n");
        for (int i = 0; i < levels; i++) {
            builder.append("fragment A").append(i).append(" on Investigator { name ...A").append(i + 1).append(" ...B")
                    .append(i + 1).append(" }\n");
            builder.append("fragment B").append(i).append(" on Investigator { name ...A").append(i + 1).append(" ...B")
                    .append(i + 1).append(" }\n");
        }
        builder.append("fragment A").append(levels).append(" on Investigator { name }\n");
        builder.append("fragment B").append(levels).append(" on Investigator { name }\n");
        return builder.toString();
    }
}
