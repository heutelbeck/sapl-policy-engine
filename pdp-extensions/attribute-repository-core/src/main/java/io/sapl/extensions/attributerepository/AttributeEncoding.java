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
package io.sapl.extensions.attributerepository;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.jspecify.annotations.Nullable;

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
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * How attribute values and addresses are written to a database, as JSON text.
 * A database keeps the text as it is and never reads numbers in it, so that
 * every number keeps its exact value.
 * <p>
 * A value is written as an object with one member, so that every value of
 * SAPL is kept and none is mistaken for another: {@code {"value": ...}} for a
 * value JSON can express, {@code {"undefined": true}} for UNDEFINED,
 * {@code {"error": "..."}} for an error with its message, and
 * {@code {"array": [...]}} or {@code {"object": {...}}} with every element
 * written as a value for an array or object that holds UNDEFINED or an error.
 * An error keeps only its message.
 * <p>
 * An address is written as {@code {"arguments": [...], "entity": ..., "name": ...}}
 * with the entity and every argument written as a value, and the entity
 * {@code null} for an environment attribute. So a SAPL null entity and no
 * entity differ. The text of an address is canonical: members in the order of
 * their names, numbers in their shortest form. Equal addresses have the same
 * text, so a database can compare and index it as text. The PDP id is not part
 * of the text. The database keeps it beside.
 *
 * @since 5.0.0
 */
@UtilityClass
public class AttributeEncoding {

    static final String ERROR_MALFORMED_VALUE = "The database holds a value the attribute repository cannot read.";

    private static final String NAME      = "name";
    private static final String ENTITY    = "entity";
    private static final String ARGUMENTS = "arguments";
    private static final String VALUE     = "value";
    private static final String UNDEFINED = "undefined";
    private static final String ERROR     = "error";
    private static final String ARRAY     = "array";
    private static final String OBJECT    = "object";

    private static final Unavailable MALFORMED = new Unavailable(Value.error(ERROR_MALFORMED_VALUE));

    /**
     * @param value a value
     * @return its text for the database
     */
    public static String valueText(Value value) {
        return toJson(encode(value));
    }

    /**
     * @param text the text of a value as {@link #valueText(Value)} writes it
     * @return the value, or {@link Unavailable} if the text is not written so
     */
    public static AttributeValue valueFromText(String text) {
        val value = decode(fromJson(text));
        return value == null ? MALFORMED : new Present(value);
    }

    /**
     * @param address an address
     * @return its canonical text for the database, without its PDP id
     */
    public static String addressText(AttributeAddress address) {
        val entity    = address.entity();
        val arguments = new ArrayList<Value>();
        address.arguments().forEach(argument -> arguments.add(encode(argument)));
        val written = ObjectValue.builder().put(NAME, Value.of(address.name()))
                .put(ENTITY, entity == null ? Value.NULL : encode(entity)).put(ARGUMENTS, Value.ofArray(arguments))
                .build();
        val text    = new StringBuilder();
        appendCanonical(written, text);
        return text.toString();
    }

    /**
     * @param text the text of an address as {@link #addressText(AttributeAddress)}
     * writes it
     * @param pdpId the PDP id the database keeps beside it
     * @return the address, or {@code null} if the text is not written so
     */
    public static @Nullable AttributeAddress addressFromText(String text, String pdpId) {
        if (!(fromJson(text) instanceof ObjectValue object) || !(object.get(NAME) instanceof TextValue(var name))
                || !(object.get(ARGUMENTS) instanceof ArrayValue writtenArguments)) {
            return null;
        }
        val arguments = new ArrayList<Value>();
        for (val argument : writtenArguments) {
            val decoded = decode(argument);
            if (decoded == null) {
                return null;
            }
            arguments.add(decoded);
        }
        val writtenEntity = object.get(ENTITY);
        if (writtenEntity == null || writtenEntity instanceof NullValue) {
            return addressOrNull(null, name, arguments, pdpId);
        }
        val entity = decode(writtenEntity);
        return entity == null ? null : addressOrNull(entity, name, arguments, pdpId);
    }

