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

import static graphql.language.AstPrinter.printAstCompact;
import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.of;
import static io.sapl.api.model.Value.ofArray;
import static java.lang.Math.clamp;
import static java.lang.Math.max;
import static java.math.BigDecimal.valueOf;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Map.entry;
import static java.util.Objects.requireNonNullElse;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import graphql.language.*;
import graphql.language.BooleanValue;
import graphql.language.NullValue;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.validation.Validator;
import org.jspecify.annotations.Nullable;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.*;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * GraphQL query parsing and analysis for authorization policies.
 * <p>
 * Provides query inspection capabilities including field analysis, complexity
 * calculation, and security metrics for
 * authorization decisions based on GraphQL query characteristics.
 */
@FunctionLibrary(name = GraphQLFunctionLibrary.NAME, description = GraphQLFunctionLibrary.DESCRIPTION, libraryDocumentation = GraphQLFunctionLibrary.DOCUMENTATION)
public class GraphQLFunctionLibrary {

    public static final String NAME = "graphql";

    public static final String DESCRIPTION = "GraphQL query parsing and analysis for authorization policies.";

    public static final String DOCUMENTATION = """
            # GraphQL Function Library for SAPL

            Parses GraphQL queries and extracts security metrics for authorization policy decisions.

            ## Basic Usage

            ```sapl
            var gql = graphql.validateQuery(resource.query, resource["schema"]);

            // Access properties directly
            gql.valid;                  // boolean: query validity
            gql.fields;                 // array: all field names
            gql.depth;                  // integer: maximum nesting depth
            gql.operation;              // string: operation type (query/mutation/subscription)
            gql.complexity;             // integer: complexity score

            // Security metrics
            gql.security.aliasCount;             // integer: aliased field count
            gql.security.batchingScore;          // integer: batching attack indicator
            gql.security.maxPaginationLimit;     // integer: highest pagination limit
            gql.security.hasCircularFragments;   // boolean: circular fragment detection
            gql.security.isIntrospection;        // boolean: introspection query
            gql.security.directiveCount;         // integer: directive count
            gql.security.directivesPerField;     // number: average directives per field

            // AST details
            gql.ast.operationName;      // string: operation name
            gql.ast.types;              // array: types used
            gql.ast.variables;          // object: variable definitions
            gql.ast.arguments;          // object: field arguments
            gql.ast.fragments;          // object: fragment definitions
            gql.ast.directives;         // array: directive details
            ```

            ## Functions

            ### validateQuery

            ```
            graphql.validateQuery(TEXT query, TEXT schema) -> OBJECT
            ```

            Parses and validates a GraphQL query against a schema. Returns object with all security metrics.

            **Example:**
            ```sapl
            policy "validate-graphql-query"
            permit action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              gql.valid && gql.depth <= 5 && !("ssn" in gql.fields);
            ```

            ### analyzeQuery

            ```
            graphql.analyzeQuery(TEXT query) -> OBJECT
            ```

            Parses a GraphQL query without schema validation. Returns the same metrics as `validateQuery()`.

            **Example:**
            ```sapl
            policy "analyze-query-structure"
            permit action == "execute";
              var gql = graphql.analyzeQuery(resource.query);
              gql.depth <= 5 && gql.security.aliasCount <= 10;
            ```

            ### complexity

            ```
            graphql.complexity(OBJECT parsed, OBJECT fieldWeights) -> NUMBER
            ```

            Calculates weighted complexity using custom field weights. Unweighted fields default to 1.

            **Example:**
            ```sapl
            var gql = graphql.validateQuery(resource.query, resource["schema"]);
            var weights = {"posts": 5, "comments": 3, "user": 1};
            graphql.complexity(gql, weights) <= 200;
            ```

            ### parseSchema

            ```
            graphql.parseSchema(TEXT schema) -> OBJECT
            ```

            Parses and validates a GraphQL schema definition.

            ## Common Use Cases

            ### Field-Level Access Control

            ```sapl
            policy "restrict-pii-fields"
            deny action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              var piiFields = ["ssn", "creditCard", "taxId"];
              piiFields any in gql.fields;
            ```

            ### Depth and Complexity Limiting

            ```sapl
            policy "enforce-limits"
            permit action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              gql.valid && gql.depth <= 5 && gql.complexity <= 100;
            ```

            ### Operation Type Control

            ```sapl
            policy "mutations-require-admin"
            permit action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              gql.valid && (gql.operation != "mutation" || subject.role == "admin");
            ```

            ### Batching Attack Prevention

            ```sapl
            policy "prevent-batching"
            deny action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              gql.security.aliasCount > 10 || gql.security.batchingScore > 50;
            ```

            ### Comprehensive Security

            ```sapl
            policy "comprehensive-security"
            permit action == "execute";
              var gql = graphql.validateQuery(resource.query, resource["schema"]);
              gql.valid &&
              gql.depth <= 5 &&
              gql.fieldCount <= 50 &&
              gql.security.aliasCount <= 10 &&
              gql.security.maxPaginationLimit <= 100 &&
              !gql.security.hasCircularFragments &&
              !gql.security.isIntrospection &&
              !("ssn" in gql.fields);
            ```

            ## Named fragments

            Both `analyzeQuery` and `validateQuery` count a named fragment's selections wherever an operation spreads it,
            including through other fragments. A spread adds no depth of its own. Fields keep their order and repetitions.
            For example, `{ ...F ...F } fragment F on Query { ssn }` gives `fields = ["ssn", "ssn"]` and `depth = 1`.
            The same rule applies to aliases, directives, arguments, pagination, introspection and complexity.
            `ast.fragments` lists the original definitions without expanding their spreads.

            If an operation reaches an unknown fragment or a cycle, `valid` is false. Check `valid` before using the metrics.

            ## Multiple operations

            The server selects an operation by name at request time. These functions do not receive that name.
            If a document mixes queries, mutations or subscriptions, both functions return `valid=false`.
            Check `valid` before using `operation` or the metrics.

            When all operations have the same kind, `operation` gives that kind. The metrics include fields from
            every operation, the maximum depth and pagination limit, and any introspection or circular fragments.
            Only `ast.operationName` and `ast.variables` describe the first operation in source order.

            ## Error Handling

            Invalid queries set `valid` to false with errors in `errors` array. Check `valid` before using other metrics.

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - Reported query depth is capped at 100. The `depth` metric never exceeds this value regardless of how
              deeply the query or its operations nest, so depth comparisons in policies saturate at 100.
            - A query passed to `validateQuery` or `analyzeQuery` may be at most 512 KB (524288 bytes). A larger query
              is rejected with an error before GraphQL parsing.
            - Across all operations, expanded fragments may total at most 512 KiB (524288 bytes). Each spread counts
              the UTF-8 bytes of its compact selection set, including braces. Nested spreads count their bodies again.
              Exceeding the limit sets `valid` to false.
            - A schema passed to `validateQuery` or `parseSchema` may be at most 512 KB (524288 bytes). A larger schema
              is rejected with an error.

            These limits apply because this input may originate from the authorization subscription or from policy
            information points, which are not vetted to the same degree as the policies and variables shipped with the
            PDP configuration.
            """;

