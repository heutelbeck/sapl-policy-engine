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

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.*;
import lombok.val;

import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.Check.ERROR_INPUT;
import static io.sapl.graphql.Validation.checkedSchema;

/** Static inspection of GraphQL requests. All failures are SAPL values. */
@FunctionLibrary(name = "graphql", description = "Inspect GraphQL requests and schemas without execution.", libraryDocumentation = """
        Inspect every operation and expand all fragments without executing the request.
        Custom input scalars accept any literal and compatible variables statically.
        Nullability still applies. Only the service can check scalar coercion.

        Each document allows 524288 UTF-8 bytes, 16384 tokens, 256 bytes per name and
        100 per number. Numeric conversion allows exponents from -900 to 900.
        Selection sets and input values allow 32 levels, list types 16.
        Expansion allows 4096 selections and 32 levels across all operations. Input
        checks allow 64 levels. Reports allow 1048576 units, counting 16 per value
        plus UTF-8 bytes of keys, strings and normalized plain numbers.
        A call shares 200000 work units across parsing, expansion, schema and request
        checks, field comparisons and cost. Unsupported constructs and exhausted
        limits yield false for predicates and an error for other functions.
        SDL checks reject built-in redeclarations, repeated directive locations and
        defaults on input object fields whose base type is another input object.
        """)
public final class GraphQLLibrary {
    /** Creates a stateless library for registration with the SAPL function broker. */
    public GraphQLLibrary() {
    }

    /**
     * Checks the executable document grammar only.
     *
     * @param query GraphQL source
     * @return true only when the grammar check succeeds within the limits
     */
    @Function(schema = "{\"type\":\"boolean\"}", docs = "Checks executable syntax only. Unsupported syntax and exhausted budgets return false.")
    public static Value isExecutable(Value query) {
        if (!(query instanceof TextValue(String source)))
            return Value.FALSE;
        val check = new Check();
        new Parser(source, check).document(true);
        return of(check.ok());
    }

    /**
     * Expands the reads of all operations in source order.
     *
     * @param query GraphQL source
     * @return inspection facts or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Lists all possible reads without schema checks. Invalid expansion or exhausted limits give an error.")
    public static Value analyzeQuery(TextValue query) {
        if (query == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value()).result(null, null);
    }

    /**
     * Inspects all operations after static validation.
     *
     * @param query GraphQL source
     * @param schema type system definitions and extensions
     * @return validated inspection facts or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Lists all possible reads after static validation against SDL. Any failure gives an error.")
    public static Value analyzeQuery(TextValue query, TextValue schema) {
        if (query == null || schema == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value()).result(schema.value(), null);
    }

    /**
     * Checks every operation against the supplied schema.
     *
     * @param query GraphQL source
     * @param schema type system definitions and extensions
     * @return true only if all static checks succeed within the limits
     */
    @Function(schema = "{\"type\":\"boolean\"}", docs = """
            Checks all operations against SDL. Invalid or unsupported input and exhausted budgets return false.
            Custom scalar literals and variables of the declared type pass statically. The service checks coercion.
            """)
    public static Value validateQuery(Value query, Value schema) {
        return of(query instanceof TextValue source && schema instanceof TextValue definitions
                && analyzeQuery(source, definitions) instanceof ObjectValue);
    }

    /**
     * Checks the schema and describes its declarations.
     *
     * @param schema type system definitions and extensions
     * @return roots, types and directives or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Checks SDL and returns roots, types and directives with extensions applied. Any failure gives an error.")
    public static Value parseSchema(TextValue schema) {
        if (schema == null)
            return error(ERROR_INPUT);
        return checkedSchema(schema.value(), new Check()).report();
    }

    /**
     * Bounds the weighted response field count across all operations.
     *
     * @param query GraphQL source
     * @param schema type system definitions and extensions
     * @param weights nonnegative integer weights keyed by field name
     * @return nodes and bounded status or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            Returns a weighted upper bound on response field occurrences for all operations.
            The schema identifies list fields. The bound assumes resolvers enforce the
            supplied sizes. It does not bound response bytes, scalar list items or runtime.

            Each selection contributes its field weight times the product of the sizes
            of all enclosing list fields. A list multiplies its children only. Count aliases,
            repeated fragments and conditional selections separately. Use actual field
            names as keys in `weights`. Missing weights default to 1. Supply at most 4096
            weights, each an integer from 0 through 2147483647.

            For every list, use the largest explicit integer among `first`, `last`, `limit`
            and `take` on that field, ignoring ASCII case. Zero is allowed. A size is unknown
            if no such argument occurs or any matching argument is a variable, has a minus
            sign or is not an integer literal. A list of lists has no bound for its inner
            lists. Any unknown size gives `{"nodes":null,"bounded":false}`.
            Defaults, `skip` and `offset` never supply a size. Invalid requests, schemas or
            weights and exhausted budgets give an error. A size, product or running total
            above 1000000000000 also gives an error, even in a request with an unbounded branch.

            For example, let `users` and `posts` return lists. With `{"title":2}` as weights,
            `{users(first:2){id posts(limit:3){title}}}` counts 1 for users, 2 for id,
            2 for posts and 2 times 3 times 2 for title. The result is
            `{"nodes":17,"bounded":true}`. With empty weights it is 11 nodes.
            """)
    public static Value complexity(TextValue query, TextValue schema, ObjectValue weights) {
        if (query == null || schema == null || weights == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value()).result(schema.value(), weights);
    }
}
