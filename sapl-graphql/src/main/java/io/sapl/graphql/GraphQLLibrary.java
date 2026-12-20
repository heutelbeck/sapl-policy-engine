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

import java.math.BigDecimal;

import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Validation.checkedSchema;

/** Static inspection of GraphQL requests. All failures are SAPL values. */
@FunctionLibrary(name = "graphql", description = "Inspect GraphQL requests and schemas without execution.")
public final class GraphQLLibrary {
    private static final int        MAX_WEIGHTS       = 4096;
    private static final BigDecimal MAX_WEIGHT_POINTS = BigDecimal.valueOf(Integer.MAX_VALUE);

    private GraphQLLibrary() {
    }

    /**
     * Checks only the executable document grammar.
     *
     * @param query GraphQL source
     * @return syntax verdict or an error on resource exhaustion
     */
    @Function(schema = "{\"type\":\"boolean\"}", docs = "Checks executable document syntax only.")
    public static Value isExecutable(TextValue query) {
        if (query == null)
            return error(ERROR_INPUT);
        val check = new Check();
        new Parser(query.value(), check).document(true);
        if (check.ok() || check.syntaxError())
            return of(check.ok());
        return check.failure();
    }

    /**
     * Expands the reads of all operations in source order.
     *
     * @param query GraphQL source
     * @return inspection facts or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Lists possible reads of every operation, expanding fragments.")
    public static Value analyzeQuery(TextValue query) {
        if (query == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value()).result(null);
    }

    /**
     * Checks an executable document against the supplied schema.
     *
     * @param query GraphQL source
     * @param schema type system definitions
     * @return validated inspection facts or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Checks all operations against SDL before returning inspection facts.")
    public static Value validateQuery(TextValue query, TextValue schema) {
        if (query == null || schema == null)
            return error(ERROR_INPUT);
        return new Inspection(query.value()).result(schema.value());
    }

    /**
     * Checks the schema and describes its declarations.
     *
     * @param schema type system definitions
     * @return roots, types and directives or an error
     */
    @Function(schema = "{\"type\":\"object\"}", docs = "Checks schema definitions and returns the declared types, fields and directives.")
    public static Value parseSchema(TextValue schema) {
        if (schema == null)
            return error(ERROR_INPUT);
        return checkedSchema(schema.value(), new Check()).report();
    }

    /**
     * Adds the cost of each field occurrence and twice the field depth.
     *
     * @param query GraphQL source
     * @param weights nonnegative integer weights keyed by field name
     * @return weighted cost or an error
     */
    @Function(schema = "{\"type\":\"integer\"}", docs = "Sums field weights per occurrence plus twice the field depth.")
    public static Value complexity(TextValue query, ObjectValue weights) {
        if (query == null || weights == null || weights.size() > MAX_WEIGHTS)
            return error(ERROR_WEIGHTS);
        for (val entry : weights.entrySet()) {
            if (!Lexer.isName(entry.getKey()) || !(entry.getValue() instanceof NumberValue(BigDecimal n))
                    || n.signum() < 0 || n.compareTo(MAX_WEIGHT_POINTS) > 0 || n.stripTrailingZeros().scale() > 0)
                return error(ERROR_WEIGHTS);
        }
        return new Inspection(query.value()).cost(weights);
    }
}
