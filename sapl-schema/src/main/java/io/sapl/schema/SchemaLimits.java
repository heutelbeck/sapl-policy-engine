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

import com.heutelbeck.rustregex4j.RegexLimits;

/**
 * The limits of a compiled schema. Each limit is inclusive.
 *
 * @param maxValueDepthLevels how many levels of fields and elements a value
 * may have below its root
 * @param maxSchemaNodes how many schema locations the schema and all variable
 * schemas it references may have together
 * @param maxSchemaValues how many JSON values the schema and all variable
 * schemas it references may hold together, literals and annotations included
 * @param maxErrors how many validation errors a report holds
 * @param regexLimits the limits for compiling a pattern and searching a string
 */
public record SchemaLimits(
        int maxValueDepthLevels,
        int maxSchemaNodes,
        int maxSchemaValues,
        int maxErrors,
        RegexLimits regexLimits) {
    static final String ERROR_LIMIT_BELOW_MINIMUM = "The limit %s must be at least %d, but it is %d.";
    private static final int DEFAULT_MAX_VALUE_DEPTH_LEVELS = 256;
    private static final int DEFAULT_MAX_SCHEMA_NODES = 10_000;
    private static final int DEFAULT_MAX_SCHEMA_VALUES = 100_000;
    private static final int DEFAULT_MAX_ERRORS = 100;
    private static final int DEFAULT_MAX_PATTERN_BYTES = 1_024;
    private static final int DEFAULT_MAX_NESTING_LEVELS = 64;
    private static final int DEFAULT_MAX_COMPILED_REGEX_BYTES = 256 * 1_024;
    private static final int DEFAULT_MAX_DFA_BYTES = 2 * 1_024 * 1_024;
    private static final int DEFAULT_MAX_SEARCHED_TEXT_UTF8_BYTES = 64 * 1_024;

    /**
     * Rejects a limit below its minimum. A schema needs room for one node and
     * one value. The other limits may be zero.
     *
     * @param maxValueDepthLevels how many levels of fields and elements a value
     * may have below its root
     * @param maxSchemaNodes how many schema locations the schema and all
     * variable schemas it references may have together
     * @param maxSchemaValues how many JSON values the schema and all variable
     * schemas it references may hold together, literals and annotations
     * included
     * @param maxErrors how many validation errors a report holds
     * @param regexLimits the limits for compiling a pattern and searching a
     * string
     * @throws IllegalArgumentException if a limit is below its minimum
     * @throws NullPointerException if the regex limits are null
     */
    public SchemaLimits {
        requireAtLeast(0, maxValueDepthLevels, "maxValueDepthLevels");
        requireAtLeast(1, maxSchemaNodes, "maxSchemaNodes");
        requireAtLeast(1, maxSchemaValues, "maxSchemaValues");
        requireAtLeast(0, maxErrors, "maxErrors");
        requireNonNull(regexLimits);
    }

    /**
     * Returns the profile defaults.
     *
     * @return the default limits, with the regex limits of SAPL
     */
    public static SchemaLimits defaults() {
        return new SchemaLimits(DEFAULT_MAX_VALUE_DEPTH_LEVELS, DEFAULT_MAX_SCHEMA_NODES, DEFAULT_MAX_SCHEMA_VALUES,
                DEFAULT_MAX_ERRORS, new RegexLimits(DEFAULT_MAX_PATTERN_BYTES, DEFAULT_MAX_NESTING_LEVELS,
                        DEFAULT_MAX_COMPILED_REGEX_BYTES, DEFAULT_MAX_DFA_BYTES, DEFAULT_MAX_SEARCHED_TEXT_UTF8_BYTES));
    }

    private static void requireAtLeast(int minimum, int limit, String name) {
        if (limit < minimum) {
            throw new IllegalArgumentException(ERROR_LIMIT_BELOW_MINIMUM.formatted(name, minimum, limit));
        }
    }
}
