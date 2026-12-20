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
        Use `graphql.isExecutable(query)` to check syntax and
        `graphql.validateQuery(query, schema)` to validate the whole document.
        Both return a Boolean. Pass the query and the service schema as text in
        GraphQL syntax and Schema Definition Language (SDL), respectively.

        For a report, use `graphql.analyzeQuery(query, schema)` or omit the schema
        for checks that need only the query. Static inspection includes every
        operation and every reachable fragment spread. To authorize one operation
        with its variables, use `graphql.analyzeOperation`. No function executes
        the request or fetches a schema.

        Check `isValid` before using a report. For a cost limit, also require
        `bounded` before comparing `nodes`. For example, this policy limits the
        selected operation to 1000 field occurrences with unit weights.

        ```sapl
        policy "limit selected GraphQL operation"
        permit
            var report = graphql.analyzeOperation(resource.query, resource.operationName,
                resource.variables, resource["schema"]);
            report.isValid;
            report.bounded;
            report.nodes <= 1000;
        ```

        The report keys `valid`, `operation`, `ast`, `security` and `complexity`
        are gone. Read `operations`, `selections`, `directives` and the top-level
        metrics instead. Use `graphql.complexity(query, schema, weights)` for a
        weighted count across all operations.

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
        limits give false for predicates and `isValid: false` for reports. Only a
        wrong argument type gives a SAPL error for a report. A policy should test
        `isValid` first. The `errors` array lists distinct message texts in discovery
        order. A failed check can prevent dependent checks from running.
        SDL may declare built-in directives explicitly. Repeated locations in a
        definition count once. Directive names must be unique. Built-in scalar and
        introspection type names are reserved.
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
    @Function(schema = "{\"type\":\"boolean\"}", docs = """
            `graphql.isExecutable(query)`

            Checks executable syntax only. Unsupported syntax and exhausted budgets return false.
            """)
    public static Value isExecutable(Value query) {
        if (!(query instanceof TextValue(String source)))
            return Value.FALSE;
        val check = new Check();
        new Parser(source, check).document();
        return of(check.ok());
    }

    /**
     * Expands the reads of all operations in source order.
     *
     * @param query GraphQL source
     * @return validity, messages and available query metrics
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            `graphql.analyzeQuery(query)`

            Returns an object with Boolean `isValid` and an `errors` array of message
            texts, empty when valid. Test `isValid` first. Without SDL it covers syntax,
            operation names and anonymity, unique keys, fragment use and cycles, variable
            definitions and uses, and subscription root restrictions. At least one
            operation is required. Field existence and type checks require SDL.

            A parsed query retains all metrics even when validation fails. A query syntax
            error or an exhausted limit leaves only `isValid: false` and `errors`.

            `operations` lists all operations in source order. `fields`, `paths` and
            `selections` describe every reachable field occurrence. `rootFields` lists
            the top level occurrences. `directives` records each application. Each spread
            visits every matching definition in order. Missing targets and a name already
            on the current path add no fields. An ambiguous `variables` or `arguments`
            map is absent from its entry when duplicate keys would overwrite a value.

            `fieldCount`, `rootFieldCount`, `aliasCount` and `depth` count fields, roots,
            aliases and the longest field path. `introspection` tests actual field names.
            `maxPaginationLimit` is the largest explicit nonnegative pagination integer,
            zero if none occurs and null if any pagination value is unresolved.

            For example, `graphql.analyzeQuery("{x}")` has `isValid: true`, `errors: []`
            and `fieldCount: 1`. For `"{x} fragment F on Query{y}"` the fragment is unused.
            The result has `isValid: false`, a fragment error and the same one field `x`.
            """)
    public static Value analyzeQuery(TextValue query) {
        if (query == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value(), null).result(null);
    }

    /**
     * Inspects all operations and validates them against the schema.
     *
     * @param query GraphQL source
     * @param schema type system definitions and extensions
     * @return schema-aware validity, messages and available query metrics
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            `graphql.analyzeQuery(query, schema)`

            Returns an object with Boolean `isValid` and an `errors` array of message
            texts, empty when valid. Test `isValid` first. It requires valid SDL and
            successful static validation of every operation, as in `validateQuery`.
            An unreadable or invalid schema leaves the query metrics available.

            A parsed query retains all metrics even when validation fails. A query syntax
            error or an exhausted limit leaves only `isValid: false` and `errors`.

            `operations` lists all operations in source order. `fields`, `paths` and
            `selections` describe every reachable field occurrence. `rootFields` lists
            the top level occurrences. `directives` records each application. Each spread
            visits every matching definition in order. Missing targets and a name already
            on the current path add no fields. An ambiguous `variables` or `arguments`
            map is absent from its entry when duplicate keys would overwrite a value.

            `fieldCount`, `rootFieldCount`, `aliasCount` and `depth` count fields, roots,
            aliases and the longest field path. `introspection` tests actual field names.
            `maxPaginationLimit` is the largest explicit nonnegative pagination integer,
            zero if none occurs and null if any pagination value is unresolved.

            For example, `graphql.analyzeQuery("{x}", "type Query{x:Int}")` has
            `isValid: true`, `errors: []`, `fields: ["x"]` and `fieldCount: 1`.
            Replacing the query with `"{missing}"` gives `isValid: false` and a field
            error. The result still has `fields: ["missing"]` and `fieldCount: 1`.
            """)
    public static Value analyzeQuery(TextValue query, TextValue schema) {
        if (query == null || schema == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value(), schema.value()).result(null);
    }

    /**
     * Collects the selected operation up to field execution.
     *
     * @param query GraphQL source
     * @param operationName operation name or null or undefined for a single operation
     * @param variables supplied variable values
     * @param schema type system definitions and extensions
     * @return validity, messages and the selected fields and cost when valid
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            `graphql.analyzeOperation(query, operationName, variables, schema)`

            Returns an object with Boolean `isValid` and an `errors` array of message
            texts, empty when valid. Test `isValid` first. The whole document and SDL
            must validate. Supply a name, or null or undefined for a single operation.
            Supply variables as an object keyed by name without the dollar sign.
            Extra keys count against the limits and are ignored during coercion.
            Defaults apply only to missing values. Custom scalar values pass through
            for the service to check. Any failure leaves only `isValid: false` and
            `errors`. There are no partial metrics or cost fields.

            The `analyzeQuery` metrics cover just the chosen operation. Its variable
            declarations remain visible. Field and directive arguments substitute
            coerced variables. Skip and include conditions filter selections before
            collection. Equal response keys merge within a concrete type scope.
            For abstract results all possible branches count, with distinct sets of
            possible objects counted separately. No fields are executed.

            `nodes` and `bounded` use the rules of `complexity` with unit weights.
            Pagination variables use their coerced values. An unknown size gives
            `bounded: false` and `nodes: null`.

            For example, with `type Query{x:Int}`, selecting `Q` in `query Q{x x}`
            with `{}` gives `isValid: true`, `errors: []`, `fields: ["x"]` and
            `nodes: 1`. Selecting `Z` gives `isValid: false` and an operation error.
            """)
    public static Value analyzeOperation(TextValue query, Value operationName, ObjectValue variables,
            TextValue schema) {
        if (query == null || variables == null || schema == null || !(operationName instanceof TextValue
                || Value.NULL.equals(operationName) || Value.UNDEFINED.equals(operationName)))
            return error(ERROR_INPUT);
        val name = operationName instanceof TextValue(String text) ? text : null;
        return new Inspection(query.value(), schema.value()).selected(name, variables);
    }

    /**
     * Checks every operation against the supplied schema.
     *
     * @param query GraphQL source
     * @param schema type system definitions and extensions
     * @return true only if all static checks succeed within the limits
     */
    @Function(schema = "{\"type\":\"boolean\"}", docs = """
            `graphql.validateQuery(query, schema)`

            Checks all operations against SDL. Invalid or unsupported input and exhausted budgets return false.
            Custom scalar literals and variables of the declared type pass statically. The service checks coercion.
            """)
    public static Value validateQuery(Value query, Value schema) {
        return of(query instanceof TextValue source && schema instanceof TextValue definitions
                && analyzeQuery(source, definitions) instanceof ObjectValue report
                && Value.TRUE.equals(report.get("isValid")));
    }

    /**
     * Checks the schema and describes its declarations.
     *
     * @param schema type system definitions and extensions
     * @return validity, messages and available schema declarations
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            `graphql.parseSchema(schema)`

            Returns an object with Boolean `isValid` and an `errors` array of message
            texts, empty when valid. Test `isValid` first. It means the SDL parses and
            passes static type system checks with all extensions applied. Unreadable SDL
            or an exhausted limit leaves only `isValid: false` and `errors`.

            Readable SDL retains each unambiguous declaration map even if validation fails.
            `roots` maps operation kinds to declared or conventional type names. It is
            absent for multiple schema definitions or duplicate root mappings.
            `types` describes fields, inputs, enum values and members. It is absent for
            conflicting declaration keys or an extension without a matching type.
            `directives` lists explicit directive definitions and is absent for conflicting
            directive or argument definitions. `applications` lists directives by schema
            coordinate. It is absent if a type or directive map is ambiguous, an extension
            cannot be attached or an application contains duplicate argument keys.

            For example, `type Query{x:Int}` is valid. In `type Query{x:Missing}` the
            unknown type makes `isValid` false. The declared type of `Query.x` is still
            available as `types.Query.fields.x.type` with the value `"Missing"`.
            """)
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
     * @return validity, messages and cost fields for valid input
     */
    @Function(schema = "{\"type\":\"object\"}", docs = """
            `graphql.complexity(query, schema, weights)`

            Returns an object with Boolean `isValid` and an `errors` array of message
            texts, empty when valid. Test `isValid` first. It requires a valid query,
            schema and weights within the budgets. On failure both `nodes` and `bounded`
            are absent. A size, product or running total above 1000000000000 fails even
            when another branch is unbounded.

            When valid, test `bounded` before using `nodes`, the weighted upper bound on
            response field occurrences across all operations. The schema identifies list
            fields. The bound assumes resolvers enforce the supplied sizes. It does not
            bound response bytes, scalar list items or runtime.

            Each selection contributes its field weight times the product of the sizes
            of all enclosing list fields. A list multiplies its children only. Count aliases,
            repeated fragments and conditional selections separately. Use actual field
            names as keys in `weights`. Missing weights default to 1. Supply at most 4096
            weights, each an integer from 0 through 2147483647.

            For every list, use the largest explicit integer among `first`, `last`, `limit`
            and `take` on that field, ignoring ASCII case. Zero is allowed. A size is unknown
            if no such argument occurs or any matching argument is a variable, has a minus
            sign or is not an integer literal. A list of lists has no bound for its inner
            lists. Defaults, `skip` and `offset` never supply a size. An unknown size gives
            `{"isValid":true,"errors":[],"bounded":false,"nodes":null}`.

            For example, let `users` and `posts` return lists. With `{"title":2}` as weights,
            `{users(first:2){id posts(limit:3){title}}}` counts 1 for users, 2 for id,
            2 for posts and 2 times 3 times 2 for title. The result is
            `{"isValid":true,"errors":[],"nodes":17,"bounded":true}`. With empty weights
            it is 11 nodes. If `first` expects an Int, `{users(first:1.5){id}}` gives
            `isValid: false` and an input error, with neither cost field present.
            """)
    public static Value complexity(TextValue query, TextValue schema, ObjectValue weights) {
        if (query == null || schema == null || weights == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value(), schema.value()).result(weights);
    }
}
