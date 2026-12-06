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
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

import org.jetbrains.annotations.NotNull;

import io.sapl.api.SaplVersion;
import lombok.NonNull;
import lombok.experimental.Delegate;
import lombok.val;

/**
 * Array value implementing List semantics. The underlying list is immutable.
 * <p>
 * Direct list usage:
 *
 * <pre>{@code
 * ArrayValue permissions = Value.ofArray(Value.of("read"), Value.of("write"), Value.of("delete"));
 * Value first = permissions.get(0);
 * for (Value perm : permissions) {
 *     grantPermission(perm);
 * }
 * }</pre>
 * <p>
 * Builder for fluent construction:
 *
 * <pre>{@code
 * ArrayValue roles = ArrayValue.builder().add(Value.of("admin")).add(Value.of("user")).build();
 * }</pre>
 * <p>
 * Error handling:
 *
 * <pre>{@code
 * Value result = array.get(999);
 * if (result instanceof ErrorValue error) {
 *     log.warn("Index out of bounds: {}", error.message());
 * }
 * }</pre>
 */
public final class ArrayValue implements Value, List<Value> {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    static final String ERROR_ARRAY_INDEX_OUT_OF_BOUNDS       = "Array index out of bounds: %d (size: %d).";
    static final String ERROR_BUILDER_ALREADY_USED            = "Builder has already been used.";
    static final String ERROR_CANNOT_GET_FIRST_OF_EMPTY_ARRAY = "Cannot get first element of empty array.";
    static final String ERROR_CANNOT_GET_LAST_OF_EMPTY_ARRAY  = "Cannot get last element of empty array.";

    @Delegate(excludes = ExcludedMethods.class)
    private final List<Value> value;

    // Lazily cached hashCode. Safe because the backing list is immutable. Mirrors String's cache pattern.
    private int hash;

    /**
     * Creates an array of the given elements. The list is copied.
     *
     * @param elements the elements
     */
    public ArrayValue(@NonNull List<Value> elements) {
        this.value = List.copyOf(elements);
    }

    /**
     * Creates an array of the given elements. The array is copied.
     *
     * @param elements the elements
     */
    public ArrayValue(@NonNull Value[] elements) {
        this(List.of(elements));
    }

    /**
     * Creates a builder for fluent array construction.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for fluent ArrayValue construction.
     * <p>
     * Builders are single-use only. After calling build(), the builder cannot be
     * reused. This prevents immutability
     * violations from the zero-copy optimization.
     */
    public static final class Builder {
        private ArrayList<Value> elements = new ArrayList<>();

        /**
         * Adds a value to the array.
         *
         * @param value
         * the value to add
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder add(Value value) {
            if (elements == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            elements.add(value);
            return this;
        }

        /**
         * Adds multiple values to the array.
         *
         * @param values
         * the values to add
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder addAll(Value... values) {
            if (elements == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            for (val value : values) {
                add(value);
            }
            return this;
        }

        /**
         * Adds multiple values to the array.
         *
         * @param values
         * the values to add
         *
         * @return this builder
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public Builder addAll(Collection<? extends Value> values) {
            if (elements == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            for (val value : values) {
                add(value);
            }
            return this;
        }

        /**
         * Builds the immutable ArrayValue. Returns the singleton for empty arrays.
         * After calling this method, the builder cannot be reused.
         *
         * @return the constructed ArrayValue
         *
         * @throws IllegalStateException
         * if builder has already been used
         */
        public ArrayValue build() {
            if (elements == null) {
                throw new IllegalStateException(ERROR_BUILDER_ALREADY_USED);
            }
            if (elements.isEmpty()) {
                elements = null;
                return Value.EMPTY_ARRAY;
            }
            val result = new ArrayValue(elements);
            elements = null;
            return result;
        }
    }

    @Override
    public @NotNull String toString() {
        return '[' + value.stream().map(Value::toString).collect(Collectors.joining(", ")) + ']';
    }

    @Override
    public boolean equals(Object that) {
        if (this == that) {
            return true;
        }
        if (!(that instanceof List<?> thatList)) {
            return false;
        }
        return value.equals(thatList);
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
     * Returns the element at the specified position.
     * <p>
     * Returns ErrorValue for invalid indices instead of throwing
     * IndexOutOfBoundsException, consistent with SAPL's
     * error-as-value model.
     *
     * @param index
     * index of the element
     *
     * @return the element, or ErrorValue if index is out of bounds
     */
    @Override
    public @NotNull Value get(int index) {
        if (index < 0 || index >= value.size()) {
            return new ErrorValue(ERROR_ARRAY_INDEX_OUT_OF_BOUNDS.formatted(index, value.size()));
        }
        return value.get(index);
    }

    /**
     * Returns the first element.
     * <p>
     * Returns ErrorValue if the array is empty instead of throwing
     * NoSuchElementException, consistent with SAPL's
     * error-as-value model.
     *
     * @return the first element, or ErrorValue if array is empty
     */
    @Override
    public @NotNull Value getFirst() {
        if (value.isEmpty()) {
            return new ErrorValue(ERROR_CANNOT_GET_FIRST_OF_EMPTY_ARRAY);
        }
        return value.getFirst();
    }

    /**
     * Returns the last element.
     * <p>
     * Returns ErrorValue if the array is empty instead of throwing
     * NoSuchElementException, consistent with SAPL's
     * error-as-value model.
     *
     * @return the last element, or ErrorValue if array is empty
     */
    @Override
    public @NotNull Value getLast() {
        if (value.isEmpty()) {
            return new ErrorValue(ERROR_CANNOT_GET_LAST_OF_EMPTY_ARRAY);
        }
        return value.getLast();
    }

    /**
     * Returns the portion between the specified indices as a new ArrayValue.
     *
     * @param fromIndex
     * low endpoint (inclusive)
     * @param toIndex
     * high endpoint (exclusive)
     *
     * @return a sublist as ArrayValue
     */
    @Override
    public @NotNull List<Value> subList(int fromIndex, int toIndex) {
        return new ArrayValue(value.subList(fromIndex, toIndex));
    }

    /**
     * Appends another array to this array, returning a new ArrayValue containing
     * all elements from both arrays.
     * <p>
     * This operation is optimized for identity returns when either array is empty:
     * appending to an empty array returns the argument unchanged, and appending an
     * empty array returns this array unchanged.
     *
     * @param other the array to append (must not be null)
     * @return a new ArrayValue containing all elements from this array followed by
     * all elements from the other array, or one of the original arrays if
     * the other is empty
     */
    public ArrayValue append(ArrayValue other) {
        if (this.isEmpty()) {
            return other;
        }
        if (other.isEmpty()) {
            return this;
        }
        return builder().addAll(this).addAll(other).build();
    }

    /**
     * Methods excluded from Lombok delegation to preserve Value semantics. These
     * methods require custom implementations
     * for error handling.
     */
    private interface ExcludedMethods {
        boolean equals(Object obj);

        int hashCode();

        String toString();

        Value get(int index);

        Value getFirst();

        Value getLast();

        List<Value> subList(int fromIndex, int toIndex);
    }
}
