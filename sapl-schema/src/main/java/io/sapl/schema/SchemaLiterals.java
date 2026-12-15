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

import static java.lang.Math.max;
import static java.util.Collections.unmodifiableMap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * The literals of a schema: the values of const and enum. Equal literals share
 * one identifier, so a value is compared with a literal by comparing two
 * numbers.
 * <p>
 * Identifiers are given bottom up. The key of an array or object holds only
 * the identifiers of its elements or fields, so equality and hashing never
 * call the collection methods of nested values.
 */
final class SchemaLiterals {
    /** The identifier of a value that is no literal of the schema. The identifiers of literals are never negative. */
    static final int NO_LITERAL = -1;

    private static final int NOT_COMPARABLE = -2;

    // The value limit of the schema bounds its literals already.
    private static final int UNLIMITED_LEVELS = Integer.MAX_VALUE;

    private final Map<Object, Integer> identifiers;

    private SchemaLiterals(Map<Object, Integer> identifiers) {
        this.identifiers = identifiers;
    }

    /**
     * @return whether a lookup gave no identifier, because the value holds a
     * non-JSON value or exceeds the depth limit. A caller treats that as no
     * violation of its own. The validator reports the exact place when it
     * visits the parts of the value.
     */
    static boolean isNotComparable(int literalId) {
        return literalId == NOT_COMPARABLE;
    }

    Lookup lookup() {
        return new Lookup(identifiers);
    }

    /** Collects the literals while a schema is read. */
    static final class Builder extends IdentifierWalk {
        private final Map<Object, Integer> identifiers = new HashMap<>();

        /** @return the identifier of the literal. An equal literal that was interned before has the same one. */
        int internLiteral(Value literal) {
            return identifierOf(literal, UNLIMITED_LEVELS);
        }

        SchemaLiterals build() {
            return new SchemaLiterals(unmodifiableMap(new HashMap<>(identifiers)));
        }

        @Override
        int identifierOfKey(Object key) {
            return identifiers.computeIfAbsent(key, ignored -> identifiers.size());
        }
    }

    /** Finds the literals that the parts of one value equal. A lookup serves one walk over one value. */
    static final class Lookup extends IdentifierWalk {
        private final Map<Object, Integer> identifiers;

        private Lookup(Map<Object, Integer> identifiers) {
            this.identifiers = identifiers;
        }

        /**
         * @param remainingLevels how many levels of elements or fields the
         * value may hold below itself
         * @return the identifier of the literal that the value equals,
         * NO_LITERAL if it equals none, or a marker that
         * {@link SchemaLiterals#isNotComparable} recognizes
         */
        int findLiteralId(Value value, int remainingLevels) {
            return identifierOf(value, remainingLevels);
        }

        @Override
        int identifierOfKey(Object key) {
            return identifiers.getOrDefault(key, NO_LITERAL);
        }
    }

    /**
     * Gives a value its identifier after it gave one to each of its parts.
     * The builder and the lookup differ only in the identifier of a key that
     * no literal of the schema has: the builder makes a new one, the lookup
     * answers NO_LITERAL.
     * <p>
     * A walk remembers the arrays and objects it identified, because a value
     * can hold the same array or object in several places.
     */
    private abstract static sealed class IdentifierWalk {
        private @Nullable Map<Value, Identified> identifiedParts;
        // The arrays and objects that could not be compared, with the most levels they had left. With no more levels
        // they cannot be compared again, so a value that many literals are compared with is walked once.
        private @Nullable Map<Value, Integer> mostLevelsNotComparable;

        /**
         * @param id the identifier of the part
         * @param levelsBelow how many levels of elements or fields the part
         * holds below itself
         */
        private record Identified(int id, int levelsBelow) {}

        /**
         * A part of the value on the stack of the walk. An array or object is
         * visited twice: first to put its elements or fields on the stack, and
         * again to get its own identifier once they have theirs.
         */
        private record PartVisit(Value part, int remainingLevels, boolean partsAreIdentified) {
            static PartVisit entering(Value part, int remainingLevels) {
                return new PartVisit(part, remainingLevels, false);
            }

