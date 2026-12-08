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
package io.sapl.attributes.repository;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.shared.NameValidator;
import lombok.NonNull;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

import static io.sapl.api.shared.NameValidator.MAX_NAME_LENGTH;
import static io.sapl.api.shared.NameValidator.requireValidLibraryName;
import static io.sapl.api.shared.NameValidator.requireValidName;
import static java.util.Collections.unmodifiableSortedMap;

/**
 * Selects the addresses of a PDP id whose values a reader lists or counts.
 * Every condition the filter has must hold, a condition it does not have holds
 * for every address. Values are compared as SAPL compares them, so the number
 * {@code 1} equals {@code 1.0} and the order of the members of an object does
 * not matter.
 *
 * @param name the condition on the attribute name
 * @param entity the condition on the entity
 * @param arguments the arguments by their position, counted from zero
 * (defensively copied, ordered by position)
 * @param argumentCount the number of arguments, or {@code null} for any number
 *
 * @since 5.0.0
 */
public record AttributeFilter(
        @NonNull NameCondition name,
        @NonNull EntityCondition entity,
        @NonNull SortedMap<Integer, Value> arguments,
        @Nullable Integer argumentCount) {

    static final String ERROR_ARGUMENT_COUNT_NEGATIVE = "The number of arguments of a filter must be at least zero.";
    static final String ERROR_ERROR_VALUE = "An error is no attribute value, so a filter cannot compare with one.";
    static final String ERROR_LIBRARY_TOO_LONG = "The library of a filter must have at most %d characters, but has %d.";
    static final String ERROR_NESTED_TOO_DEEPLY = "A value that a filter compares with must be nested no deeper than %d levels of arrays and objects.";
    static final String ERROR_NUL = "A value that a filter compares with must not hold the character U+0000, which no address holds.";
    static final String ERROR_POSITION_BEYOND_COUNT = "A filter compares an argument at a position beyond its number of arguments.";
    static final String ERROR_POSITION_NEGATIVE = "The position of an argument of a filter must be at least zero.";

    /** The filter that selects every address. */
    public static final AttributeFilter ALL = new AttributeFilter(NameCondition.ANY, EntityCondition.ANY,
            new TreeMap<>(), null);

    /**
     * Checks the conditions and copies the arguments.
     *
     * @throws IllegalArgumentException if the filter has an argument position
     * or a number of arguments below zero, a position beyond the number of
     * arguments, or compares with an error or with a value nested deeper than
     * {@link ValueJsonMarshaller#MAX_DEPTH} levels of arrays and objects
     */
    public AttributeFilter {
        if (argumentCount != null && argumentCount < 0) {
            throw new IllegalArgumentException(ERROR_ARGUMENT_COUNT_NEGATIVE);
        }
        for (val argument : arguments.entrySet()) {
            if (argument.getKey() < 0) {
                throw new IllegalArgumentException(ERROR_POSITION_NEGATIVE);
            }
            if (argumentCount != null && argument.getKey() >= argumentCount) {
                throw new IllegalArgumentException(ERROR_POSITION_BEYOND_COUNT);
            }
            requireComparable(argument.getValue());
        }
        if (entity instanceof EntityCondition.EqualTo(var value)) {
            requireComparable(value);
        }
        arguments = unmodifiableSortedMap(new TreeMap<>(arguments));
    }

    /**
     * @param name the condition on the attribute name
     * @return this filter, selecting only addresses whose name meets it. It
     * replaces the condition on the name this filter had.
     */
    public AttributeFilter withName(@NonNull NameCondition name) {
        return new AttributeFilter(name, entity, arguments, argumentCount);
    }

    /**
     * @param name the fully qualified attribute name
     * @return this filter, selecting only addresses with this name. It replaces
     * the condition on the name this filter had.
     * @throws IllegalArgumentException if the name is not fully qualified
     */
    public AttributeFilter withName(@NonNull String name) {
        return withName(new NameCondition.Exactly(name));
    }

    /**
     * @param library the library of the attribute name
     * @return this filter, selecting only addresses whose name is of this
     * library. It replaces the condition on the name this filter had.
     * @throws IllegalArgumentException if the library is not a name of one
     * segment or is too long
     */
    public AttributeFilter withLibrary(@NonNull String library) {
        return withName(new NameCondition.InLibrary(library));
    }

    /**
     * @param entity the condition on the entity
     * @return this filter, selecting only addresses whose entity meets it
     */
    public AttributeFilter withEntity(@NonNull EntityCondition entity) {
        return new AttributeFilter(name, entity, arguments, argumentCount);
    }

    /**
     * @param position the position of the argument, counted from zero
     * @param value the value the argument equals
     * @return this filter, selecting only addresses with this argument at this
     * position
     */
    public AttributeFilter withArgument(int position, @NonNull Value value) {
        val withArgument = new TreeMap<>(arguments);
        withArgument.put(position, value);
        return new AttributeFilter(name, entity, withArgument, argumentCount);
    }

    /**
     * @param count the number of arguments
     * @return this filter, selecting only addresses with this many arguments
     */
    public AttributeFilter withArgumentCount(int count) {
        return new AttributeFilter(name, entity, arguments, count);
    }

    /**
     * @param address an address
     * @return whether the address meets every condition of this filter
     */
    public boolean matches(@NonNull AttributeAddress address) {
        return name.matches(address.name()) && entity.matches(address.entity())
                && (argumentCount == null || address.arguments().size() == argumentCount) && matchesArguments(address);
    }

    private boolean matchesArguments(AttributeAddress address) {
        val addressArguments = address.arguments();
        for (Map.Entry<Integer, Value> argument : arguments.entrySet()) {
            val position = argument.getKey();
            if (position >= addressArguments.size() || !argument.getValue().equals(addressArguments.get(position))) {
                return false;
            }
        }
        return true;
    }

    /** A filter compares only with a value that an address may hold. */
    private static void requireComparable(Value value) {
        if (AttributeAddress.isNestedTooDeeply(value)) {
            throw new IllegalArgumentException(ERROR_NESTED_TOO_DEEPLY.formatted(ValueJsonMarshaller.MAX_DEPTH));
        }
        if (AttributeAddress.holdsError(value)) {
            throw new IllegalArgumentException(ERROR_ERROR_VALUE);
        }
        if (AttributeAddress.holdsNul(value)) {
            throw new IllegalArgumentException(ERROR_NUL);
        }
    }

    /**
     * The condition of a filter on the attribute name of an address.
     *
     * @since 5.0.0
     */
    public sealed interface NameCondition {

        /** Any name. */
        NameCondition ANY = new Any();

        /**
         * @param name the fully qualified attribute name of an address
         * @return whether the name meets the condition
         */
        boolean matches(@NonNull String name);

        /** Any name. */
        record Any() implements NameCondition {
            @Override
            public boolean matches(@NonNull String name) {
                return true;
            }
        }

        /**
         * Exactly one fully qualified attribute name.
         *
         * @param name the name
         */
        record Exactly(@NonNull String name) implements NameCondition {

            /**
             * @throws IllegalArgumentException if the name is not fully qualified
             */
            public Exactly {
                requireValidName(name);
            }

            @Override
            public boolean matches(@NonNull String name) {
                return this.name.equals(name);
            }
        }

        /**
         * The names of one library.
         *
         * @param library the library, the part of a name before its dot
         */
        record InLibrary(@NonNull String library) implements NameCondition {

            /**
             * @throws IllegalArgumentException if the library is longer than
             * {@link NameValidator#MAX_NAME_LENGTH} or is not a name of one
             * segment, as the part of a fully qualified name before its dot is
             */
            public InLibrary {
                if (library.length() > MAX_NAME_LENGTH) {
                    throw new IllegalArgumentException(
                            ERROR_LIBRARY_TOO_LONG.formatted(MAX_NAME_LENGTH, library.length()));
                }
                requireValidLibraryName(library);
            }

            @Override
            public boolean matches(@NonNull String name) {
                return name.startsWith(library + ".");
            }
        }
    }

    /**
     * The condition of a filter on the entity of an address.
     *
     * @since 5.0.0
     */
    public sealed interface EntityCondition {

        /** Any entity, and no entity. */
        EntityCondition ANY = new Any();

        /** No entity: only environment attributes. */
        EntityCondition ENVIRONMENT = new Environment();

        /**
         * @param entity the entity of an address, or {@code null} for an
         * environment attribute
         * @return whether the entity meets the condition
         */
        boolean matches(@Nullable Value entity);

        /** Any entity, and no entity. */
        record Any() implements EntityCondition {
            @Override
            public boolean matches(@Nullable Value entity) {
                return true;
            }
        }

        /** No entity: only environment attributes. */
        record Environment() implements EntityCondition {
            @Override
            public boolean matches(@Nullable Value entity) {
                return entity == null;
            }
        }

        /**
         * An entity equal to a value.
         *
         * @param value the value the entity equals
         */
        record EqualTo(@NonNull Value value) implements EntityCondition {
            @Override
            public boolean matches(@Nullable Value entity) {
                return value.equals(entity);
            }
        }
    }
}
