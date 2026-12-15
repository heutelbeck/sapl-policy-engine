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

import static io.sapl.schema.KeywordValues.isInteger;
import static io.sapl.schema.SchemaProblem.INVALID_TYPE;
import static io.sapl.schema.SchemaProblem.OVERLAPPING_KINDS;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * What the type keyword of a schema node names.
 *
 * @param kindBits the kinds the keyword names as the bits of
 * {@link Kind#bit()}, or zero if the node has no type keyword. A type keyword
 * names at least one kind.
 * @param integersOnly whether the keyword names integer, so a number must
 * have no fractional part
 */
record DeclaredType(int kindBits, boolean integersOnly) {
    private static final String INTEGER = "integer";

    private static final Map<String, Kind> KIND_OF_NAME = Map.of("string", Kind.STRING, "boolean", Kind.BOOLEAN, "null",
            Kind.NULL, "object", Kind.OBJECT, "array", Kind.ARRAY, "number", Kind.NUMBER, INTEGER, Kind.NUMBER);

    /**
     * Reads a type keyword.
     *
     * @param type the value of the keyword, or null if the node has none
     * @param pointer the pointer of the keyword
     * @return the declared type
     */
    static DeclaredType read(@Nullable Value type, Pointer pointer) {
        val kinds        = EnumSet.noneOf(Kind.class);
        var integersOnly = false;
        if (type instanceof ArrayValue names) {
            if (names.isEmpty()) {
                throw pointer.problem(INVALID_TYPE);
            }
            for (var index = 0; index < names.size(); index++) {
                integersOnly |= INTEGER.equals(addKind(kinds, names.get(index), pointer.at(index)));
            }
        } else if (type != null) {
            integersOnly = INTEGER.equals(addKind(kinds, type, pointer));
        }
        return new DeclaredType(Kind.bitsOf(kinds), integersOnly);
    }

    /** @return the kinds the keyword names, or none if the node has no type keyword */
    Set<Kind> kinds() {
        return Kind.ofBits(kindBits);
    }

    /**
     * @return whether the keyword names the kind of the value and, for
     * integer, the number has no fractional part. Never true for a node
     * without a type keyword.
     */
    boolean matchesDeclaredType(Kind kind, Value value) {
        return (kindBits & kind.bit()) != 0
                && !(integersOnly && value instanceof NumberValue(var number) && !isInteger(number));
    }

    /** @return the type name that was added */
    private static String addKind(Set<Kind> kinds, Value typeName, Pointer pointer) {
        if (!(typeName instanceof TextValue(String name)) || !KIND_OF_NAME.containsKey(name)) {
            throw pointer.problem(INVALID_TYPE);
        }
        if (!kinds.add(KIND_OF_NAME.get(name))) {
            throw pointer.problem(OVERLAPPING_KINDS);
        }
        return name;
    }
}
