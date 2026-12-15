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
package io.sapl.schema;

import java.io.Serial;

import org.jspecify.annotations.Nullable;

/** The schema or a variable schema it references cannot be compiled under the profile and the limits. */
public final class InvalidSchemaException extends IllegalArgumentException {
    @Serial
    private static final long serialVersionUID              = 1L;
    static final String       ERROR_INVALID_SCHEMA          = "The schema at '%s' was rejected with problem %s.";
    static final String       ERROR_INVALID_VARIABLE_SCHEMA = "The schema of variable '%s', referenced at '%s', was rejected at '%s' with problem %s.";

    private final SchemaProblem    problem;
    private final String           schemaPointer;
    private final @Nullable String variable;
    private final @Nullable String referencePointer;

    InvalidSchemaException(SchemaProblem problem,
            String schemaPointer,
            @Nullable String variable,
            @Nullable String referencePointer) {
        super(message(problem, schemaPointer, variable, referencePointer));
        this.problem          = problem;
        this.schemaPointer    = schemaPointer;
        this.variable         = variable;
        this.referencePointer = referencePointer;
    }

    /**
     * Tells why the compilation failed.
     *
     * @return the compilation problem
     */
    public SchemaProblem problem() {
        return problem;
    }

    /**
     * Locates the problem in the schema, or in the variable schema that
     * {@link #variable()} names.
     *
     * @return a JSON Pointer
     */
    public String schemaPointer() {
        return schemaPointer;
    }

    /**
     * Names the variable whose schema holds the problem.
     *
     * @return the name of the variable, or null if the schema holds the
     * problem
     */
    public @Nullable String variable() {
        return variable;
    }

    /**
     * Locates the first reference in the schema that led to the variable
     * schema that holds the problem. Of several references to the variable
     * it is the one nearest to the root of the schema, and of several equally
     * near ones the one that comes first in schema order.
     *
     * @return a JSON Pointer, or null if the schema holds the problem
     */
    public @Nullable String referencePointer() {
        return referencePointer;
    }

    private static String message(SchemaProblem problem, String schemaPointer, @Nullable String variable,
            @Nullable String referencePointer) {
        if (variable == null) {
            return ERROR_INVALID_SCHEMA.formatted(schemaPointer, problem);
        }
        return ERROR_INVALID_VARIABLE_SCHEMA.formatted(variable, referencePointer, schemaPointer, problem);
    }
}
