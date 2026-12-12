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
package io.sapl.compiler.operators;

import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.function.BiPredicate;

/**
 * Key membership operations for the {@code has} operator.
 * <p>
 * Left-hand side is permissive: non-object types return {@code false}.
 * Right-hand side is strict: non-string (for ONE) or non-array-of-strings
 * (for ANY/ALL) produces an error.
 */
@UtilityClass
public class HasOperators {

    static final String ERROR_HAS_KEYS_MUST_BE_ARRAY        = "Operator has any/all: keys must be an array, but got: %s.";
    static final String ERROR_HAS_KEYS_MUST_BE_STRING_ARRAY = "Operator has any/all: array elements must be strings, but got: %s at index %d.";
    static final String ERROR_HAS_KEY_MUST_BE_STRING        = "Operator has: key must be a string, but got: %s.";

    /**
     * {@code obj has "key"} checks if a single key exists in the object.
     */
    public static Value hasOne(Value base, Value key, SourceLocation location) {
        if (key instanceof UndefinedValue || base instanceof UndefinedValue) {
            return Value.FALSE;
        }
        if (!(key instanceof TextValue(var k))) {
            return Value.errorAt(location, ERROR_HAS_KEY_MUST_BE_STRING, ValueKindNames.of(key));
        }
        if (!(base instanceof ObjectValue obj)) {
            return Value.FALSE;
        }
        return obj.containsKey(k) ? Value.TRUE : Value.FALSE;
    }

    /**
     * {@code obj has any ["a", "b"]} checks if at least one key exists.
     */
    public static Value hasAny(Value base, Value keys, SourceLocation location) {
        return onObjectAndKeys(base, keys, location, HasOperators::hasAnyKey);
    }

    /**
     * {@code obj has all ["a", "b"]} checks if all keys exist.
     */
    public static Value hasAll(Value base, Value keys, SourceLocation location) {
        return onObjectAndKeys(base, keys, location, HasOperators::hasAllKeys);
    }

    // Asks an object for keys. Without an object and keys to ask it for, the
    // result is decided: an error for keys that are no array of strings, whatever
    // the base is, and otherwise false.
    private static Value onObjectAndKeys(Value base, Value keys, SourceLocation location,
            BiPredicate<ObjectValue, ArrayValue> question) {
        if (keys instanceof UndefinedValue || base instanceof UndefinedValue) {
            return Value.FALSE;
        }
        if (!(keys instanceof ArrayValue arr)) {
            return Value.errorAt(location, ERROR_HAS_KEYS_MUST_BE_ARRAY, ValueKindNames.of(keys));
        }
        val elementError = validateStringElements(arr, location);
        if (elementError != null) {
            return elementError;
        }
        if (!(base instanceof ObjectValue obj)) {
            return Value.FALSE;
        }
        return question.test(obj, arr) ? Value.TRUE : Value.FALSE;
    }

    private static boolean hasAnyKey(ObjectValue object, ArrayValue keys) {
        for (val key : keys) {
            if (hasKey(object, key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAllKeys(ObjectValue object, ArrayValue keys) {
        for (val key : keys) {
            if (!hasKey(object, key)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasKey(ObjectValue object, Value key) {
        return key instanceof TextValue(var text) && object.containsKey(text);
    }

    /**
     * Validates that every element of the key array is a string. The check is
     * unconditional, independent of the base type, so a malformed key array is
     * always reported as an error rather than masked by a permissive base.
     *
     * @return an error {@link Value} for the first non-string element, or
     * {@code null} if all elements are strings.
     */
    private static Value validateStringElements(ArrayValue arr, SourceLocation location) {
        for (int i = 0; i < arr.size(); i++) {
            if (!(arr.get(i) instanceof TextValue)) {
                return Value.errorAt(location, ERROR_HAS_KEYS_MUST_BE_STRING_ARRAY, ValueKindNames.of(arr.get(i)), i);
            }
        }
        return null;
    }

}
