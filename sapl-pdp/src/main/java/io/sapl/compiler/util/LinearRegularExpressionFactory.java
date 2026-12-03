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
package io.sapl.compiler.util;

import com.heutelbeck.rustregex4j.RegexLimits;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.regex.RegularExpression;
import com.networknt.schema.regex.RegularExpressionFactory;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;

/**
 * A networknt {@link RegularExpressionFactory} that compiles the JSON Schema
 * {@code pattern} keywords with {@link LinearRegex}, so schema patterns are
 * matched in linear time with the same syntax and limits as the operator
 * {@code =~}.
 * <p>
 * As the JSON Schema specification demands, a {@code pattern} matches if it
 * matches any part of the text. The syntax is that of {@link LinearRegex}, not
 * ECMAScript: long form Unicode properties such as {@code \p{Letter}} are read
 * as they are, and {@code $} outside multi line mode matches at the end of the
 * text only, as in ECMAScript. An invalid or too large pattern throws a
 * {@link RegexRefusedException} when the schema is loaded. A text the engine
 * cannot search, because it exceeds the text limit or holds an unpaired
 * surrogate, fails the validation with a {@link SchemaException}, so that a
 * negated pattern cannot let it through.
 */
public final class LinearRegularExpressionFactory implements RegularExpressionFactory {

    static final String ERROR_PROPERTY_NAME_TOO_LONG = "A property name is longer than the text limit of regular expressions.";

    private final RegexLimits limits;

    LinearRegularExpressionFactory(RegexLimits limits) {
        this.limits = limits;
    }

    @Override
    public RegularExpression getRegularExpression(String regex) {
        val pattern = LinearRegex.compileOrRefuse(regex, limits);
        return value -> {
            try {
                return LinearRegex.matches(pattern, value);
            } catch (RegexSearchFailedException failure) {
                // networknt passes a SchemaException on without logging it.
                throw new SchemaException(failure);
            }
        };
    }

    /**
     * Installs this factory on a {@link SchemaRegistry} builder, so that every
     * {@code pattern} keyword evaluated by the resulting registry is matched in
     * linear time, and a pattern {@link LinearRegex} refuses fails the schema
     * with a {@link SchemaException} without being logged.
     *
     * @param builder the schema-registry builder to configure
     * @param limits the limits for the patterns of the schemas
     */
    public static void applyTo(SchemaRegistry.Builder builder, RegexLimits limits) {
        val factory = new LinearRegularExpressionFactory(limits);
        builder.schemaRegistryConfig(SchemaRegistryConfig.builder().regularExpressionFactory(factory).build())
                .dialectRegistry(new LinearRegexDialectRegistry(factory));
    }

    /**
     * Installs this factory with the default limits of {@link LinearRegex}.
     *
     * @param builder the schema-registry builder to configure
     */
    public static void applyTo(SchemaRegistry.Builder builder) {
        applyTo(builder, LinearRegex.LIMITS);
    }

    /**
     * Refuses a value with a property name longer than the text limit. A
     * pattern of a schema could not search such a name, and whether a schema
     * applies a pattern to a name depends on the course of the validation. So
     * no value with such a name is validated at all.
     *
     * @param subject the value to validate
     * @param maxTextBytes the longest text a pattern searches, in bytes of UTF-8
     * @throws SchemaException if a property name anywhere in the value is longer
     */
    public static void requireSearchablePropertyNames(JsonNode subject, int maxTextBytes) {
        if (subject instanceof ObjectNode object) {
            for (val property : object.properties()) {
                if (isLongerThan(property.getKey(), maxTextBytes)) {
                    throw new SchemaException(ERROR_PROPERTY_NAME_TOO_LONG);
                }
                requireSearchablePropertyNames(property.getValue(), maxTextBytes);
            }
        } else if (subject instanceof ArrayNode array) {
            for (val element : array) {
                requireSearchablePropertyNames(element, maxTextBytes);
            }
        }
    }

    private static boolean isLongerThan(String text, int maxBytes) {
        // A character takes at most three bytes of UTF-8.
        return text.length() > maxBytes / 3 && text.getBytes(StandardCharsets.UTF_8).length > maxBytes;
    }
}
