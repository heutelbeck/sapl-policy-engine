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

import java.util.ArrayList;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;

/**
 * Jackson deserializer for the SAPL Value hierarchy.
 * <p>
 * Deserialization mapping:
 * <ul>
 * <li>JSON null maps to Value.NULL</li>
 * <li>JSON boolean maps to BooleanValue</li>
 * <li>JSON number maps to NumberValue</li>
 * <li>JSON string maps to TextValue</li>
 * <li>JSON array maps to ArrayValue</li>
 * <li>JSON object maps to ObjectValue</li>
 * </ul>
 * <p>
 * Note: UndefinedValue and ErrorValue cannot be deserialized from JSON as they
 * have no JSON representation.
 */
public class ValueDeserializer extends StdDeserializer<Value> {

    static final String ERROR_NESTED_TOO_DEEPLY        = "Arrays and objects are nested more than %d deep.";
    static final String ERROR_NUMBER_NOT_REPRESENTABLE = "A number has no representation in the value model.";
    static final String ERROR_UNEXPECTED_TOKEN         = "Unexpected JSON token: %s.";
    static final String ERROR_UNPAIRED_SURROGATE       = "A JSON text holds a surrogate without its pair.";

    /**
     * Default constructor required by Jackson 3.
     */
    public ValueDeserializer() {
        super(Value.class);
    }

    @Override
    public Value deserialize(JsonParser parser, DeserializationContext context) {
        return deserializeValue(parser, context, 0);
    }

    @Override
    public Value getNullValue(DeserializationContext context) {
        return Value.NULL;
    }

    private Value deserializeValue(JsonParser parser, DeserializationContext context, int depth) {
        val token = parser.currentToken();
        return switch (token) {
        case VALUE_NULL                           -> Value.NULL;
        case VALUE_TRUE                           -> Value.TRUE;
        case VALUE_FALSE                          -> Value.FALSE;
        case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> numberOf(parser.getString(), context);
        case VALUE_STRING                         -> Value.of(wellFormed(parser.getString(), context));
        case START_ARRAY                          -> deserializeArray(parser, context, nested(depth, context));
        case START_OBJECT                         -> deserializeObject(parser, context, nested(depth, context));
        default                                   ->
            context.reportInputMismatch(Value.class, ERROR_UNEXPECTED_TOKEN.formatted(token));
        };
    }

    private static Value numberOf(String literal, DeserializationContext context) {
        val number = NumberValueLimits.parseBoundedNumber(literal);
        if (number instanceof ErrorValue) {
            return context.reportInputMismatch(Value.class, ERROR_NUMBER_NOT_REPRESENTABLE);
        }
        return number;
    }

    private static int nested(int depth, DeserializationContext context) {
        if (depth >= ValueJsonMarshaller.MAX_DEPTH) {
            return context.reportInputMismatch(Value.class,
                    ERROR_NESTED_TOO_DEEPLY.formatted(ValueJsonMarshaller.MAX_DEPTH));
        }
        return depth + 1;
    }

    private Value deserializeArray(JsonParser parser, DeserializationContext context, int depth) {
        val elements = new ArrayList<Value>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            elements.add(deserializeValue(parser, context, depth));
        }
        return Value.ofArray(elements);
    }

    private Value deserializeObject(JsonParser parser, DeserializationContext context, int depth) {
        val names   = new MemberNames();
        val builder = ObjectValue.builder();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            val fieldName = wellFormed(names.next(parser, context, Value.class), context);
            parser.nextToken();
            builder.put(fieldName, deserializeValue(parser, context, depth));
        }
        return builder.build();
    }

    // A surrogate without its pair is no character and cannot be written as UTF-8.
    private static String wellFormed(String text, DeserializationContext context) {
        for (var i = 0; i < text.length(); i++) {
            if (Character.isSurrogate(text.charAt(i))) {
                if (text.codePoints().anyMatch(ValueDeserializer::isSurrogate)) {
                    return context.reportInputMismatch(Value.class, ERROR_UNPAIRED_SURROGATE);
                }
                return text;
            }
        }
        return text;
    }

    private static boolean isSurrogate(int codePoint) {
        return codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }
}
