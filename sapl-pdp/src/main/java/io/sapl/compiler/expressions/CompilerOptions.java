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
package io.sapl.compiler.expressions;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * The validated compiler options of a PDP configuration.
 * <p>
 * An absent option has its default. Every present option must have the type
 * and range of its field, and every key must name an option.
 *
 * @param indexing the policy indexing strategy
 * @param lowLatencyMode whether operators subscribe all children eagerly
 * @param unrollInOperator whether the {@code in} operator over a constant
 * array is unrolled
 * @param minPoliciesForIndexing the number of policies from which automatic
 * indexing builds an index
 * @param maxDnfClauses the clause limit of the canonical index
 * @param maxIndexNodes the node limit of the SMTDD index
 * @param maxPolicyDocuments the limit on SAPL documents in one configuration
 * @param maxTotalSizeMegabytes the limit on the total size of the SAPL
 * documents in one configuration
 */
public record CompilerOptions(
        IndexingStrategy indexing,
        boolean lowLatencyMode,
        boolean unrollInOperator,
        int minPoliciesForIndexing,
        int maxDnfClauses,
        int maxIndexNodes,
        int maxPolicyDocuments,
        int maxTotalSizeMegabytes) {

    public static final String OPTION_INDEXING = "indexing";
    public static final String OPTION_LOW_LATENCY_MODE = "lowLatencyMode";
    public static final String OPTION_MAX_DNF_CLAUSES = "maxDnfClauses";
    public static final String OPTION_MAX_INDEX_NODES = "maxIndexNodes";
    public static final String OPTION_MAX_POLICY_DOCUMENTS = "maxPolicyDocuments";
    public static final String OPTION_MAX_TOTAL_SIZE_MEGABYTES = "maxTotalSizeMegabytes";
    public static final String OPTION_MIN_POLICIES_FOR_INDEXING = "minPoliciesForIndexing";
    public static final String OPTION_UNROLL_IN_OPERATOR = "unrollInOperator";

    /** The options of a configuration that sets none. */
    public static final CompilerOptions DEFAULTS = new CompilerOptions(IndexingStrategy.AUTO, true, false, 10, 10_000,
            500_000, 10_000, 1024);

    private static final String ERROR_BOOLEAN_OPTION_INVALID = "The compiler option '%s' must be true or false, but was: %s.";
    private static final String ERROR_INDEXING_OPTION_INVALID = "The compiler option '%s' must be one of AUTO, NAIVE, CANONICAL or SMTDD, but was: %s.";
    private static final String ERROR_INTEGER_OPTION_INVALID = "The compiler option '%s' must be an integer from %d to %d, but was: %s.";
    private static final String ERROR_OPTION_UNKNOWN = "The compiler option '%s' is not known.";

    private static final Set<String> OPTIONS = Set.of(OPTION_INDEXING, OPTION_LOW_LATENCY_MODE, OPTION_MAX_DNF_CLAUSES,
            OPTION_MAX_INDEX_NODES, OPTION_MAX_POLICY_DOCUMENTS, OPTION_MAX_TOTAL_SIZE_MEGABYTES,
            OPTION_MIN_POLICIES_FOR_INDEXING, OPTION_UNROLL_IN_OPERATOR);

    /** The strategies for indexing the policies of a configuration. */
    public enum IndexingStrategy {
        AUTO,
        NAIVE,
        CANONICAL,
        SMTDD
    }

    /**
     * Validates the {@code compilerOptions} object of a PDP configuration.
     *
     * @param options the options as configured
     * @return the validated options, with the default for every absent option
     * @throws SaplCompilerException if a key names no option or a value is
     * not valid for its option
     */
    public static CompilerOptions of(ObjectValue options) {
        for (val key : options.keySet()) {
            if (!OPTIONS.contains(key)) {
                throw new SaplCompilerException(String.format(Locale.ROOT, ERROR_OPTION_UNKNOWN, key));
            }
        }
        return new CompilerOptions(indexing(options),
                booleanOption(options, OPTION_LOW_LATENCY_MODE, DEFAULTS.lowLatencyMode),
                booleanOption(options, OPTION_UNROLL_IN_OPERATOR, DEFAULTS.unrollInOperator),
                integerOption(options, OPTION_MIN_POLICIES_FOR_INDEXING, 0, DEFAULTS.minPoliciesForIndexing),
                integerOption(options, OPTION_MAX_DNF_CLAUSES, 1, DEFAULTS.maxDnfClauses),
                integerOption(options, OPTION_MAX_INDEX_NODES, 1, DEFAULTS.maxIndexNodes),
                integerOption(options, OPTION_MAX_POLICY_DOCUMENTS, 1, DEFAULTS.maxPolicyDocuments),
                integerOption(options, OPTION_MAX_TOTAL_SIZE_MEGABYTES, 1, DEFAULTS.maxTotalSizeMegabytes));
    }

    private static IndexingStrategy indexing(ObjectValue options) {
        val value = options.get(OPTION_INDEXING);
        if (value == null) {
            return DEFAULTS.indexing;
        }
        if (value instanceof TextValue(var name)) {
            val normalized = name.toUpperCase(Locale.ROOT);
            for (val strategy : IndexingStrategy.values()) {
                if (strategy.name().equals(normalized)) {
                    return strategy;
                }
            }
        }
        throw new SaplCompilerException(
                String.format(Locale.ROOT, ERROR_INDEXING_OPTION_INVALID, OPTION_INDEXING, value));
    }

    private static boolean booleanOption(ObjectValue options, String key, boolean defaultValue) {
        val value = options.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof BooleanValue(var flag)) {
            return flag;
        }
        throw new SaplCompilerException(String.format(Locale.ROOT, ERROR_BOOLEAN_OPTION_INVALID, key, value));
    }

    private static int integerOption(ObjectValue options, String key, int minimum, int defaultValue) {
        val value = options.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof NumberValue(var number) && isWholeNumberInRange(number, minimum)) {
            return number.intValueExact();
        }
        throw new SaplCompilerException(
                String.format(Locale.ROOT, ERROR_INTEGER_OPTION_INVALID, key, minimum, Integer.MAX_VALUE, value));
    }

    private static boolean isWholeNumberInRange(BigDecimal number, int minimum) {
        return number.compareTo(BigDecimal.valueOf(minimum)) >= 0
                && number.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0
                && number.stripTrailingZeros().scale() <= 0;
    }
}
