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

import java.math.BigDecimal;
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
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * How attribute values and addresses are written to a database, as text. A
 * database keeps the text as it is and never reads numbers in it, so that
 * every number keeps its exact value. The text has the shape and the depth of
 * the value, so every value of SAPL fits.
 * <p>
 * A value JSON can express is written as {@code v} followed by its JSON. Any
 * other value is written as {@code t} followed by its tagged JSON: arrays,
 * objects, numbers, booleans and null as in JSON, every text as a JSON string
 * that starts with {@code '}, UNDEFINED as the string {@code u} and an error as
 * a string that starts with {@code e} followed by its message. An error keeps
 * only its message.
 * <p>
 * An address is written as the JSON object
 * {@code {"arguments":[...],"entity":...,"name":"..."}} with the entity and
 * every argument in tagged JSON. An environment attribute has no member
 * {@code entity}. So a SAPL null entity and no entity differ. The text
 * of an address is canonical: members in the order of their names, numbers in
 * their shortest form, no spaces. Equal addresses have the same text, so a
 * database can compare and index it as text. The PDP id is not part of the
 * text. The database keeps it beside.
 *
 * @since 5.0.0
 */
@UtilityClass
public class AttributeEncoding {

    static final String ERROR_MALFORMED_VALUE = "The database holds a value the attribute repository cannot read.";

    private static final char PLAIN     = 'v';
    private static final char TAGGED    = 't';
    private static final char TEXT      = '\'';
    private static final char UNDEFINED = 'u';
    private static final char ERROR     = 'e';

    private static final String NAME      = "name";
    private static final String ENTITY    = "entity";
    private static final String ARGUMENTS = "arguments";

    private static final Unavailable MALFORMED = new Unavailable(Value.error(ERROR_MALFORMED_VALUE));
    private static final JsonMapper  READER    = JsonMapper
            .builder(JsonFactory.builder().streamReadConstraints(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS).build())
            .build();

    /**
     * @param value a value
     * @return its text for the database
     */
    public static String valueText(Value value) {
        if (ValueJsonMarshaller.isJsonCompatible(value)) {
            return PLAIN + ValueJsonMarshaller.toJsonString(value);
        }
        val text = new StringBuilder().append(TAGGED);
        appendTagged(value, text, false);
        return text.toString();
    }

    /**
     * @param text the text of a value as {@link #valueText(Value)} writes it
     * @return the value, or {@link Unavailable} if the text is not written so
     */
    public static AttributeValue valueFromText(String text) {
        val value = valueOrNull(text);
        return value == null ? MALFORMED : new Present(value);
    }

    /**
     * @param address an address
     * @return its canonical text for the database, without its PDP id
     */
    public static String addressText(AttributeAddress address) {
        val text  = new StringBuilder("{\"").append(ARGUMENTS).append("\":[");
        var first = true;
        for (val argument : address.arguments()) {
            if (!first) {
                text.append(',');
            }
            first = false;
            appendTagged(argument, text, true);
        }
        text.append(']');
        val entity = address.entity();
        if (entity != null) {
            text.append(",\"").append(ENTITY).append("\":");
            appendTagged(entity, text, true);
        }
        text.append(",\"").append(NAME).append("\":").append(jsonString(address.name())).append('}');
        return text.toString();
    }

    /**
     * @param text the text of an address as {@link #addressText(AttributeAddress)}
     * writes it
     * @param pdpId the PDP id the database keeps beside it
     * @return the address, or {@code null} if the text is not written so
     */
    public static @Nullable AttributeAddress addressFromText(String text, String pdpId) {
        try (val parser = READER.createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return null;
            }
            String      name      = null;
            Value       entity    = null;
            List<Value> arguments = null;
            for (var token = parser.nextToken(); token == JsonToken.PROPERTY_NAME; token = parser.nextToken()) {
                val member = parser.currentName();
                parser.nextToken();
                switch (member) {
                case NAME      -> name = parser.currentToken() == JsonToken.VALUE_STRING ? parser.getString() : null;
                case ENTITY    -> entity = read(parser, true);
                case ARGUMENTS -> arguments = readArguments(parser);
                default        -> {
                    return null;
                }
                }
            }
            if (name == null || arguments == null || arguments.contains(null) || parser.nextToken() != null) {
                return null;
            }
            return new AttributeAddress(entity, name, arguments, pdpId);
        } catch (JacksonException | IllegalArgumentException | MalformedText e) {
            return null;
        }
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

    private static @Nullable Value valueOrNull(String text) {
        if (text.isEmpty()) {
            return null;
        }
        val rest = text.substring(1);
        if (text.charAt(0) == PLAIN) {
            val value = ValueJsonMarshaller.json(rest);
            return value instanceof ErrorValue ? null : value;
        }
        if (text.charAt(0) != TAGGED) {
            return null;
        }
        try (val parser = READER.createParser(rest)) {
            parser.nextToken();
            val value = read(parser, true);
            return parser.nextToken() == null ? value : null;
        } catch (JacksonException | MalformedText e) {
            return null;
        }
    }

    private static List<Value> readArguments(JsonParser parser) {
        if (parser.currentToken() != JsonToken.START_ARRAY) {
            throw new MalformedText();
        }
        val arguments = new ArrayList<Value>();
        for (var token = parser.nextToken(); token != JsonToken.END_ARRAY; token = parser.nextToken()) {
            arguments.add(read(parser, true));
        }
        return arguments;
    }

    /** Reads the value at the current token of the parser. */
    private static Value read(JsonParser parser, boolean tagged) {
        val token = parser.currentToken();
        if (token == null) {
            throw new MalformedText();
        }
        return switch (token) {
        case START_ARRAY                          -> {
            val elements = new ArrayList<Value>();
            for (var next = parser.nextToken(); next != JsonToken.END_ARRAY; next = parser.nextToken()) {
                elements.add(read(parser, tagged));
            }
            yield Value.ofArray(elements);
        }
        case START_OBJECT                         -> {
            val members = ObjectValue.builder();
            for (var next = parser.nextToken(); next == JsonToken.PROPERTY_NAME; next = parser.nextToken()) {
                val name = parser.currentName();
                parser.nextToken();
                members.put(name, read(parser, tagged));
            }
            yield members.build();
        }
        case VALUE_STRING                         -> tagged ? untag(parser.getString()) : Value.of(parser.getString());
        case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> Value.of(new BigDecimal(parser.getString()));
        case VALUE_TRUE                           -> Value.TRUE;
        case VALUE_FALSE                          -> Value.FALSE;
        case VALUE_NULL                           -> Value.NULL;
        default                                   -> throw new MalformedText();
        };
    }

    private static Value untag(String text) {
        if (text.isEmpty()) {
            throw new MalformedText();
        }
        return switch (text.charAt(0)) {
        case TEXT      -> Value.of(text.substring(1));
        case UNDEFINED -> {
            if (text.length() != 1) {
                throw new MalformedText();
            }
            yield Value.UNDEFINED;
        }
        case ERROR     -> Value.error(text.substring(1));
        default        -> throw new MalformedText();
        };
    }

    /**
     * Writes a value as tagged JSON. Canonical text orders the members of an
     * object by name and writes numbers in their shortest form.
     */
    private static void appendTagged(Value value, StringBuilder text, boolean canonical) {
        switch (value) {
        case ObjectValue object      -> {
            text.append('{');
            var first = true;
            for (val name : canonical ? new TreeSet<>(object.keySet()) : object.keySet()) {
                if (!first) {
                    text.append(',');
                }
                first = false;
                text.append(jsonString(name)).append(':');
                appendTagged(object.get(name), text, canonical);
            }
            text.append('}');
        }
        case ArrayValue array        -> {
            text.append('[');
            for (var index = 0; index < array.size(); index++) {
                if (index > 0) {
                    text.append(',');
                }
                appendTagged(array.get(index), text, canonical);
            }
            text.append(']');
        }
        case NumberValue(var number) -> text.append(canonical ? shortest(number) : number.toString());
        case TextValue(var string)   -> text.append(jsonString(TEXT + string));
        case UndefinedValue ignored  -> text.append(jsonString(String.valueOf(UNDEFINED)));
        case ErrorValue error        -> text.append(jsonString(ERROR + String.valueOf(error.message())));
        case BooleanValue bool       -> text.append(bool.value());
        case NullValue ignored       -> text.append("null");
        default                      -> text.append(toJson(value));
        }
    }

    private static String shortest(BigDecimal number) {
        return number.signum() == 0 ? "0" : number.stripTrailingZeros().toString();
    }

    private static String jsonString(String string) {
        return toJson(Value.of(string));
    }

    /** The text is not written as this class writes it. */
    private static final class MalformedText extends RuntimeException {

        private static final long serialVersionUID = 1L;

        MalformedText() {
            super(null, null, false, false);
        }
    }
}
