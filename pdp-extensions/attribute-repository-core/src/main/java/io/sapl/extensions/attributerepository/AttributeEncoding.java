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
import java.util.Map;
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
 * How attribute values and addresses are written to a database as JSON.
 * <p>
 * A value is written as an object with one member, so that every value of
 * SAPL is kept and none is mistaken for another: {@code {"value": ...}} for a
 * value JSON can express, {@code {"undefined": true}} for UNDEFINED and
 * {@code {"error": "..."}} for an error with its message. An address is
 * written as {@code {"name": ..., "entity": ..., "arguments": [...]}} with the
 * entity and every argument written as a value, and the entity {@code null}
 * for an environment attribute. So a SAPL null entity and no entity differ.
 * <p>
 * The PDP id is not part of the written address. The database keeps it
 * beside.
 *
 * @since 5.0.0
 */
@UtilityClass
public class AttributeEncoding {

    static final String ERROR_MALFORMED_VALUE = "The database holds a value the attribute repository cannot read.";

    /** The member that holds the name of an address. */
    public static final String NAME = "name";

    /** The member that holds the entity of an address. */
    public static final String ENTITY = "entity";

    /** The member that holds the arguments of an address. */
    public static final String ARGUMENTS = "arguments";

    private static final String VALUE     = "value";
    private static final String UNDEFINED = "undefined";
    private static final String ERROR     = "error";

    private static final Unavailable MALFORMED = new Unavailable(Value.error(ERROR_MALFORMED_VALUE));

    /**
     * @param value a value
     * @return the value written for the database
     */
    public static ObjectValue encodeValue(Value value) {
        return switch (value) {
        case UndefinedValue ignored                             ->
            ObjectValue.builder().put(UNDEFINED, Value.TRUE).build();
        case ErrorValue(var message, var ignored, var location) ->
            ObjectValue.builder().put(ERROR, Value.of(message)).build();
        default                                                 -> ObjectValue.builder().put(VALUE, value).build();
        };
    }

    /**
     * @param written a value as written for the database
     * @return the value, or {@link Unavailable} if it is not written as
     * {@link #encodeValue(Value)} writes
     */
    public static AttributeValue decodeValue(Value written) {
        val value = decodeOrNull(written);
        return value == null ? MALFORMED : new Present(value);
    }

    /**
     * @param address an address
     * @return the address written for the database, without its PDP id
     */
    public static ObjectValue encodeAddress(AttributeAddress address) {
        val entity    = address.entity();
        val arguments = new ArrayList<Value>();
        address.arguments().forEach(argument -> arguments.add(encodeValue(argument)));
        return ObjectValue.builder().put(NAME, Value.of(address.name()))
                .put(ENTITY, entity == null ? Value.NULL : encodeValue(entity)).put(ARGUMENTS, Value.ofArray(arguments))
                .build();
    }

    /**
     * @param written an address as written for the database
     * @param pdpId the PDP id the database keeps beside it
     * @return the address, or {@code null} if it is not written as
     * {@link #encodeAddress(AttributeAddress)} writes
     */
    public static @Nullable AttributeAddress decodeAddress(Value written, String pdpId) {
        if (!(written instanceof ObjectValue object) || !(object.get(NAME) instanceof TextValue(var name))
                || !(object.get(ARGUMENTS) instanceof ArrayValue writtenArguments)) {
            return null;
        }
        val arguments = new ArrayList<Value>();
        for (val argument : writtenArguments) {
            val decoded = decodeOrNull(argument);
            if (decoded == null) {
                return null;
            }
            arguments.add(decoded);
        }
        val writtenEntity = object.get(ENTITY);
        if (writtenEntity == null || writtenEntity instanceof NullValue) {
            return addressOrNull(null, name, arguments, pdpId);
        }
        val entity = decodeOrNull(writtenEntity);
        return entity == null ? null : addressOrNull(entity, name, arguments, pdpId);
    }

    /**
     * @param value a value without UNDEFINED and errors at its top level
     * @return its JSON text
     */
    public static String toJson(Value value) {
        return ValueJsonMarshaller.toJsonStringLenient(value);
    }

    /**
     * @param json JSON text
     * @return the value, or an error if the text is not JSON
     */
    public static Value fromJson(String json) {
        return ValueJsonMarshaller.json(json);
    }

    private static @Nullable Value decodeOrNull(Value written) {
        if (!(written instanceof ObjectValue object) || object.size() != 1) {
            return null;
        }
        val entry = Map.copyOf(object).entrySet().iterator().next();
        return switch (entry.getKey()) {
        case VALUE     -> entry.getValue();
        case UNDEFINED -> BooleanValue.TRUE.equals(entry.getValue()) ? Value.UNDEFINED : null;
        case ERROR     -> entry.getValue() instanceof TextValue(var message) ? Value.error(message) : null;
        default        -> null;
        };
    }

    private static @Nullable AttributeAddress addressOrNull(@Nullable Value entity, String name,
            ArrayList<Value> arguments, String pdpId) {
        try {
            return new AttributeAddress(entity, name, arguments, pdpId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The canonical text of an address, without its PDP id: equal addresses
     * have the same text, whatever the order of the members of an object and
     * the scale of a number. Suits a key in a database that compares text.
     *
     * @param address an address
     * @return the canonical text
     */
    public static String canonicalAddress(AttributeAddress address) {
        val text = new StringBuilder();
        appendCanonical(encodeAddress(address), text);
        return text.toString();
    }

    private static void appendCanonical(Value value, StringBuilder text) {
        switch (value) {
        case ObjectValue object      -> {
            text.append('{');
            var first = true;
            for (val key : new TreeSet<>(object.keySet())) {
                if (!first) {
                    text.append(',');
                }
                first = false;
                text.append(toJson(Value.of(key))).append(':');
                appendCanonical(object.get(key), text);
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
