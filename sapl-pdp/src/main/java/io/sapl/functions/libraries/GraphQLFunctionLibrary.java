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

import graphql.language.*;
import graphql.language.BooleanValue;
import graphql.language.NullValue;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.validation.Validator;
import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.*;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * GraphQL query parsing and analysis for authorization policies.
 * <p/>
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
              gql.operation != "mutation" || subject.role == "admin";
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

            A document may declare several named operations. The one executed is chosen at request time by the
            `operationName` parameter, which this analysis does not observe. The security metrics (`depth`, `fields`,
            `complexity`, `security.*`) therefore describe the worst case across every operation in the document: the
            maximum depth and pagination limit, the union of all field names, and the logical OR of the introspection
            and circular-fragment flags. The descriptive `operation`, `ast.operationName` and `ast.variables` fields
            reflect the first operation in source order. When a document may carry more than one operation, gate on the
            aggregate security metrics rather than on the descriptive operation fields.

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
    private static final int DEFAULT_FIELD_WEIGHT      = 1;
    private static final int DEFAULT_MAX_DEPTH         = 100;

    /**
     * Complexity factor applied to query depth. Each level of nesting multiplies
     * the base complexity by this factor.
     * Default is 2, meaning a query with depth 3 adds 6 to the complexity score (3
     * * 2).
     */
    public static final int DEPTH_COMPLEXITY_FACTOR = 2;

    private static final int     MAX_QUERY_SIZE_BYTES  = 512 * 1024;
    private static final int     MAX_SCHEMA_CACHE_SIZE = 20;
    private static final int     MAX_SCHEMA_SIZE_BYTES = 512 * 1024;
    private static final float   CACHE_LOAD_FACTOR     = 0.75f;
    private static final boolean CACHE_ACCESS_ORDER    = true;

    static final String ERROR_CIRCULAR_FRAGMENT            = "Fragment '%s' contains a circular reference.";
    static final String ERROR_FRAGMENT_EXPANSION_TOO_LARGE = "Expanded fragments exceed the maximum size of %s bytes.";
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
     * <p/>
     * Returns a object containing all security metrics and validation
     * results. Parsing and validation
     * happen in a single pass for optimal performance.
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
        try {
            requireQueryWithinBounds(query.value());
            val document      = new Parser().parseDocument(query.value());
            val graphQLSchema = parseSchemaWithCache(schema.value());

            val result = ObjectValue.builder();

            val validationErrors = new Validator().validateDocument(graphQLSchema, document, Locale.ENGLISH);
            val isValid          = validationErrors.isEmpty();

            result.put(FIELD_VALID, Value.of(isValid));

            if (!isValid) {
                val errors = ArrayValue.builder();
                validationErrors.forEach(error -> errors.add(Value.of(error.getMessage())));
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
     * <p/>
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
        try {
            requireQueryWithinBounds(query.value());
            val document = new Parser().parseDocument(query.value());
            val result   = ObjectValue.builder();

            result.put(FIELD_VALID, Value.of(true));

            return analyzeDocument(document, result);

        } catch (InvalidSyntaxException | IllegalArgumentException exception) {
            return handleParseException(exception, ERROR_QUERY_PARSE_FAILED);
        }
    }

    /**
     * Calculates weighted complexity for a parsed query.
     * <p/>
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
     * @return Value containing the weighted complexity score
     */
    @Function(docs = """
            ```
            graphql.complexity(OBJECT parsed, OBJECT fieldWeights) -> NUMBER
            ```

            Calculates weighted complexity with custom field weights.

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

        val fieldsValue = parsed.get(FIELD_FIELDS);
        val depthValue  = parsed.get(FIELD_DEPTH);

        if (!(fieldsValue instanceof ArrayValue fieldsArray)) {
            return Value.of(0);
        }

        var fieldComplexity = 0;

        for (Value field : fieldsArray) {
            if (field instanceof TextValue textValue) {
                val fieldName   = textValue.value();
                val weightValue = fieldWeights.get(fieldName);
                val weight      = weightValue instanceof NumberValue numberValue ? numberValue.value().intValue()
                        : DEFAULT_FIELD_WEIGHT;
                fieldComplexity += weight;
            }
        }

        val depth           = depthValue instanceof NumberValue depthNumber ? depthNumber.value().intValue() : 1;
        val depthComplexity = depth * DEPTH_COMPLEXITY_FACTOR;
        val totalComplexity = fieldComplexity + depthComplexity;

        return Value.of(totalComplexity);
    }

    /**
     * Parses and validates a GraphQL schema definition.
     * <p/>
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
        try {
            val schemaString = schema.value();
            requireSchemaWithinBounds(schemaString);
            val schemaParser           = new SchemaParser();
            val typeDefinitionRegistry = schemaParser.parse(schemaString);

            val result = ObjectValue.builder();
            result.put(FIELD_VALID, Value.of(true));
            result.put(FIELD_AST, buildSchemaAst(typeDefinitionRegistry));

            return result.build();

        } catch (SchemaProblem | IllegalArgumentException exception) {
            val result = ObjectValue.builder();
            result.put(FIELD_VALID, Value.of(false));
            result.put(FIELD_AST, ObjectValue.builder().build());

            val errors = ArrayValue.builder();
            errors.add(Value.of(exception.getMessage()));
            result.put(FIELD_ERRORS, errors.build());

            return result.build();
        }
    }

    /**
     * Builds a schema AST representation from a type definition registry.
     *
     * @param typeDefinitionRegistry
     * the schema type definition registry
     *
     * @return ObjectValue representing the schema structure
     */
    private static ObjectValue buildSchemaAst(graphql.schema.idl.TypeDefinitionRegistry typeDefinitionRegistry) {
        val astNode    = ObjectValue.builder();
        val typesArray = ArrayValue.builder();

        typeDefinitionRegistry.types().values().forEach(typeDef -> {
            val typeNode = ObjectValue.builder();
            typeNode.put(FIELD_KIND, Value.of(typeDef.getClass().getSimpleName()));
            typeNode.put(FIELD_NAME, Value.of(typeDef.getName()));
            typesArray.add(typeNode.build());
        });

        typeDefinitionRegistry.scalars().values().forEach(scalarDef -> {
            val typeNode = ObjectValue.builder();
            typeNode.put(FIELD_KIND, Value.of(scalarDef.getClass().getSimpleName()));
            typeNode.put(FIELD_NAME, Value.of(scalarDef.getName()));
            typesArray.add(typeNode.build());
        });

        astNode.put(FIELD_TYPES, typesArray.build());

        val directivesArray = ArrayValue.builder();
        typeDefinitionRegistry.getDirectiveDefinitions().values().forEach(directiveDef -> {
            val directiveNode = ObjectValue.builder();
            directiveNode.put(FIELD_NAME, Value.of(directiveDef.getName()));
            directivesArray.add(directiveNode.build());
        });
        astNode.put(FIELD_DIRECTIVES, directivesArray.build());

        return astNode.build();
    }

    /**
     * Collects all operation definitions from a parsed document.
     * <p/>
     * A GraphQL document may contain several named operations. The one actually
     * executed is chosen at request time by the {@code operationName} parameter,
     * which an authorization gate does not observe. All operations are therefore
     * analyzed and the security metrics aggregate the worst case across them.
     *
     * @param document
     * the parsed GraphQL document
     *
     * @return the operation definitions in source order
     *
     * @throws IllegalArgumentException
     * if no operation definition is found
     */
    private static List<OperationDefinition> extractOperations(Document document) {
        val operations = document.getDefinitions().stream().filter(OperationDefinition.class::isInstance)
                .map(OperationDefinition.class::cast).toList();
        if (operations.isEmpty()) {
            throw new IllegalArgumentException(ERROR_NO_OPERATION_FOUND);
        }
        return operations;
    }

    /**
     * Analyzes a GraphQL query in a single pass, collecting all metrics at once.
     * <p/>
     * Every operation definition in the document is traversed and the metrics
     * aggregate the worst case (maximum depth and pagination limit, union of
     * fields, logical OR of introspection and circular-fragment flags). The
     * descriptive {@code operation}, {@code operationName} and {@code variables}
     * fields reflect the first operation in source order.
     *
     * @param document
     * the parsed document
     * @param result
     * the result builder with the validity flag
     *
     * @return the query result or a numeric error
     */
    private static Value analyzeDocument(Document document, ObjectValue.Builder result) {
        val metrics    = new QueryMetrics();
        val operations = extractOperations(document);

        val firstOperation = operations.get(0);
        metrics.operation     = switch (firstOperation.getOperation()) {
                              case QUERY        -> OPERATION_QUERY;
                              case MUTATION     -> OPERATION_MUTATION;
                              case SUBSCRIPTION -> OPERATION_SUBSCRIPTION;
                              };
        metrics.operationName = Objects.requireNonNullElse(firstOperation.getName(), "");
        metrics.variables     = extractVariablesFromOperation(firstOperation, metrics);

        val fragments   = document.getDefinitionsOfType(FragmentDefinition.class);
        val definitions = new HashMap<String, FragmentDefinition>();
        for (val fragment : fragments) {
            definitions.put(fragment.getName(), fragment);
        }
        val inspection = new QueryInspection(metrics, definitions);
        for (OperationDefinition operation : operations) {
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
        private final Iterator<?>    selections;
        private final String         fragmentName;
        private final OutputPosition start;
        private int                  depth = 1;
        private int                  rootFields;

        private SelectionFrame(SelectionSet selectionSet) {
            this(selectionSet, null, null);
        }

        private SelectionFrame(SelectionSet selectionSet, String fragmentName, OutputPosition start) {
            this.selections   = selectionSet.getSelections().iterator();
            this.fragmentName = fragmentName;
            this.start        = start;
        }

        private void includeSpread(int fragmentDepth, int fragmentRootFields) {
            depth       = Math.max(depth, fragmentDepth);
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

        private ErrorValue inspect(SelectionSet selectionSet) {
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
                metrics.depth           = Math.clamp(frame.depth, metrics.depth, DEFAULT_MAX_DEPTH);
                metrics.rootFieldCount += frame.rootFields;
            } else {
                val parent = stack.peek();
                parent.depth = Math.max(parent.depth, frame.depth + 1);
            }
        }

        private ErrorValue inspectSpread(String name, SelectionFrame parent) {
            val definition = definitions.get(name);
            if (definition == null) {
                return Value.error(ERROR_UNKNOWN_FRAGMENT, name);
            }
            if (active.contains(name)) {
                metrics.hasCircularFragments = true;
                return Value.error(ERROR_CIRCULAR_FRAGMENT, name);
            }

            // Charge the compact body at every spread, including the cost of transitive spreads.
            val summary = summaries.get(name);
            val start   = position();
            if (summary == null) {
                expandedBytes += AstPrinter.printAstCompact(definition.getSelectionSet())
                        .getBytes(StandardCharsets.UTF_8).length;
            } else {
                expandedBytes += summary.end.bytes - summary.start.bytes;
            }
            if (expandedBytes > MAX_QUERY_SIZE_BYTES) {
                return Value.error(ERROR_FRAGMENT_EXPANSION_TOO_LARGE, MAX_QUERY_SIZE_BYTES);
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
            for (int i = start; i < end; i++) {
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
        if (field.getArguments() == null || field.getArguments().isEmpty()) {
            return; // No arguments
        }

        val fieldArgs = ObjectValue.builder();

        for (Argument argument : field.getArguments()) {
            val argName  = argument.getName();
            val argValue = argument.getValue();

            fieldArgs.put(argName, convertGraphQLValueToValue(argValue, metrics));

            if (PAGINATION_ARGS_LOWER.contains(argName.toLowerCase()) && argValue instanceof IntValue intValue) {
                metrics.updateMaxPaginationLimit(saturatedLong(intValue.getValue()));
            }
        }

        metrics.arguments.add(Map.entry(field.getName(), fieldArgs.build()));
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
        if (container.getDirectives() == null || container.getDirectives().isEmpty()) {
            return; // No directives
        }

        val directives = container.getDirectives();

        for (Directive directive : directives) {
            val directiveNode = ObjectValue.builder();
            directiveNode.put(FIELD_NAME, Value.of(directive.getName()));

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
            fragmentInfo.put(FIELD_TYPE_NAME, Value.of(typeName));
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
            return; // Null selection set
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
     * <p/>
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
        case IntValue intValue                        ->
            metrics.checkedNumber(Value.of(new BigDecimal(intValue.getValue())));
        case FloatValue floatValue                    -> metrics.checkedNumber(Value.of(floatValue.getValue()));
        case StringValue stringValue                  -> {
            val string = stringValue.getValue();
            yield string != null ? Value.of(string) : Value.NULL;
        }
        case BooleanValue booleanValue                -> Value.of(booleanValue.isValue());
        case EnumValue enumValue                      -> Value.of(enumValue.getName());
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
            varObject.put(VARIABLE_MARKER, Value.of(variableRef.getName()));
            yield varObject.build();
        }
        default                                       -> Value.of(value.toString());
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
        result.put(FIELD_OPERATION, Value.of(OPERATION_QUERY));
        result.put(FIELD_DEPTH, Value.of(0));
        result.put(FIELD_FIELD_COUNT, Value.of(0));
        result.put(FIELD_COMPLEXITY, Value.of(0));

        result.put(FIELD_FIELDS, ArrayValue.builder().build());

        val security = ObjectValue.builder();
        security.put(FIELD_ALIAS_COUNT, Value.of(0));
        security.put(FIELD_ROOT_FIELD_COUNT, Value.of(0));
        security.put(FIELD_BATCHING_SCORE, Value.of(0));
        security.put(FIELD_MAX_PAGINATION_LIMIT, Value.of(0));
        security.put(FIELD_HAS_CIRCULAR_FRAGMENTS, Value.of(circularFragments));
        security.put(FIELD_IS_INTROSPECTION, Value.of(false));
        security.put(FIELD_DIRECTIVE_COUNT, Value.of(0));
        security.put(FIELD_DIRECTIVES_PER_FIELD, Value.of(0.0));
        result.put(FIELD_SECURITY, security.build());

        val ast = ObjectValue.builder();
        ast.put(FIELD_OPERATION_NAME, Value.of(""));
        ast.put(FIELD_TYPES, ArrayValue.builder().build());
        ast.put(FIELD_DIRECTIVES, ArrayValue.builder().build());
        ast.put(FIELD_VARIABLES, ObjectValue.builder().build());
        ast.put(FIELD_FRAGMENTS, ObjectValue.builder().build());
        ast.put(FIELD_FRAGMENT_COUNT, Value.of(0));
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
        result.put(FIELD_VALID, Value.of(false));
        val errors = ArrayValue.builder();
        errors.add(Value.of(errorMessage));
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
     *
     * @throws IllegalArgumentException
     * if schema exceeds maximum size
     */
    private static GraphQLSchema parseSchemaWithCache(String schemaString) {
        requireSchemaWithinBounds(schemaString);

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
            val hashBytes = digest.digest(schemaString.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 is guaranteed to be available
            throw new IllegalStateException(ERROR_SHA256_NOT_AVAILABLE, exception);
        }
    }

    private static void requireQueryWithinBounds(String query) {
        if (query.getBytes(StandardCharsets.UTF_8).length > MAX_QUERY_SIZE_BYTES) {
            throw new IllegalArgumentException(ERROR_QUERY_TOO_LARGE.formatted(MAX_QUERY_SIZE_BYTES));
        }
    }

    private static void requireSchemaWithinBounds(String schema) {
        if (schema.getBytes(StandardCharsets.UTF_8).length > MAX_SCHEMA_SIZE_BYTES) {
            throw new IllegalArgumentException(ERROR_SCHEMA_TOO_LARGE.formatted(MAX_SCHEMA_SIZE_BYTES));
        }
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
        items.forEach(item -> array.add(Value.of(item)));
        return array.build();
    }

    /**
     * Mutable metrics accumulator for collecting query analysis data during a
     * single-pass traversal. Provides methods
     * to update metrics and populate the final result object.
     */
    private static class QueryMetrics {
        String                               operation            = OPERATION_QUERY;
        String                               operationName        = "";
        List<String>                         fields               = new ArrayList<>();
        int                                  depth                = 0;
        ObjectValue                          variables            = ObjectValue.builder().build();
        Set<String>                          types                = new HashSet<>();
        List<ObjectValue>                    directivesList       = new ArrayList<>();
        ObjectValue.Builder                  fragments            = ObjectValue.builder();
        int                                  aliasCount           = 0;
        int                                  rootFieldCount       = 0;
        long                                 maxPaginationLimit   = 0;
        List<Map.Entry<String, ObjectValue>> arguments            = new ArrayList<>();
        int                                  fragmentCount        = 0;
        boolean                              hasCircularFragments = false;
        ErrorValue                           numberError          = null;

        /**
         * Keeps the first error of a number the value model cannot hold.
         *
         * @param number
         * the converted number or its error
         *
         * @return the argument
         */
        Value checkedNumber(Value number) {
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
        void updateMaxPaginationLimit(long limit) {
            maxPaginationLimit = Math.max(maxPaginationLimit, limit);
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
        void populateResult(ObjectValue.Builder result) {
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
            result.put(FIELD_OPERATION, Value.of(operation));
            result.put(FIELD_FIELDS, arrayFrom(fields));
            result.put(FIELD_FIELD_COUNT, Value.of(fieldCount));
            result.put(FIELD_DEPTH, Value.of(depth));
            result.put(FIELD_COMPLEXITY, Value.of(fieldCount + ((long) depth * DEPTH_COMPLEXITY_FACTOR)));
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

            security.put(FIELD_ALIAS_COUNT, Value.of(aliasCount));
            security.put(FIELD_ROOT_FIELD_COUNT, Value.of(rootFieldCount));
            security.put(FIELD_BATCHING_SCORE,
                    Value.of((long) aliasCount * BATCHING_SCORE_MULTIPLIER + rootFieldCount));
            security.put(FIELD_MAX_PAGINATION_LIMIT, Value.of(maxPaginationLimit));
            security.put(FIELD_HAS_CIRCULAR_FRAGMENTS, Value.of(hasCircularFragments));
            security.put(FIELD_IS_INTROSPECTION,
                    Value.of(fields.stream().anyMatch(field -> field.startsWith(INTROSPECTION_PREFIX))));
            security.put(FIELD_DIRECTIVE_COUNT, Value.of(directiveCount));
            security.put(FIELD_DIRECTIVES_PER_FIELD,
                    Value.of(fieldCount > 0 ? (double) directiveCount / fieldCount : 0.0));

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

            ast.put(FIELD_OPERATION_NAME, Value.of(operationName));
            ast.put(FIELD_TYPES, arrayFrom(new ArrayList<>(types)));
            ast.put(FIELD_VARIABLES, variables);
            val fieldArguments = ObjectValue.builder();
            arguments.forEach(entry -> fieldArguments.put(entry.getKey(), entry.getValue()));
            ast.put(FIELD_ARGUMENTS, fieldArguments.build());
            ast.put(FIELD_FRAGMENTS, fragments.build());
            ast.put(FIELD_FRAGMENT_COUNT, Value.of(fragmentCount));

            val directivesArray = ArrayValue.builder();
            directivesList.forEach(directivesArray::add);
            ast.put(FIELD_DIRECTIVES, directivesArray.build());

            result.put(FIELD_AST, ast.build());
        }
    }
}
