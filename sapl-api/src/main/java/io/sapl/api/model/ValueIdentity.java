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

import org.jspecify.annotations.Nullable;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Identity of values, stricter than their equality. Equal objects can have
 * their keys in different orders, and equal numbers can be written differently.
 * Both can be observed, for example as text. Only identical constants can
 * replace each other.
 */
@UtilityClass
public class ValueIdentity {

    /**
     * @param mine a value
     * @param yours a value
     * @return true if nothing can tell the values apart
     */
    public static boolean areIdentical(@Nullable Value mine, @Nullable Value yours) {
        if (mine == yours) {
            return true;
        }
        if (mine == null || yours == null) {
            return false;
        }
        return switch (mine) {
        case NumberValue(var number) -> yours instanceof NumberValue(var other) && number.equals(other);
        case ArrayValue array        -> yours instanceof ArrayValue other && areIdentical(array, other);
        case ObjectValue object      -> yours instanceof ObjectValue other && areIdentical(object, other);
        default                      -> mine.equals(yours);
        };
    }

    private static boolean areIdentical(ArrayValue mine, ArrayValue yours) {
        if (mine.size() != yours.size()) {
            return false;
        }
        val others = yours.iterator();
        for (val element : mine) {
            if (!areIdentical(element, others.next())) {
                return false;
            }
        }
        return true;
    }

    private static boolean areIdentical(ObjectValue mine, ObjectValue yours) {
        if (mine.size() != yours.size()) {
            return false;
        }
        val others = yours.entrySet().iterator();
        for (val entry : mine.entrySet()) {
            val other = others.next();
            if (!entry.getKey().equals(other.getKey()) || !areIdentical(entry.getValue(), other.getValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * A key for maps that tells values apart by identity.
     *
     * @param value the value
     */
    public record Key(Value value) {

        @Override
        public boolean equals(Object other) {
            return other instanceof Key(var otherValue) && areIdentical(value, otherValue);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

}