    private static final String OPERATION_QUERY        = "query";
    private static final String OPERATION_MUTATION     = "mutation";
    private static final String OPERATION_SUBSCRIPTION = "subscription";

    // GraphQL-specific constants
    private static final String      INTROSPECTION_PREFIX  = "__";
    private static final String      VARIABLE_MARKER       = "$variable";
    private static final Set<String> PAGINATION_ARGS_LOWER = Set.of("first", "last", "limit", "offset", "skip", "take");

    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);

    private static final int BATCHING_SCORE_MULTIPLIER = 5;
    private static final int DEFAULT_MAX_DEPTH         = 100;

    /**
     * Complexity factor applied to query depth. Each level of nesting multiplies
     * the base complexity by this factor.
     * Default is 2, meaning a query with depth 3 adds 6 to the complexity score (3
     * * 2).
     */
    public static final int DEPTH_COMPLEXITY_FACTOR = 2;

    static final int             MAX_QUERY_SIZE_BYTES  = 512 * 1024;
    private static final int     MAX_SCHEMA_CACHE_SIZE = 20;
    static final int             MAX_SCHEMA_SIZE_BYTES = 512 * 1024;
    private static final float   CACHE_LOAD_FACTOR     = 0.75f;
    private static final boolean CACHE_ACCESS_ORDER    = true;

    static final String ERROR_CIRCULAR_FRAGMENT            = "Fragment '%s' contains a circular reference.";
    static final String ERROR_COMPLEXITY_OUT_OF_RANGE      = "The query complexity is outside the SAPL number range.";
    static final String ERROR_FRAGMENT_EXPANSION_TOO_LARGE = "Expanded fragments exceed the maximum size of %s bytes.";
    static final String ERROR_INVALID_DEPTH                = "The query depth must be a non-negative integer.";
    static final String ERROR_INVALID_FIELD_WEIGHT         = "The weight for field '%s' must be a non-negative integer.";
    static final String ERROR_MIXED_OPERATION_KINDS        = "All operations in a GraphQL document must be of the same kind.";
    static final String ERROR_NO_OPERATION_FOUND           = "No operation definition found.";
    static final String ERROR_QUERY_PARSE_FAILED           = "Failed to parse GraphQL query: %s";
    static final String ERROR_QUERY_TOO_DEEP               = "The query is too deeply nested to validate.";
    static final String ERROR_QUERY_TOO_LARGE              = "Query exceeds maximum size of %s bytes.";
    static final String ERROR_SCHEMA_PARSE_FAILED          = "Schema parsing failed: %s";
    static final String ERROR_SCHEMA_TOO_LARGE             = "Schema exceeds maximum size of %s bytes.";
    static final String ERROR_SHA256_NOT_AVAILABLE         = "SHA-256 algorithm not available.";
    static final String ERROR_UNKNOWN_FRAGMENT             = "Fragment '%s' is not defined.";

    // JSON field names: common fields
    private static final String FIELD_VALID       = "valid";
    private static final String FIELD_OPERATION   = "operation";
    private static final String FIELD_FIELDS      = "fields";
    private static final String FIELD_FIELD_COUNT = "fieldCount";
    private static final String FIELD_DEPTH       = "depth";
    private static final String FIELD_COMPLEXITY  = "complexity";
    private static final String FIELD_ERRORS      = "errors";

    // JSON field names: security metrics
    private static final String FIELD_SECURITY               = "security";
    private static final String FIELD_ALIAS_COUNT            = "aliasCount";
    private static final String FIELD_ROOT_FIELD_COUNT       = "rootFieldCount";
    private static final String FIELD_BATCHING_SCORE         = "batchingScore";
    private static final String FIELD_MAX_PAGINATION_LIMIT   = "maxPaginationLimit";
    private static final String FIELD_HAS_CIRCULAR_FRAGMENTS = "hasCircularFragments";
    private static final String FIELD_IS_INTROSPECTION       = "isIntrospection";
    private static final String FIELD_DIRECTIVE_COUNT        = "directiveCount";
    private static final String FIELD_DIRECTIVES_PER_FIELD   = "directivesPerField";

    // JSON field names: AST details
    private static final String FIELD_AST            = "ast";
    private static final String FIELD_OPERATION_NAME = "operationName";
    private static final String FIELD_TYPES          = "types";
    private static final String FIELD_VARIABLES      = "variables";
    private static final String FIELD_ARGUMENTS      = "arguments";
    private static final String FIELD_FRAGMENTS      = "fragments";
    private static final String FIELD_FRAGMENT_COUNT = "fragmentCount";
    private static final String FIELD_DIRECTIVES     = "directives";

    // JSON field names: schema AST
    private static final String FIELD_KIND      = "kind";
    private static final String FIELD_NAME      = "name";
    private static final String FIELD_TYPE_NAME = "typeName";

    // Schema cache as LRU with size limit, keyed by SHA-256 hash to bound key memory.
    private static final Map<String, GraphQLSchema> SCHEMA_CACHE = Collections
            .synchronizedMap(new LinkedHashMap<>(MAX_SCHEMA_CACHE_SIZE, CACHE_LOAD_FACTOR, CACHE_ACCESS_ORDER) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, GraphQLSchema> eldest) {
                    return size() > MAX_SCHEMA_CACHE_SIZE;
                }
            });

    private static final String RETURNS_PARSED_QUERY = """
            {
              "type": "object",
              "properties": {
                "valid": {"type": "boolean"},
                "operation": {"type": "string", "enum": ["query", "mutation", "subscription"]},
                "fields": {"type": "array", "items": {"type": "string"}},
                "fieldCount": {"type": "integer", "minimum": 0},
                "depth": {"type": "integer", "minimum": 0, "maximum": 100},
                "complexity": {"type": "integer", "minimum": 0},
                "security": {
                  "type": "object",
                  "properties": {
                    "aliasCount": {"type": "integer", "minimum": 0},
                    "rootFieldCount": {"type": "integer", "minimum": 0},
                    "batchingScore": {"type": "integer", "minimum": 0},
                    "maxPaginationLimit": {"type": "integer", "minimum": 0},
                    "hasCircularFragments": {"type": "boolean"},
                    "isIntrospection": {"type": "boolean"},
                    "directiveCount": {"type": "integer", "minimum": 0},
                    "directivesPerField": {"type": "number", "minimum": 0}
                  }
                },
                "ast": {
                  "type": "object",
                  "properties": {
                    "operationName": {"type": "string"},
                    "types": {"type": "array", "items": {"type": "string"}},
                    "variables": {"type": "object"},
                    "arguments": {"type": "object"},
                    "fragments": {"type": "object"},
                    "fragmentCount": {"type": "integer", "minimum": 0},
                    "directives": {"type": "array"}
                  }
                },
                "errors": {"type": "array", "items": {"type": "string"}}
              }
            }
            """;

    /**
     * Parses and validates a GraphQL query against a schema.
     * <p>
     * Reports validation errors or the security metrics of all operations.
     *
     * @param query
     * the GraphQL query string to parse and analyze
     * @param schema
     * the GraphQL schema definition (SDL) to validate against
     *
     * @return Value containing parsed query object with all metrics and validation
     * results, or an ErrorValue if the value model cannot hold a number of the query
     */
    @Function(docs = """
            ```
            graphql.validateQuery(TEXT query, TEXT schema) -> OBJECT
            ```

            Parses and validates a GraphQL query against a schema.

            Returns comprehensive security analysis including validation, field extraction,
            complexity metrics, and potential security concerns. The metrics include every use of a named fragment.

            **Example:**
            ```sapl
            var gql = graphql.validateQuery(resource.query, resource["schema"]);
            gql.valid && gql.depth <= 5 && !("ssn" in gql.fields);
            ```
            """, schema = RETURNS_PARSED_QUERY)
    public static Value validateQuery(TextValue query, TextValue schema) {
        if (exceedsSizeLimit(query.value(), MAX_QUERY_SIZE_BYTES)) {
            return querySizeError();
        }
        try {
            val document = new Parser().parseDocument(query.value());
            if (exceedsSizeLimit(schema.value(), MAX_SCHEMA_SIZE_BYTES)) {
                return createErrorResult(
                        ERROR_QUERY_PARSE_FAILED.formatted(ERROR_SCHEMA_TOO_LARGE.formatted(MAX_SCHEMA_SIZE_BYTES)));
            }
            val graphQLSchema = parseSchemaWithCache(schema.value());

            val result = ObjectValue.builder();

            val validationErrors = new Validator().validateDocument(graphQLSchema, document, Locale.ENGLISH);
            val isValid          = validationErrors.isEmpty();

            result.put(FIELD_VALID, of(isValid));

            if (!isValid) {
                val errors = ArrayValue.builder();
                validationErrors.forEach(error -> errors.add(of(error.getMessage())));
                result.put(FIELD_ERRORS, errors.build());
                addEmptyDefaults(result, false);
                return result.build();
            }

            return analyzeDocument(document, result);

        } catch (StackOverflowError ignored) {
            // The schema validator follows fragment chains recursively.
            return createErrorResult(ERROR_QUERY_PARSE_FAILED.formatted(ERROR_QUERY_TOO_DEEP));
        } catch (SchemaProblem exception) {
            return handleParseException(exception, ERROR_SCHEMA_PARSE_FAILED);
        } catch (InvalidSyntaxException | IllegalArgumentException exception) {
            return handleParseException(exception, ERROR_QUERY_PARSE_FAILED);
        }
    }

    /**
     * Parses a GraphQL query without schema validation.
     * <p>
     * Returns the same metrics as validateQuery() except for
     * validation results. Use this when you need
     * query analysis but don't have the schema available or want to analyze
     * structure without enforcing schema
     * conformance.
     *
     * @param query
     * the GraphQL query string to parse and analyze
     *
     * @return Value containing parsed query object with all metrics, or an
     * ErrorValue if the value model cannot hold a number of the query
     */
    @Function(docs = """
            ```
            graphql.analyzeQuery(TEXT query) -> OBJECT
            ```

            Parses a GraphQL query without schema validation. The metrics include every use of a named fragment.

            **Example:**
            ```sapl
            var gql = graphql.analyzeQuery(resource.query);
            gql.depth <= 5 && gql.security.aliasCount <= 10;
            ```
            """, schema = RETURNS_PARSED_QUERY)
    public static Value analyzeQuery(TextValue query) {
        if (exceedsSizeLimit(query.value(), MAX_QUERY_SIZE_BYTES)) {
            return querySizeError();
        }
        try {
            val document = new Parser().parseDocument(query.value());
            val result   = ObjectValue.builder();

            result.put(FIELD_VALID, of(true));

            return analyzeDocument(document, result);

        } catch (InvalidSyntaxException | IllegalArgumentException exception) {
            return handleParseException(exception, ERROR_QUERY_PARSE_FAILED);
        }
    }

    /**
     * Calculates weighted complexity for a parsed query.
     * <p>
     * Applies custom weights to fields based on their expected resource cost. Each
     * field can be assigned a custom
     * weight. Fields not specified in the weights object receive a default weight
     * of 1.
     *
     * @param parsed
     * the parsed query object from validateQuery() or analyzeQuery()
     * @param fieldWeights
     * object mapping field names to numeric weights
     *
     * @return the exact weighted complexity or an error for an invalid cost or total
     */
    @Function(docs = """
            ```
            graphql.complexity(OBJECT parsed, OBJECT fieldWeights) -> NUMBER
            ```

            Adds the weight of each field occurrence and twice the query depth. A field without a numeric
            weight counts as 1. Numeric weights and depth must be non-negative integers. The function returns
            an error for a negative or fractional cost or if the exact total is outside the SAPL number range.

            **Example:**
            ```sapl
            var gql = graphql.validateQuery(resource.query, resource["schema"]);
            var weights = {"posts": 5, "comments": 3};
            graphql.complexity(gql, weights) <= 200;
            ```
            """, schema = """
            {"type": "integer", "minimum": 0}
            """)
    public static Value complexity(ObjectValue parsed, ObjectValue fieldWeights) {
        if (!(parsed.get(FIELD_FIELDS) instanceof ArrayValue fields)) {
            return Value.ZERO;
        }

        val depth = parsed.get(FIELD_DEPTH) instanceof NumberValue(var number) ? number : BigDecimal.ONE;
        if (!isValidCost(depth)) {
            return error(ERROR_INVALID_DEPTH);
        }

        var total = depth.multiply(valueOf(DEPTH_COMPLEXITY_FACTOR));
        for (val field : fields) {
            if (field instanceof TextValue(var name)) {
                val weight = fieldWeights.get(name) instanceof NumberValue(var number) ? number : BigDecimal.ONE;
                if (!isValidCost(weight)) {
                    return error(ERROR_INVALID_FIELD_WEIGHT, name);
                }
                total = total.add(weight);
            }
        }
        val result = of(total);
        return result instanceof ErrorValue ? error(ERROR_COMPLEXITY_OUT_OF_RANGE) : result;
    }

    /**
     * Parses and validates a GraphQL schema definition.
     * <p>
     * Returns an object indicating validity and containing the schema AST
     * representation.
     *
     * @param schema
     * the GraphQL schema definition string
     *
     * @return Value containing schema validation result with AST
     */
    @Function(docs = """
            ```
            graphql.parseSchema(TEXT schema) -> OBJECT
            ```

            Parses and validates a GraphQL schema definition.

            **Example:**
            ```sapl
            var schemaResult = graphql.parseSchema(resource["schema"]);
            schemaResult.valid;
            ```
            """, schema = """
            {
              "type": "object",
              "properties": {
                "valid": {"type": "boolean"},
                "ast": {"type": "object"},
                "errors": {"type": "array", "items": {"type": "string"}}
              }
            }
            """)
    public static Value parseSchema(TextValue schema) {
        val schemaString = schema.value();
        if (exceedsSizeLimit(schemaString, MAX_SCHEMA_SIZE_BYTES)) {
            return invalidSchema(ERROR_SCHEMA_TOO_LARGE.formatted(MAX_SCHEMA_SIZE_BYTES));
        }
        try {
            val schemaParser           = new SchemaParser();
            val typeDefinitionRegistry = schemaParser.parse(schemaString);

            val result = ObjectValue.builder();
            result.put(FIELD_VALID, of(true));
            result.put(FIELD_AST, buildSchemaAst(typeDefinitionRegistry));

            return result.build();

        } catch (SchemaProblem | IllegalArgumentException exception) {
            return invalidSchema(exception.getMessage());
        }
    }

    private static ObjectValue invalidSchema(String message) {
        return ObjectValue.builder().put(FIELD_VALID, Value.FALSE).put(FIELD_AST, Value.EMPTY_OBJECT)
                .put(FIELD_ERRORS, ofArray(of(message))).build();
    }

    private static boolean isValidCost(BigDecimal cost) {
        return cost.signum() >= 0 && (cost.scale() <= 0 || cost.stripTrailingZeros().scale() <= 0);
    }

    /**
     * Builds a schema AST representation from a type definition registry.
     *
     * @param typeDefinitionRegistry
     * the schema type definition registry
     *
     * @return ObjectValue representing the schema structure
     */
    private static ObjectValue buildSchemaAst(TypeDefinitionRegistry typeDefinitionRegistry) {
        val astNode    = ObjectValue.builder();
        val typesArray = ArrayValue.builder();

        typeDefinitionRegistry.types().values().forEach(typeDef -> {
            val typeNode = ObjectValue.builder();
            typeNode.put(FIELD_KIND, of(typeDef.getClass().getSimpleName()));
            typeNode.put(FIELD_NAME, of(typeDef.getName()));
            typesArray.add(typeNode.build());
        });

        typeDefinitionRegistry.scalars().values().forEach(scalarDef -> {
            val typeNode = ObjectValue.builder();
            typeNode.put(FIELD_KIND, of(scalarDef.getClass().getSimpleName()));
            typeNode.put(FIELD_NAME, of(scalarDef.getName()));
            typesArray.add(typeNode.build());
        });

        astNode.put(FIELD_TYPES, typesArray.build());

        val directivesArray = ArrayValue.builder();
        typeDefinitionRegistry.getDirectiveDefinitions().values().forEach(directiveDef -> {
            val directiveNode = ObjectValue.builder();
            directiveNode.put(FIELD_NAME, of(directiveDef.getName()));
            directivesArray.add(directiveNode.build());
        });
        astNode.put(FIELD_DIRECTIVES, directivesArray.build());

        return astNode.build();
    }

    /**
     * Aggregates metrics across operations of the same kind. The operation
     * name and variables describe the first operation in source order.
     *
     * @param document
     * the parsed document
     * @param result
     * the result builder with the validity flag
     *
     * @return the query result or a numeric error
     */
    private static Value analyzeDocument(Document document, ObjectValue.Builder result) {
        val operations = document.getDefinitionsOfType(OperationDefinition.class);
        if (operations.isEmpty()) {
            return createErrorResult(ERROR_QUERY_PARSE_FAILED.formatted(ERROR_NO_OPERATION_FOUND));
        }

        val firstOperation = operations.getFirst();
        val kind           = firstOperation.getOperation();
        if (operations.stream().anyMatch(operation -> operation.getOperation() != kind)) {
            return createErrorResult(ERROR_MIXED_OPERATION_KINDS);
        }

        val metrics = new QueryMetrics();
        metrics.operation     = switch (kind) {
                              case QUERY        -> OPERATION_QUERY;
                              case MUTATION     -> OPERATION_MUTATION;
                              case SUBSCRIPTION -> OPERATION_SUBSCRIPTION;
                              };
        metrics.operationName = requireNonNullElse(firstOperation.getName(), "");
        metrics.variables     = extractVariablesFromOperation(firstOperation, metrics);

        val fragments   = document.getDefinitionsOfType(FragmentDefinition.class);
        val definitions = new HashMap<String, FragmentDefinition>();
        for (val fragment : fragments) {
            definitions.put(fragment.getName(), fragment);
        }
        val inspection = new QueryInspection(metrics, definitions);
        for (val operation : operations) {
            val error = inspection.inspect(operation.getSelectionSet());
            if (error != null) {
                return createErrorResult(ERROR_QUERY_PARSE_FAILED.formatted(error.message()),
                        metrics.hasCircularFragments);
            }
        }
        if (metrics.numberError != null) {
            return metrics.numberError;
        }
        recordFragmentDefinitions(fragments, metrics);
        metrics.fragmentCount = definitions.size();
        // Unused definitions still contribute to the document's circular-fragment flag.
        definitions.keySet().removeAll(inspection.summaries.keySet());
        metrics.hasCircularFragments = detectCircularFragments(definitions);
        metrics.populateResult(result);
        return result.build();
    }

    // A spread reuses the ranges appended by its first occurrence, including nested spreads.
    private record OutputPosition(int fields, int directives, int arguments, int aliases, int bytes) {}

    private record FragmentSummary(OutputPosition start, OutputPosition end, int depth, int rootFields) {}

    private static final class SelectionFrame {
        private final Iterator<?>              selections;
        private final @Nullable String         fragmentName;
        private final @Nullable OutputPosition start;
        private int                            depth = 1;
        private int                            rootFields;

        private SelectionFrame(SelectionSet selectionSet) {
            this(selectionSet, null, null);
        }

        private SelectionFrame(SelectionSet selectionSet,
                @Nullable String fragmentName,
                @Nullable OutputPosition start) {
            this.selections   = selectionSet.getSelections().iterator();
            this.fragmentName = fragmentName;
            this.start        = start;
        }

        private void includeSpread(int fragmentDepth, int fragmentRootFields) {
            depth       = max(depth, fragmentDepth);
            rootFields += fragmentRootFields;
        }
    }

    private static final class QueryInspection {
        private final QueryMetrics                    metrics;
        private final Map<String, FragmentDefinition> definitions;
        private final Map<String, FragmentSummary>    summaries = new HashMap<>();
        private final Set<String>                     active    = new HashSet<>();
        private final Deque<SelectionFrame>           stack     = new ArrayDeque<>();
        private int                                   expandedBytes;

        private QueryInspection(QueryMetrics metrics, Map<String, FragmentDefinition> definitions) {
            this.metrics     = metrics;
            this.definitions = definitions;
        }

        private OutputPosition position() {
            return new OutputPosition(metrics.fields.size(), metrics.directivesList.size(), metrics.arguments.size(),
                    metrics.aliasCount, expandedBytes);
        }

        private @Nullable ErrorValue inspect(SelectionSet selectionSet) {
            stack.push(new SelectionFrame(selectionSet));
            while (!stack.isEmpty()) {
                val frame = stack.peek();
                if (!frame.selections.hasNext()) {
                    finishSelection(stack.pop());
                    continue;
                }
                switch (frame.selections.next()) {
                case Field field             -> inspectField(field, frame);
                case InlineFragment fragment -> inspectInlineFragment(fragment);
                case FragmentSpread spread   -> {
                    processDirectivesContainer(spread, metrics);
                    val error = inspectSpread(spread.getName(), frame);
                    if (error != null) {
                        return error;
                    }
                }
                default                      -> { /* No other selections contribute metrics. */ }
                }
            }
            return null;
        }

        private void inspectField(Field field, SelectionFrame frame) {
            frame.rootFields++;
            metrics.fields.add(field.getName());
            if (field.getAlias() != null) {
                metrics.aliasCount++;
            }
            processFieldArguments(field, metrics);
            processDirectivesContainer(field, metrics);
            val children = field.getSelectionSet();
            if (children != null) {
                stack.push(new SelectionFrame(children));
            }
        }

        private void inspectInlineFragment(InlineFragment fragment) {
            val condition = fragment.getTypeCondition();
            if (condition != null) {
                metrics.types.add(condition.getName());
            }
            processDirectivesContainer(fragment, metrics);
            stack.push(new SelectionFrame(fragment.getSelectionSet()));
        }

        private void finishSelection(SelectionFrame frame) {
            if (frame.fragmentName != null) {
                active.remove(frame.fragmentName);
                summaries.put(frame.fragmentName,
                        new FragmentSummary(frame.start, position(), frame.depth, frame.rootFields));
                stack.peek().includeSpread(frame.depth, frame.rootFields);
            } else if (stack.isEmpty()) {
                metrics.depth           = clamp(frame.depth, metrics.depth, DEFAULT_MAX_DEPTH);
                metrics.rootFieldCount += frame.rootFields;
            } else {
                val parent = stack.peek();
                parent.depth = max(parent.depth, frame.depth + 1);
            }
        }

        private @Nullable ErrorValue inspectSpread(String name, SelectionFrame parent) {
            val definition = definitions.get(name);
            if (definition == null) {
                return error(ERROR_UNKNOWN_FRAGMENT, name);
            }
            if (active.contains(name)) {
                metrics.hasCircularFragments = true;
                return error(ERROR_CIRCULAR_FRAGMENT, name);
            }

            // Charge the compact body at every spread, including the cost of transitive spreads.
            val summary = summaries.get(name);
            val start   = position();
            if (summary == null) {
                expandedBytes += printAstCompact(definition.getSelectionSet()).getBytes(UTF_8).length;
            } else {
                expandedBytes += summary.end.bytes - summary.start.bytes;
            }
            if (expandedBytes > MAX_QUERY_SIZE_BYTES) {
                return error(ERROR_FRAGMENT_EXPANSION_TOO_LARGE, MAX_QUERY_SIZE_BYTES);
            }

            if (summary == null) {
                active.add(name);
                stack.push(new SelectionFrame(definition.getSelectionSet(), name, start));
            } else {
                parent.includeSpread(summary.depth, summary.rootFields);
                metrics.aliasCount += summary.end.aliases - summary.start.aliases;
                repeatRange(metrics.fields, summary.start.fields, summary.end.fields);
                repeatRange(metrics.directivesList, summary.start.directives, summary.end.directives);
                repeatRange(metrics.arguments, summary.start.arguments, summary.end.arguments);
            }
            return null;
        }

        private static <T> void repeatRange(List<T> output, int start, int end) {
            for (var i = start; i < end; i++) {
                output.add(output.get(i));
            }
        }
    }

    /**
     * Processes arguments from a field, extracting pagination limits and storing
     * argument values.
     *
     * @param field
     * the field to process
     * @param metrics
     * the metrics accumulator
     */
    private static void processFieldArguments(Field field, QueryMetrics metrics) {
        val arguments = field.getArguments();
        if (arguments == null || arguments.isEmpty()) {
            return;
        }

        val fieldArgs = ObjectValue.builder();

        for (val argument : arguments) {
            val argName  = argument.getName();
            val argValue = argument.getValue();

            fieldArgs.put(argName, convertGraphQLValueToValue(argValue, metrics));

            if (PAGINATION_ARGS_LOWER.contains(argName.toLowerCase(Locale.ROOT))
                    && argValue instanceof IntValue intValue) {
                metrics.updateMaxPaginationLimit(saturatedLong(intValue.getValue()));
            }
        }

        metrics.arguments.add(entry(field.getName(), fieldArgs.build()));
    }

    /**
     * Processes directives from any directive container (field, inline fragment,
     * fragment spread).
     *
     * @param container
     * the container with directives
     * @param metrics
     * the metrics accumulator
     */
    private static void processDirectivesContainer(DirectivesContainer<?> container, QueryMetrics metrics) {
        val directives = container.getDirectives();
        if (directives == null || directives.isEmpty()) {
            return;
        }

        for (val directive : directives) {
            val directiveNode = ObjectValue.builder();
            directiveNode.put(FIELD_NAME, of(directive.getName()));

            val argsNode = ObjectValue.builder();
            if (directive.getArguments() != null) {
                directive.getArguments().forEach(argument -> argsNode.put(argument.getName(),
                        convertGraphQLValueToValue(argument.getValue(), metrics)));
            }
            directiveNode.put(FIELD_ARGUMENTS, argsNode.build());

            metrics.directivesList.add(directiveNode.build());
        }
    }

    private static void recordFragmentDefinitions(List<FragmentDefinition> fragments, QueryMetrics metrics) {
        for (val fragment : fragments) {
            val typeName       = fragment.getTypeCondition().getName();
            val fragmentFields = new ArrayList<String>();
            extractFieldsFromSelectionSet(fragment.getSelectionSet(), fragmentFields);

            val fragmentInfo = ObjectValue.builder();
            fragmentInfo.put(FIELD_TYPE_NAME, of(typeName));
            fragmentInfo.put(FIELD_FIELDS, arrayFrom(fragmentFields));
            metrics.fragments.put(fragment.getName(), fragmentInfo.build());
            metrics.types.add(typeName);
        }
    }

    /**
     * Extracts field names from a selection set.
     *
     * @param selectionSet
     * the selection set to process
     * @param accumulator
     * list to accumulate field names
     */
    private static void extractFieldsFromSelectionSet(SelectionSet selectionSet, List<String> accumulator) {
        if (selectionSet == null) {
            return;
        }

        for (Selection<?> selection : selectionSet.getSelections()) {
            switch (selection) {
            case Field field             -> {
                accumulator.add(field.getName());
                extractFieldsFromSelectionSet(field.getSelectionSet(), accumulator);
            }
            case InlineFragment fragment -> extractFieldsFromSelectionSet(fragment.getSelectionSet(), accumulator);
            default                      -> {
                /* Other selection types */}
            }
        }
    }

    // Fragment colours for cycle detection. GRAY marks a fragment on the current
    // depth-first path. Revisiting a GRAY fragment is a back edge and therefore a
    // cycle. BLACK marks a fully explored fragment with no cycle below it, so it is
    // never re-explored. Absence from the map is the implicit WHITE (unvisited).
    private enum FragmentColour {
        GRAY,
        BLACK
    }

    /**
     * Detects circular references in fragment definitions in a single linear pass.
     * <p>
     * Performs an iterative depth-first search with WHITE/GRAY/BLACK colouring over
     * the fragment-spread graph. A fully explored fragment is marked BLACK and
     * never
     * re-explored, so the search visits every fragment and every spread at most
     * once,
     * giving O(V+E) running time even on a wide acyclic lattice of shared
     * fragments.
     *
     * @param fragments
     * map of fragment names to definitions
     *
     * @return true if circular references detected
     */
    private static boolean detectCircularFragments(Map<String, FragmentDefinition> fragments) {
        val colours = new HashMap<String, FragmentColour>();
        for (String startName : fragments.keySet()) {
            if (colours.containsKey(startName)) {
                continue;
            }
            if (hasCircularReference(startName, fragments, colours)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Explores one fragment and its transitive spreads with colouring-based cycle
     * detection, using an explicit work stack to avoid deep recursion.
     *
     * @param startName
     * the fragment name to start exploration from
     * @param allFragments
     * map of all fragment definitions
     * @param colours
     * the GRAY/BLACK colour map, shared and mutated across calls
     *
     * @return true if a back edge (cycle) is found
     */
    private static boolean hasCircularReference(String startName, Map<String, FragmentDefinition> allFragments,
            Map<String, FragmentColour> colours) {
        val stack = new ArrayDeque<FragmentFrame>();
        stack.push(new FragmentFrame(startName, frameSpreads(startName, allFragments)));
        colours.put(startName, FragmentColour.GRAY);

        while (!stack.isEmpty()) {
            val frame = stack.peek();
            if (frame.spreads.hasNext()) {
                val refName = frame.spreads.next();
                if (!allFragments.containsKey(refName)) {
                    continue;
                }
                val colour = colours.get(refName);
                if (colour == FragmentColour.GRAY) {
                    return true;
                }
                if (colour == null) {
                    colours.put(refName, FragmentColour.GRAY);
                    stack.push(new FragmentFrame(refName, frameSpreads(refName, allFragments)));
                }
            } else {
                colours.put(frame.name, FragmentColour.BLACK);
                stack.pop();
            }
        }
        return false;
    }

    private static Iterator<String> frameSpreads(String fragmentName, Map<String, FragmentDefinition> allFragments) {
        return findFragmentSpreads(allFragments.get(fragmentName).getSelectionSet()).iterator();
    }

    /**
     * Work-stack frame for the iterative fragment cycle search. Holds the fragment
     * currently being explored and an iterator over its outgoing spreads.
     */
    private record FragmentFrame(String name, Iterator<String> spreads) {}

    /**
     * Finds fragment spreads in a selection set.
     *
     * @param selectionSet
     * the selection set to search
     *
     * @return set of fragment names referenced
     */
    private static Set<String> findFragmentSpreads(SelectionSet selectionSet) {
        val spreads = new HashSet<String>();
        if (selectionSet == null) {
            return spreads;
        }

        for (Selection<?> selection : selectionSet.getSelections()) {
            switch (selection) {
            case FragmentSpread spread   -> spreads.add(spread.getName());
            case Field field             -> spreads.addAll(findFragmentSpreads(field.getSelectionSet()));
            case InlineFragment fragment -> spreads.addAll(findFragmentSpreads(fragment.getSelectionSet()));
            default                      -> {
                /* Other selection types */}
            }
        }

        return spreads;
    }

    // Pagination literals are unbounded BigIntegers. Clamp to long so an oversized
    // value cannot wrap and bypass a gate.
    private static long saturatedLong(BigInteger value) {
        if (value.compareTo(LONG_MAX) > 0) {
            return Long.MAX_VALUE;
        }
        if (value.compareTo(LONG_MIN) < 0) {
            return Long.MIN_VALUE;
        }
        return value.longValue();
    }

    /**
     * Converts a GraphQL AST Value to a SAPL Value.
     *
     * @param value
     * the GraphQL value to convert
     * @param metrics
     * the metrics accumulator, which keeps the error of a number the value model
     * cannot hold
     *
     * @return Value representation with correct types
     */
    private static Value convertGraphQLValueToValue(graphql.language.Value<?> value, QueryMetrics metrics) {
        return switch (value) {
        case IntValue intValue                        -> metrics.checkedNumber(of(new BigDecimal(intValue.getValue())));
        case FloatValue floatValue                    -> metrics.checkedNumber(of(floatValue.getValue()));
        case StringValue stringValue                  -> {
            val string = stringValue.getValue();
            yield string != null ? of(string) : Value.NULL;
        }
        case BooleanValue booleanValue                -> of(booleanValue.isValue());
        case EnumValue enumValue                      -> of(enumValue.getName());
        case NullValue ignored                        -> Value.NULL;
        case graphql.language.ArrayValue arrayValue   -> {
            val array = ArrayValue.builder();
            arrayValue.getValues().forEach(v -> array.add(convertGraphQLValueToValue(v, metrics)));
            yield array.build();
        }
        case graphql.language.ObjectValue objectValue -> {
            val object = ObjectValue.builder();
            objectValue.getObjectFields().forEach(
                    field -> object.put(field.getName(), convertGraphQLValueToValue(field.getValue(), metrics)));
            yield object.build();
        }
        case VariableReference variableRef            -> {
            val varObject = ObjectValue.builder();
            varObject.put(VARIABLE_MARKER, of(variableRef.getName()));
            yield varObject.build();
        }
        default                                       -> of(value.toString());
        };
    }

    /**
     * Extracts variable definitions from an operation. Only includes variables that
     * have default values specified.
     *
     * @param operation
     * the operation definition
     * @param metrics
     * the metrics accumulator
     *
     * @return ObjectValue containing variable definitions with their default values
     */
    private static ObjectValue extractVariablesFromOperation(OperationDefinition operation, QueryMetrics metrics) {
        val variables = ObjectValue.builder();

        if (operation.getVariableDefinitions() == null) {
            return variables.build();
        }

        for (VariableDefinition variableDefinition : operation.getVariableDefinitions()) {
            val variableName = variableDefinition.getName();
            val defaultValue = variableDefinition.getDefaultValue();

            if (defaultValue != null) {
                variables.put(variableName, convertGraphQLValueToValue(defaultValue, metrics));
            }
        }

        return variables.build();
    }

    /**
     * Adds empty default values for properties when query is invalid.
     *
     * @param result
     * the result object builder to populate with defaults
     * @param circularFragments
     * whether analysis found a fragment cycle
     */
    private static void addEmptyDefaults(ObjectValue.Builder result, boolean circularFragments) {
        result.put(FIELD_OPERATION, of(OPERATION_QUERY));
        result.put(FIELD_DEPTH, of(0));
        result.put(FIELD_FIELD_COUNT, of(0));
        result.put(FIELD_COMPLEXITY, of(0));

        result.put(FIELD_FIELDS, ArrayValue.builder().build());

        val security = ObjectValue.builder();
        security.put(FIELD_ALIAS_COUNT, of(0));
        security.put(FIELD_ROOT_FIELD_COUNT, of(0));
        security.put(FIELD_BATCHING_SCORE, of(0));
        security.put(FIELD_MAX_PAGINATION_LIMIT, of(0));
        security.put(FIELD_HAS_CIRCULAR_FRAGMENTS, of(circularFragments));
        security.put(FIELD_IS_INTROSPECTION, of(false));
        security.put(FIELD_DIRECTIVE_COUNT, of(0));
        security.put(FIELD_DIRECTIVES_PER_FIELD, of(0.0));
        result.put(FIELD_SECURITY, security.build());

        val ast = ObjectValue.builder();
        ast.put(FIELD_OPERATION_NAME, of(""));
        ast.put(FIELD_TYPES, ArrayValue.builder().build());
        ast.put(FIELD_DIRECTIVES, ArrayValue.builder().build());
        ast.put(FIELD_VARIABLES, ObjectValue.builder().build());
        ast.put(FIELD_FRAGMENTS, ObjectValue.builder().build());
        ast.put(FIELD_FRAGMENT_COUNT, of(0));
        ast.put(FIELD_ARGUMENTS, ObjectValue.builder().build());
        result.put(FIELD_AST, ast.build());
    }

    /**
     * Creates an error result object with default values.
     *
     * @param errorMessage
     * the error message to include
     *
     * @return Value containing error result
     */
    private static Value createErrorResult(String errorMessage) {
        return createErrorResult(errorMessage, false);
    }

    private static Value createErrorResult(String errorMessage, boolean circularFragments) {
        val result = ObjectValue.builder();
        result.put(FIELD_VALID, of(false));
        val errors = ArrayValue.builder();
        errors.add(of(errorMessage));
        result.put(FIELD_ERRORS, errors.build());
        addEmptyDefaults(result, circularFragments);
        return result.build();
    }

    /**
     * Handles parsing and validation exceptions with consistent error messages.
     *
     * @param exception
     * the exception that occurred
     * @param template
     * the message template taking the exception message
     *
     * @return Value containing error result
     */
    private static Value handleParseException(Exception exception, String template) {
        return createErrorResult(template.formatted(exception.getMessage()));
    }

    /**
     * Parses a GraphQL schema from a string and creates an executable schema with
     * caching. Uses SHA-256 hash as cache
     * key to bound memory usage.
     *
     * @param schemaString
     * the schema definition string
     *
     * @return executable GraphQLSchema
     */
    private static GraphQLSchema parseSchemaWithCache(String schemaString) {
        val cacheKey = computeSchemaHash(schemaString);
        return SCHEMA_CACHE.computeIfAbsent(cacheKey, key -> {
            val schemaParser           = new SchemaParser();
            val typeDefinitionRegistry = schemaParser.parse(schemaString);
            val runtimeWiring          = RuntimeWiring.newRuntimeWiring().build();
            val schemaGenerator        = new SchemaGenerator();
            return schemaGenerator.makeExecutableSchema(typeDefinitionRegistry, runtimeWiring);
        });
    }

    /**
     * Computes SHA-256 hash of schema string for use as cache key.
     */
    private static String computeSchemaHash(String schemaString) {
        try {
            val digest    = MessageDigest.getInstance("SHA-256");
            val hashBytes = digest.digest(schemaString.getBytes(UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 is guaranteed to be available
            throw new IllegalStateException(ERROR_SHA256_NOT_AVAILABLE, exception);
        }
    }

    private static boolean exceedsSizeLimit(String text, int limit) {
        return text.getBytes(UTF_8).length > limit;
    }

    private static Value querySizeError() {
        return createErrorResult(
                ERROR_QUERY_PARSE_FAILED.formatted(ERROR_QUERY_TOO_LARGE.formatted(MAX_QUERY_SIZE_BYTES)));
    }

    /**
     * Converts a list of strings to a Value array.
     *
     * @param items
     * list of strings
     *
     * @return ArrayValue
     */
    private static ArrayValue arrayFrom(List<String> items) {
        val array = ArrayValue.builder();
        items.forEach(item -> array.add(of(item)));
        return array.build();
    }

    /**
     * Mutable metrics accumulator for collecting query analysis data during a
     * single-pass traversal. Provides methods
     * to update metrics and populate the final result object.
     */
    private static final class QueryMetrics {
        private final List<String>                         fields         = new ArrayList<>();
        private final Set<String>                          types          = new HashSet<>();
        private final List<ObjectValue>                    directivesList = new ArrayList<>();
        private final ObjectValue.Builder                  fragments      = ObjectValue.builder();
        private final List<Map.Entry<String, ObjectValue>> arguments      = new ArrayList<>();
        private String                                     operation;
        private String                                     operationName;
        private ObjectValue                                variables;
        private int                                        depth;
        private int                                        aliasCount;
        private int                                        rootFieldCount;
        private long                                       maxPaginationLimit;
        private int                                        fragmentCount;
        private boolean                                    hasCircularFragments;
        private @Nullable ErrorValue                       numberError;

        /**
         * Keeps the first error of a number the value model cannot hold.
         *
         * @param number
         * the converted number or its error
         *
         * @return the argument
         */
        private Value checkedNumber(Value number) {
            if (numberError == null && number instanceof ErrorValue error) {
                numberError = error;
            }
            return number;
        }

        /**
         * Updates the maximum pagination limit encountered.
         *
         * @param limit
         * the pagination limit value
         */
        private void updateMaxPaginationLimit(long limit) {
            maxPaginationLimit = max(maxPaginationLimit, limit);
        }

        /**
         * Populates the result object with all collected metrics in a hybrid
         * flat/grouped structure. Common fields
         * remain flat for policy ergonomics, while detailed metrics are grouped by
         * category.
         *
         * @param result
         * the result object builder to populate
         */
        private void populateResult(ObjectValue.Builder result) {
            populateCommonFields(result);
            populateSecurityMetrics(result);
            populateAstDetails(result);
        }

        /**
         * Populates common fields that are frequently accessed in policies.
         *
         * @param result
         * the result object builder to populate
         */
        private void populateCommonFields(ObjectValue.Builder result) {
            val fieldCount = fields.size();
            result.put(FIELD_OPERATION, of(operation));
            result.put(FIELD_FIELDS, arrayFrom(fields));
            result.put(FIELD_FIELD_COUNT, of(fieldCount));
            result.put(FIELD_DEPTH, of(depth));
            result.put(FIELD_COMPLEXITY, of(fieldCount + ((long) depth * DEPTH_COMPLEXITY_FACTOR)));
        }

        /**
         * Populates security-related metrics in a grouped structure.
         *
         * @param result
         * the result object builder to populate
         */
        private void populateSecurityMetrics(ObjectValue.Builder result) {
            val fieldCount     = fields.size();
            val directiveCount = directivesList.size();
            val security       = ObjectValue.builder();

            security.put(FIELD_ALIAS_COUNT, of(aliasCount));
            security.put(FIELD_ROOT_FIELD_COUNT, of(rootFieldCount));
            security.put(FIELD_BATCHING_SCORE, of((long) aliasCount * BATCHING_SCORE_MULTIPLIER + rootFieldCount));
            security.put(FIELD_MAX_PAGINATION_LIMIT, of(maxPaginationLimit));
            security.put(FIELD_HAS_CIRCULAR_FRAGMENTS, of(hasCircularFragments));
            security.put(FIELD_IS_INTROSPECTION,
                    of(fields.stream().anyMatch(field -> field.startsWith(INTROSPECTION_PREFIX))));
            security.put(FIELD_DIRECTIVE_COUNT, of(directiveCount));
            security.put(FIELD_DIRECTIVES_PER_FIELD, of(fieldCount > 0 ? (double) directiveCount / fieldCount : 0.0));

            result.put(FIELD_SECURITY, security.build());
        }

        /**
         * Populates AST details in a grouped structure.
         *
         * @param result
         * the result object builder to populate
         */
        private void populateAstDetails(ObjectValue.Builder result) {
            val ast = ObjectValue.builder();

            ast.put(FIELD_OPERATION_NAME, of(operationName));
            ast.put(FIELD_TYPES, arrayFrom(new ArrayList<>(types)));
            ast.put(FIELD_VARIABLES, variables);
            val fieldArguments = ObjectValue.builder();
            arguments.forEach(entry -> fieldArguments.put(entry.getKey(), entry.getValue()));
            ast.put(FIELD_ARGUMENTS, fieldArguments.build());
            ast.put(FIELD_FRAGMENTS, fragments.build());
            ast.put(FIELD_FRAGMENT_COUNT, of(fragmentCount));

            val directivesArray = ArrayValue.builder();
            directivesList.forEach(directivesArray::add);
            ast.put(FIELD_DIRECTIVES, directivesArray.build());

            result.put(FIELD_AST, ast.build());
        }
    }
}
