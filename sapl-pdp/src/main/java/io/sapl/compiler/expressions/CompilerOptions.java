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

import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.compiler.util.LinearRegex;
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
 * @param maxIndexNodes the limit on the nodes of all kinds the SMTDD index
 * creates while it is built
 * @param maxIndexDepth the limit on the length of an evaluation path of the
 * SMTDD index
 * @param maxPolicyDocuments the limit on SAPL documents in one configuration
 * @param maxTotalSizeMegabytes the limit on the total size of the SAPL
 * documents in one configuration
 * @param regexMaxPatternBytes the length limit in UTF-8 bytes of a regular
 * expression of the operator {@code =~} or of an enforced schema
 * @param regexNestLimit the nesting limit of the groups, classes and
 * repetitions of such a regular expression
 * @param regexSizeLimitKilobytes the size limit in units of 1024 bytes of
 * such a regular expression once compiled
 * @param regexDfaSizeLimitKilobytes the size limit in units of 1024 bytes of
 * the lazy DFA of a search with such a regular expression
 * @param regexMaxTextBytes the length limit in UTF-8 bytes of a text such a
 * regular expression is matched against
 */
public record CompilerOptions(
        IndexingStrategy indexing,
        boolean lowLatencyMode,
        boolean unrollInOperator,
        int minPoliciesForIndexing,
        int maxDnfClauses,
        int maxIndexNodes,
        int maxIndexDepth,
        int maxPolicyDocuments,
        int maxTotalSizeMegabytes,
        int regexMaxPatternBytes,
        int regexNestLimit,
        int regexSizeLimitKilobytes,
        int regexDfaSizeLimitKilobytes,
        int regexMaxTextBytes) {

    public static final String OPTION_INDEXING = "indexing";
    public static final String OPTION_LOW_LATENCY_MODE = "lowLatencyMode";
    public static final String OPTION_MAX_DNF_CLAUSES = "maxDnfClauses";
    public static final String OPTION_MAX_INDEX_DEPTH = "maxIndexDepth";
    public static final String OPTION_MAX_INDEX_NODES = "maxIndexNodes";
    public static final String OPTION_MAX_POLICY_DOCUMENTS = "maxPolicyDocuments";
    public static final String OPTION_MAX_TOTAL_SIZE_MEGABYTES = "maxTotalSizeMegabytes";
    public static final String OPTION_MIN_POLICIES_FOR_INDEXING = "minPoliciesForIndexing";
    public static final String OPTION_REGEX_DFA_SIZE_LIMIT_KILOBYTES = "regexDfaSizeLimitKilobytes";
    public static final String OPTION_REGEX_MAX_PATTERN_BYTES = "regexMaxPatternBytes";
    public static final String OPTION_REGEX_MAX_TEXT_BYTES = "regexMaxTextBytes";
    public static final String OPTION_REGEX_NEST_LIMIT = "regexNestLimit";
    public static final String OPTION_REGEX_SIZE_LIMIT_KILOBYTES = "regexSizeLimitKilobytes";
    public static final String OPTION_UNROLL_IN_OPERATOR = "unrollInOperator";

    /** The options of a configuration that sets none. */
    public static final CompilerOptions DEFAULTS = new CompilerOptions(IndexingStrategy.AUTO, true, false, 10, 10_000,
            500_000, 1000, 10_000, 1024, LinearRegex.DEFAULT_MAX_PATTERN_BYTES, LinearRegex.DEFAULT_NEST_LIMIT,
            LinearRegex.DEFAULT_SIZE_LIMIT_KILOBYTES, LinearRegex.DEFAULT_DFA_SIZE_LIMIT_KILOBYTES,
            LinearRegex.DEFAULT_MAX_TEXT_BYTES);

    /**
     * The longest evaluation path a configuration can admit. Building and
     * merging a diagram take stack for every level, and this depth fits the
     * stack of a thread.
     */
    public static final int MAX_INDEX_DEPTH_LIMIT = 2000;

    /**
     * The largest size limit of a compiled regular expression and of its lazy
     * DFA. The limits are passed on in bytes as signed 64-bit numbers.
     */
    public static final int MAX_REGEX_SIZE_LIMIT_KILOBYTES = 1024 * 1024;

    /**
     * The deepest nesting a configuration can admit. Compiling a pattern takes
     * stack for every level, and this depth fits the stack of a thread.
     */
    public static final int MAX_REGEX_NEST_LIMIT = 256;

    static final String ERROR_BOOLEAN_OPTION_INVALID = "The compiler option '%s' must be true or false, but was: %s.";
    static final String ERROR_INDEXING_OPTION_INVALID = "The compiler option '%s' must be one of AUTO, NAIVE, CANONICAL or SMTDD, but was: %s.";
    static final String ERROR_INTEGER_OPTION_INVALID = "The compiler option '%s' must be an integer from %d to %d, but was: %s.";
    static final String ERROR_OPTION_UNKNOWN = "The compiler option '%s' is not known.";

    private static final Set<String> OPTIONS = Set.of(OPTION_INDEXING, OPTION_LOW_LATENCY_MODE, OPTION_MAX_DNF_CLAUSES,
            OPTION_MAX_INDEX_DEPTH, OPTION_MAX_INDEX_NODES, OPTION_MAX_POLICY_DOCUMENTS,
            OPTION_MAX_TOTAL_SIZE_MEGABYTES, OPTION_MIN_POLICIES_FOR_INDEXING, OPTION_REGEX_DFA_SIZE_LIMIT_KILOBYTES,
            OPTION_REGEX_MAX_PATTERN_BYTES, OPTION_REGEX_MAX_TEXT_BYTES, OPTION_REGEX_NEST_LIMIT,
            OPTION_REGEX_SIZE_LIMIT_KILOBYTES, OPTION_UNROLL_IN_OPERATOR);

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
                integerOption(options, OPTION_MAX_INDEX_DEPTH, 1, MAX_INDEX_DEPTH_LIMIT, DEFAULTS.maxIndexDepth),
                integerOption(options, OPTION_MAX_POLICY_DOCUMENTS, 1, DEFAULTS.maxPolicyDocuments),
                integerOption(options, OPTION_MAX_TOTAL_SIZE_MEGABYTES, 1, DEFAULTS.maxTotalSizeMegabytes),
                integerOption(options, OPTION_REGEX_MAX_PATTERN_BYTES, 1, DEFAULTS.regexMaxPatternBytes),
                integerOption(options, OPTION_REGEX_NEST_LIMIT, 1, MAX_REGEX_NEST_LIMIT, DEFAULTS.regexNestLimit),
                integerOption(options, OPTION_REGEX_SIZE_LIMIT_KILOBYTES, 1, MAX_REGEX_SIZE_LIMIT_KILOBYTES,
                        DEFAULTS.regexSizeLimitKilobytes),
                integerOption(options, OPTION_REGEX_DFA_SIZE_LIMIT_KILOBYTES, 1, MAX_REGEX_SIZE_LIMIT_KILOBYTES,
                        DEFAULTS.regexDfaSizeLimitKilobytes),
                integerOption(options, OPTION_REGEX_MAX_TEXT_BYTES, 1, DEFAULTS.regexMaxTextBytes));
    }

    /**
     * The limits for the operator {@code =~} and the patterns of enforced
     * schemas. A larger size limit admits larger patterns at the price of
     * compile time and of native memory per pattern and thread.
     *
     * @return the limits of these options
     */
    public RegexLimits regexLimits() {
        return LinearRegex.limitsOf(regexMaxPatternBytes, regexNestLimit, regexSizeLimitKilobytes,
                regexDfaSizeLimitKilobytes, regexMaxTextBytes);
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
        return integerOption(options, key, minimum, Integer.MAX_VALUE, defaultValue);
    }

    private static int integerOption(ObjectValue options, String key, int minimum, int maximum, int defaultValue) {
        val value = options.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof NumberValue(var number) && isWholeNumberInRange(number, minimum, maximum)) {
            return number.intValueExact();
        }
        throw new SaplCompilerException(
                String.format(Locale.ROOT, ERROR_INTEGER_OPTION_INVALID, key, minimum, maximum, value));
    }

    private static boolean isWholeNumberInRange(BigDecimal number, int minimum, int maximum) {
        return number.compareTo(BigDecimal.valueOf(minimum)) >= 0 && number.compareTo(BigDecimal.valueOf(maximum)) <= 0
                && number.stripTrailingZeros().scale() <= 0;
    }
}
