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

import static io.sapl.schema.SchemaProblem.EMPTY_SCHEMA_ARRAY;
import static io.sapl.schema.SchemaProblem.EXPECTED_ARRAY;
import static io.sapl.schema.SchemaProblem.EXPECTED_BOOLEAN;
import static io.sapl.schema.SchemaProblem.EXPECTED_NUMBER;
import static io.sapl.schema.SchemaProblem.EXPECTED_OBJECT;
import static io.sapl.schema.SchemaProblem.EXPECTED_STRING;

import java.math.BigDecimal;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/** Reads the value of a keyword as the kind of value the keyword needs. */
@UtilityClass
class KeywordValues {
    static ArrayValue requireArray(Value value, Pointer pointer) {
        if (value instanceof ArrayValue elements) {
            return elements;
        }
        throw pointer.problem(EXPECTED_ARRAY);
    }

    static ArrayValue requireNonEmptyArray(Value value, Pointer pointer) {
        val elements = requireArray(value, pointer);
        if (elements.isEmpty()) {
            throw pointer.problem(EMPTY_SCHEMA_ARRAY);
        }
        return elements;
    }

    static ObjectValue requireObject(Value value, Pointer pointer) {
        if (value instanceof ObjectValue fields) {
            return fields;
        }
        throw pointer.problem(EXPECTED_OBJECT);
    }

    static String requireString(Value value, Pointer pointer) {
        if (value instanceof TextValue(String text)) {
            return text;
        }
        throw pointer.problem(EXPECTED_STRING);
    }

    static BigDecimal requireNumber(Value value, Pointer pointer) {
        if (value instanceof NumberValue(var number)) {
            return number;
        }
        throw pointer.problem(EXPECTED_NUMBER);
    }

    static void requireBoolean(Value value, Pointer pointer) {
        if (!(value instanceof BooleanValue)) {
            throw pointer.problem(EXPECTED_BOOLEAN);
        }
    }

    static boolean isInteger(BigDecimal number) {
        return number.scale() <= 0 || number.stripTrailingZeros().scale() <= 0;
    }
}
