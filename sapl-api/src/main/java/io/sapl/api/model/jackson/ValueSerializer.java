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
package io.sapl.api.model.jackson;

import java.math.BigDecimal;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Jackson serializer for the SAPL Value hierarchy.
 * <p>
 * Serialization rules:
 * <ul>
 * <li>NullValue serializes to JSON null</li>
 * <li>BooleanValue serializes to JSON Boolean</li>
 * <li>NumberValue serializes to JSON number</li>
 * <li>TextValue serializes to JSON string</li>
 * <li>ArrayValue serializes to JSON array</li>
 * <li>ObjectValue serializes to JSON object</li>
 * <li>UndefinedValue throws IllegalArgumentException</li>
 * <li>ErrorValue throws IllegalArgumentException (errors must not cross wire
 * boundaries)</li>
 * </ul>
 */
public class ValueSerializer extends StdSerializer<Value> {

    private static final int BITS_OF_LONG = 64;

    static final String ERROR_CANNOT_SERIALIZE           = "Cannot serialize ErrorValue to JSON: %s";
    static final String ERROR_CANNOT_SERIALIZE_UNDEFINED = "Cannot serialize UndefinedValue to JSON.";

    /**
     * Default constructor required by Jackson 3.
     */
    public ValueSerializer() {
        super(Value.class);
    }

    @Override
    public void serialize(Value value, JsonGenerator generator, SerializationContext serializers) {
        serializeValue(value, generator, 0);
    }

    private void serializeValue(Value value, JsonGenerator generator, int depth) {
        switch (value) {
        case NullValue ignored                   -> generator.writeNull();
        case BooleanValue(boolean booleanValue)  -> generator.writeBoolean(booleanValue);
        case NumberValue(BigDecimal numberValue) -> writeNumber(numberValue, generator);
        case TextValue(String textValue)         -> generator.writeString(textValue);
        case ArrayValue arrayValue               -> serializeArray(arrayValue, generator, nested(depth));
        case ObjectValue objectValue             -> serializeObject(objectValue, generator, nested(depth));
        case UndefinedValue ignored              ->
            throw new IllegalArgumentException(ERROR_CANNOT_SERIALIZE_UNDEFINED);
        case ErrorValue errorValue               ->
            throw new IllegalArgumentException(ERROR_CANNOT_SERIALIZE.formatted(errorValue.message()));
        }
    }

    // A whole number within 64 bits is written plainly. A NumberValue holds it
    // without a scale, whatever notation it came in.
    private static void writeNumber(BigDecimal number, JsonGenerator generator) {
        if (number.scale() == 0 && number.unscaledValue().bitLength() < BITS_OF_LONG) {
            generator.writeNumber(number.longValue());
        } else {
            generator.writeNumber(number);
        }
    }

    // Nothing is written that the deserializer refuses. Only arrays and objects
    // are levels of nesting.
    private static int nested(int depth) {
        if (depth >= ValueJsonMarshaller.MAX_DEPTH) {
            throw new IllegalArgumentException(
                    ValueDeserializer.ERROR_NESTED_TOO_DEEPLY.formatted(ValueJsonMarshaller.MAX_DEPTH));
        }
        return depth + 1;
    }

    private void serializeArray(ArrayValue array, JsonGenerator generator, int depth) {
        generator.writeStartArray();
        for (val element : array) {
            serializeValue(element, generator, depth);
        }
        generator.writeEndArray();
    }

    private void serializeObject(ObjectValue object, JsonGenerator generator, int depth) {
        generator.writeStartObject();
        for (val entry : object.entrySet()) {
            generator.writeName(entry.getKey());
            serializeValue(entry.getValue(), generator, depth);
        }
        generator.writeEndObject();
    }
}
