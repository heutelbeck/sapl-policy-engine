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
package io.sapl.api.shared;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * The names of the kinds of values as messages to policy authors show them,
 * such as "a number" or "a text". A message names what a policy author
 * wrote, not the class that holds it.
 */
@UtilityClass
public class ValueKindNames {

    static final String ANY       = "a value";
    static final String ARRAY     = "an array";
    static final String BOOLEAN   = "a Boolean";
    static final String ERROR     = "an error";
    static final String NULL      = "null";
    static final String NUMBER    = "a number";
    static final String OBJECT    = "an object";
    static final String TEXT      = "a text";
    static final String UNDEFINED = "undefined";

    /**
     * @param value a value
     * @return the name of its kind
     */
    public static @NonNull String of(@NonNull Value value) {
        return of(value.getClass());
    }

    /**
     * @param value a value
     * @return what a message shows of the value: the name of its kind for an
     * array or an object, which can be large, and the value as text otherwise
     */
    public static @NonNull String inMessage(@NonNull Value value) {
        if (value instanceof ArrayValue || value instanceof ObjectValue) {
            return of(value);
        }
        return value.toString();
    }

    /**
     * @param type a type of values, as a parameter declares it
     * @return the name of the kind of values of this type, or "a value" for
     * a type that takes every value
     */
    public static @NonNull String of(@NonNull Class<?> type) {
        if (UndefinedValue.class.isAssignableFrom(type)) {
            return UNDEFINED;
        } else if (ErrorValue.class.isAssignableFrom(type)) {
            return ERROR;
        } else if (NullValue.class.isAssignableFrom(type)) {
            return NULL;
        } else if (BooleanValue.class.isAssignableFrom(type)) {
            return BOOLEAN;
        } else if (NumberValue.class.isAssignableFrom(type)) {
            return NUMBER;
        } else if (TextValue.class.isAssignableFrom(type)) {
            return TEXT;
        } else if (ArrayValue.class.isAssignableFrom(type)) {
            return ARRAY;
        } else if (ObjectValue.class.isAssignableFrom(type)) {
            return OBJECT;
        }
        return ANY;
    }

}
