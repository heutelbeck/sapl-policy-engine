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

import java.util.EnumSet;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * The kinds of JSON value. The type name {@code integer} is not a kind. It
 * narrows which values of the kind {@link #NUMBER} a schema allows.
 */
public enum Kind {
    /** Ordered sequence. */
    ARRAY,
    /** True or false. */
    BOOLEAN,
    /** JSON null. */
    NULL,
    /** Decimal number, including integers. */
    NUMBER,
    /** Named fields. */
    OBJECT,
    /** Unicode string. */
    STRING;

    /** The bits of all kinds. */
    static final int ALL_BITS = (1 << values().length) - 1;

    /** @return the bit that stands for this kind in a set of kinds held as a number */
    int bit() {
        return 1 << ordinal();
    }

    /** @return the kinds as the bits of {@link #bit()} */
    static int bitsOf(Set<Kind> kinds) {
        var bits = 0;
        for (val kind : kinds) {
            bits |= kind.bit();
        }
        return bits;
    }

    /** @return the kinds whose bits are set */
    static Set<Kind> ofBits(int bits) {
        val kinds = EnumSet.noneOf(Kind.class);
        for (val kind : values()) {
            if ((bits & kind.bit()) != 0) {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    /**
     * Tells the kind of a value.
     *
     * @param value a SAPL value or Java null
     * @return the kind, or null for a non-JSON value: Java null, an undefined
     * value or an error. JSON null is a {@code NullValue} and has the kind
     * {@link #NULL}.
     */
    static @Nullable Kind of(@Nullable Value value) {
        return switch (value) {
        case ArrayValue ignored   -> ARRAY;
        case BooleanValue ignored -> BOOLEAN;
        case NullValue ignored    -> NULL;
        case NumberValue ignored  -> NUMBER;
        case ObjectValue ignored  -> OBJECT;
        case TextValue ignored    -> STRING;
        case null, default        -> null;
        };
    }
}