            PartVisit afterItsParts() {
                return new PartVisit(part, remainingLevels, true);
            }
        }

        /** @return the identifier of a scalar, or of the identifiers of the parts of an array or object */
        abstract int identifierOfKey(Object key);

        final int identifierOf(Value value, int remainingLevels) {
            if (remainingLevels < 0 || Kind.of(value) == null) {
                return NOT_COMPARABLE;
            }
            if (isScalar(value)) {
                return identifierOfKey(value);
            }
            if (identifiedParts == null) {
                identifiedParts = new IdentityHashMap<>();
            }
            val failedLevels = mostLevelsNotComparable == null ? null : mostLevelsNotComparable.get(value);
            if (failedLevels != null && failedLevels >= remainingLevels) {
                return NOT_COMPARABLE;
            }
            val unvisited = new ArrayDeque<PartVisit>();
            unvisited.push(PartVisit.entering(value, remainingLevels));
            while (!unvisited.isEmpty()) {
                val visit = unvisited.pop();
                val part  = visit.part();
                if (visit.remainingLevels() < 0 || Kind.of(part) == null) {
                    rememberNotComparable(value, remainingLevels);
                    return NOT_COMPARABLE;
                }
                val known = identifiedParts.get(part);
                if (known != null) {
                    // The part was identified at a place that may have had more levels left than this one.
                    if (known.levelsBelow() > visit.remainingLevels()) {
                        rememberNotComparable(value, remainingLevels);
                        return NOT_COMPARABLE;
                    }
                } else if (visit.partsAreIdentified() || isScalar(part)) {
                    identifiedParts.put(part, identify(part));
                } else {
                    unvisited.push(visit.afterItsParts());
                    if (!pushParts(part, visit.remainingLevels() - 1, unvisited)) {
                        rememberNotComparable(value, remainingLevels);
                        return NOT_COMPARABLE;
                    }
                }
            }
            return identifiedParts.get(value).id();
        }

        private void rememberNotComparable(Value value, int remainingLevels) {
            if (mostLevelsNotComparable == null) {
                mostLevelsNotComparable = new IdentityHashMap<>();
            }
            mostLevelsNotComparable.merge(value, remainingLevels, Math::max);
        }

        private static boolean isScalar(Value value) {
            return !(value instanceof ArrayValue || value instanceof ObjectValue);
        }

        /** @return false if the value cannot be compared: it is too deep or an object with a null name */
        private static boolean pushParts(Value value, int remainingLevels, ArrayDeque<PartVisit> unvisited) {
            if (remainingLevels < 0) {
                // A part without a level left is too deep, so nothing is pushed for a wide value.
                return value instanceof ArrayValue array ? array.isEmpty() : ((ObjectValue) value).isEmpty();
            }
            if (value instanceof ArrayValue array) {
                for (val element : array) {
                    unvisited.push(PartVisit.entering(element, remainingLevels));
                }
                return true;
            }
            for (val field : ((ObjectValue) value).entrySet()) {
                if (field.getKey() == null) {
                    return false;
                }
                unvisited.push(PartVisit.entering(field.getValue(), remainingLevels));
            }
            return true;
        }

        // The parts of an array or object were identified before it.
        private Identified identify(Value part) {
            return switch (part) {
            case ArrayValue array   -> {
                val elementIds  = new ArrayList<Integer>(array.size());
                var levelsBelow = 0;
                for (val element : array) {
                    val identified = identifiedParts.get(element);
                    elementIds.add(identified.id());
                    levelsBelow = max(levelsBelow, identified.levelsBelow() + 1);
                }
                yield new Identified(identifierOfKey(elementIds), levelsBelow);
            }
            case ObjectValue object -> {
                val fieldIds    = new HashMap<String, Integer>();
                var levelsBelow = 0;
                for (val field : object.entrySet()) {
                    val identified = identifiedParts.get(field.getValue());
                    fieldIds.put(field.getKey(), identified.id());
                    levelsBelow = max(levelsBelow, identified.levelsBelow() + 1);
                }
                yield new Identified(identifierOfKey(fieldIds), levelsBelow);
            }
            default                 -> new Identified(identifierOfKey(part), 0);
            };
        }
    }
}