    /**
     * @param value a value that JSON can express
     * @return its JSON text
     */
    static String toJson(Value value) {
        return ValueJsonMarshaller.toJsonString(value);
    }

    /**
     * @param json JSON text
     * @return the value, or an error if the text is not JSON
     */
    static Value fromJson(String json) {
        return ValueJsonMarshaller.json(json);
    }

    private static ObjectValue encode(Value value) {
        return switch (value) {
        case UndefinedValue ignored                                                -> tagged(UNDEFINED, Value.TRUE);
        case ErrorValue error                                                      ->
            tagged(ERROR, Value.of(error.message() == null ? "" : error.message()));
        case ArrayValue array when !ValueJsonMarshaller.isJsonCompatible(array)    -> {
            val elements = new ArrayList<Value>();
            array.forEach(element -> elements.add(encode(element)));
            yield tagged(ARRAY, Value.ofArray(elements));
        }
        case ObjectValue object when !ValueJsonMarshaller.isJsonCompatible(object) -> {
            val members = ObjectValue.builder();
            object.forEach((name, member) -> members.put(name, encode(member)));
            yield tagged(OBJECT, members.build());
        }
        default                                                                    -> tagged(VALUE, value);
        };
    }

    private static ObjectValue tagged(String tag, Value value) {
        return ObjectValue.builder().put(tag, value).build();
    }

    private static @Nullable Value decode(Value written) {
        if (!(written instanceof ObjectValue object) || object.size() != 1) {
            return null;
        }
        val tag   = object.keySet().iterator().next();
        val inner = object.get(tag);
        return switch (tag) {
        case VALUE     -> inner;
        case UNDEFINED -> BooleanValue.TRUE.equals(inner) ? Value.UNDEFINED : null;
        case ERROR     -> inner instanceof TextValue(var message) ? Value.error(message) : null;
        case ARRAY     -> inner instanceof ArrayValue elements ? decodeArray(elements) : null;
        case OBJECT    -> inner instanceof ObjectValue members ? decodeObject(members) : null;
        default        -> null;
        };
    }

    private static @Nullable Value decodeArray(ArrayValue elements) {
        val decoded = new ArrayList<Value>();
        for (val element : elements) {
            val value = decode(element);
            if (value == null) {
                return null;
            }
            decoded.add(value);
        }
        return Value.ofArray(decoded);
    }

    private static @Nullable Value decodeObject(ObjectValue members) {
        val decoded = ObjectValue.builder();
        for (val name : members.keySet()) {
            val value = decode(members.get(name));
            if (value == null) {
                return null;
            }
            decoded.put(name, value);
        }
        return decoded.build();
    }

    private static @Nullable AttributeAddress addressOrNull(@Nullable Value entity, String name, List<Value> arguments,
            String pdpId) {
        try {
            return new AttributeAddress(entity, name, arguments, pdpId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void appendCanonical(Value value, StringBuilder text) {
        switch (value) {
        case ObjectValue object      -> {
            text.append('{');
            var first = true;
            for (val name : new TreeSet<>(object.keySet())) {
                if (!first) {
                    text.append(',');
                }
                first = false;
                text.append(toJson(Value.of(name))).append(':');
                appendCanonical(object.get(name), text);
            }
            text.append('}');
        }
        case ArrayValue array        -> {
            text.append('[');
            for (var index = 0; index < array.size(); index++) {
                if (index > 0) {
                    text.append(',');
                }
                appendCanonical(array.get(index), text);
            }
            text.append(']');
        }
        case NumberValue(var number) ->
            text.append(number.signum() == 0 ? "0" : number.stripTrailingZeros().toString());
        default                      -> text.append(toJson(value));
        }
    }
}
