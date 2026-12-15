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

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import lombok.val;

/**
 * A compiled schema. It checks whether a value is valid, reports where a
 * value violates it, and lists the paths it describes for an editor.
 * <p>
 * A compiled schema is immutable and safe to share between threads. Compiling
 * resolves all references, so it keeps no link to the variables it was
 * compiled with.
 */
public final class Schema {
    /** How many proposals {@link #proposals(String, int)} lists at most. */
    public static final int DEFAULT_MAX_PROPOSALS = 100;

    static final String ERROR_NEGATIVE_MAX_PATH_DEPTH_LEVELS = "The maximum number of path levels must not be negative, but was %d.";
    static final String ERROR_NEGATIVE_MAX_PROPOSALS         = "The maximum number of proposals must not be negative, but was %d.";

    private final List<Node>     nodes;
    private final SchemaLiterals literals;
    private final SchemaLimits   limits;

    Schema(List<Node> nodes, SchemaLiterals literals, SchemaLimits limits) {
        this.nodes    = nodes;
        this.literals = literals;
        this.limits   = limits;
    }

    /**
     * Compiles the schema and every variable schema it references, directly
     * or through another variable schema.
     *
     * @param schema the schema as a SAPL value
     * @param variables the variable schemas by variable name
     * @param limits the limits of the compiled schema
     * @return the compiled schema
     * @throws InvalidSchemaException if the schema or a referenced variable
     * schema violates the profile
     * @throws NullPointerException if variables or limits are null
     */
    public static Schema compile(Value schema, Map<String, Value> variables, SchemaLimits limits) {
        val reader = new SchemaReader(requireNonNull(variables), requireNonNull(limits));
        return new Schema(reader.read(schema), reader.literals(), limits);
    }

    /**
     * Checks the value until the first validation error.
     *
     * @param value the value to check
     * @return whether the value is valid
     */
    public boolean isValid(@Nullable Value value) {
        return Validator.isValid(nodes, literals, limits, value);
    }

    /**
     * Collects the validation errors of the value up to the error limit.
     *
     * @param value the value to check
     * @return the validation report
     */
    public ValidationReport validate(@Nullable Value value) {
        return Validator.validate(nodes, literals, limits, value);
    }

    /**
     * Lists the first paths the schema describes, at most
     * {@value #DEFAULT_MAX_PROPOSALS} of them. See
     * {@link #proposals(String, int, int)}.
     *
     * @param pathPrefix text preceding every proposed path
     * @param maxPathDepthLevels maximum number of fields and elements on a path
     * @return the distinct paths, and whether the limit left some out
     * @throws NullPointerException if the path prefix is null
     * @throws IllegalArgumentException if the maximum number of path levels is
     * negative
     */
    public Proposals proposals(String pathPrefix, int maxPathDepthLevels) {
        return proposals(pathPrefix, maxPathDepthLevels, DEFAULT_MAX_PROPOSALS);
    }

    /**
     * Lists the first paths the schema describes, in schema order: the order in
     * which the keywords were written, with the paths of a referenced schema in
     * the place of the reference.
     * <p>
     * The search ends at the path that finds no room. The paths listed up to
     * there are those of {@link #allProposals}, in the same order. A proposal
     * of a truncated result can lack a kind or the description that a schema
     * behind the end of the search gives its path.
     *
     * @param pathPrefix text preceding every proposed path
     * @param maxPathDepthLevels maximum number of fields and elements on a path
     * @param maxProposals how many distinct paths the result holds at most
     * @return the distinct paths, and whether the limit left some out
     * @throws NullPointerException if the path prefix is null
     * @throws IllegalArgumentException if the maximum number of path levels or
     * the maximum number of proposals is negative
     */
    public Proposals proposals(String pathPrefix, int maxPathDepthLevels, int maxProposals) {
        if (maxProposals < 0) {
            throw new IllegalArgumentException(ERROR_NEGATIVE_MAX_PROPOSALS.formatted(maxProposals));
        }
        return collectProposals(pathPrefix, maxPathDepthLevels, maxProposals);
    }

    /**
     * Lists all paths the schema describes down to the given depth, in schema
     * order. Their number can grow with every level of a schema that refers to
     * itself.
     * <p>
     * A path exists for every field that properties or required names and for
     * the elements of an array. The kinds of a path are a superset: a valid
     * value has no kind at a listed path that the proposal lacks. A kind can be
     * listed that only the combination of several unions excludes.
     *
     * @param pathPrefix text preceding every proposed path
     * @param maxPathDepthLevels maximum number of fields and elements on a path
     * @return the distinct paths, never truncated
     * @throws NullPointerException if the path prefix is null
     * @throws IllegalArgumentException if the maximum number of path levels is
     * negative
     */
    public Proposals allProposals(String pathPrefix, int maxPathDepthLevels) {
        return collectProposals(pathPrefix, maxPathDepthLevels, Completion.NO_LIMIT);
    }

    private Proposals collectProposals(String pathPrefix, int maxPathDepthLevels, int maxProposals) {
        requireNonNull(pathPrefix);
        if (maxPathDepthLevels < 0) {
            throw new IllegalArgumentException(ERROR_NEGATIVE_MAX_PATH_DEPTH_LEVELS.formatted(maxPathDepthLevels));
        }
        return new Completion(nodes, maxProposals).collect(pathPrefix, maxPathDepthLevels);
    }
}
