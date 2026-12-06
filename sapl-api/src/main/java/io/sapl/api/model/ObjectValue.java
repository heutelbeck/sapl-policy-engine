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
package io.sapl.api.model;

import java.io.Serial;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import io.sapl.api.SaplVersion;
import lombok.NonNull;
import lombok.experimental.Delegate;
import lombok.val;

/**
 * Object value implementing Map semantics. The underlying map is immutable.
 * <p>
 * Direct map usage:
 *
 * <pre>{@code
 * ObjectValue user = Value.ofObject(
 *         Map.of("username", Value.of("alice"), "department", Value.of("engineering"), "clearance", Value.of(3)));
 * Value username = user.get("username");
 * for (Map.Entry<String, Value> entry : user.entrySet()) {
 *     processAttribute(entry.getKey(), entry.getValue());
 * }
 * }</pre>
 * <p>
 * Builder for fluent construction:
 *
 * <pre>{@code
 * ObjectValue metadata = ObjectValue.builder().put("resourceId", Value.of("doc-123")).put("owner", Value.of("bob"))
 *         .build();
 * }</pre>
 * <p>
 * Error handling:
 *
 * <pre>{@code
 * Value result = obj.get(null); // Returns ErrorValue
 * Value result2 = obj.get(123); // Returns ErrorValue (not a String key)
 * }</pre>
 */
public final class ObjectValue implements Value, Map<String, Value> {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    static final String ERROR_BUILDER_ALREADY_USED      = "Builder has already been used.";
    static final String ERROR_INVALID_KEY_TYPE          = "Invalid key type: expected String, got %s.";
    static final String ERROR_KEYS_MUST_BE_TEXT_VALUE   = "Keys must be TextValue.";
    static final String ERROR_KEYS_VALUES_MUST_BE_PAIRS = "Keys and values must be provided in pairs.";
    static final String ERROR_OBJECT_KEY_CANNOT_BE_NULL = "Object key cannot be null.";

    @Delegate(excludes = ExcludedMethods.class)
    private final Map<String, Value> value;

    // Lazily cached hashCode. Safe because the backing map is immutable. Mirrors String's cache pattern.
    private int hash;

    ObjectValue(@NonNull Map<String, Value> properties) {
        this.value = Collections.unmodifiableMap(properties);
    }

    /**
     * Creates an object from alternating keys and values.
     *
     * @param keysAndValues the keys, each a {@link TextValue}, each followed by
     * its value
     * @throws IllegalArgumentException if a key has no value or is no text
     */
    public ObjectValue(@NonNull Value[] keysAndValues) {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException(ERROR_KEYS_VALUES_MUST_BE_PAIRS);
        }
        val properties = new LinkedHashMap<String, Value>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (!(keysAndValues[i] instanceof TextValue(String key))) {
                throw new IllegalArgumentException(ERROR_KEYS_MUST_BE_TEXT_VALUE);
            }
            properties.put(key, keysAndValues[i + 1]);
        }
        this.value = Collections.unmodifiableMap(properties);
    }

    /**
     * Creates a builder for fluent object construction.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for fluent ObjectValue construction.
     * <p>
     * Builders are single-use only. After calling build(), the builder cannot be
     * reused. This prevents immutability violations from the zero-copy
     * optimization.
     */
    public static final class Builder {
        private LinkedHashMap<String, Value> properties = new LinkedHashMap<>();

        /**
         * Adds a property to the object.
         *
         * @param key
         * the property key
         * @param value
         * the property value
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder put(String key, Value value) {
            if (properties == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            properties.put(key, value);
            return this;
        }

        /**
         * Adds multiple properties to the object.
         *
         * @param entries
         * the properties to add
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder putAll(Map<String, Value> entries) {
            if (properties == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            for (val entry : entries.entrySet()) {
                put(entry.getKey(), entry.getValue());
            }
            return this;
        }

        /**
         * Adds all properties from an ObjectValue.
         *
         * @param objectValue
         * the ObjectValue to copy properties from
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder putAll(ObjectValue objectValue) {
            return putAll((Map<String, Value>) objectValue);
        }

        /**
         * Builds the immutable ObjectValue. Returns singleton for empty objects.
         * <p>
         * After calling this method, the builder cannot be reused.
         *
         * @return the constructed ObjectValue
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public ObjectValue build() {
            if (properties == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            if (properties.isEmpty()) {
                properties = null;
                return Value.EMPTY_OBJECT;
            }
            val result = new ObjectValue(properties);
            properties = null;
            return result;
        }
    }

    @Override
    public @NotNull String toString() {
        if (value.isEmpty()) {
            return "{}";
        }
        return '{'
                + value.entrySet().stream().map(entry -> '"' + entry.getKey() + '"' + "=" + entry.getValue().toString())
                        .collect(Collectors.joining(", "))
                + '}';
    }

    @Override
    public boolean equals(Object that) {
        if (this == that) {
            return true;
        }
        if (!(that instanceof Map<?, ?> thatMap)) {
            return false;
        }
        return value.equals(thatMap);
    }

    @Override
    public int hashCode() {
        int h = hash;
        if (h == 0) {
            h    = value.hashCode();
            hash = h;
        }
        return h;
    }

    /**
     * Returns the value for the specified key.
     * <p>
     * Returns ErrorValue for invalid key types instead of throwing
     * ClassCastException, consistent with SAPL's error-as-value model.
     *
     * @param key
     * the key (must be a String)
     *
     * @return the value, null if key not found, or ErrorValue if key is null or not
     * a String
     */
    @Override
    public @Nullable Value get(Object key) {
        if (key == null) {
            return new ErrorValue(ERROR_OBJECT_KEY_CANNOT_BE_NULL);
        }
        if (!(key instanceof String)) {
            return new ErrorValue(ERROR_INVALID_KEY_TYPE.formatted(key.getClass().getSimpleName()));
        }
        return value.get(key);
    }

    /**
     * Returns the value for the specified key, or defaultValue if not found.
     * <p>
     * Returns ErrorValue for invalid key types instead of throwing
     * ClassCastException.
     *
     * @param key
     * the key (must be a String)
     * @param defaultValue
     * the default value if key not found
     *
     * @return the value, defaultValue if key not found, or ErrorValue if key is
     * null or not a String
     */
    @Override
    public @NotNull Value getOrDefault(Object key, Value defaultValue) {
        if (key == null) {
            return new ErrorValue(ERROR_OBJECT_KEY_CANNOT_BE_NULL);
        }
        if (!(key instanceof String)) {
            return new ErrorValue(ERROR_INVALID_KEY_TYPE.formatted(key.getClass().getSimpleName()));
        }
        val valueForKey = value.get(key);
        if (valueForKey == null) {
            // Coalesce a null default so that the @NotNull return contract holds.
            return defaultValue == null ? Value.UNDEFINED : defaultValue;
        }
        return valueForKey;
    }

    /**
     * Returns true if this map contains the specified key.
     * <p>
     * Returns false for non-String keys instead of throwing ClassCastException.
     *
     * @param key
     * key to test
     *
     * @return true if map contains the key (which must be a String)
     */
    @Override
    public boolean containsKey(Object key) {
        return key instanceof String && value.containsKey(key);
    }

    /**
     * Methods excluded from Lombok delegation to preserve Value semantics. These
     * methods require custom implementations for error handling and type safety.
     */
    private interface ExcludedMethods {
        boolean equals(Object obj);

        int hashCode();

        String toString();

        Value get(Object key);

        Value getOrDefault(Object key, Value defaultValue);

        boolean containsKey(Object key);
    }
}
