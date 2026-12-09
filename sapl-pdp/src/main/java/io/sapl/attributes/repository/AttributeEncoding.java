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
package io.sapl.attributes.repository;

import java.io.Serial;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jspecify.annotations.Nullable;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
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
 * that starts with {@code '} and UNDEFINED as the string {@code u}. An error
 * is no attribute value and never reaches the database. Strings escape control characters and a surrogate without its
 * partner. The
 * name of a member writes {@code ~} as {@code ~~} and a surrogate without its
 * partner as {@code ~} followed by its four hex digits.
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

    private static final char PLAIN              = 'v';
    private static final char TAGGED             = 't';
    private static final char TEXT               = '\'';
    private static final char UNDEFINED          = 'u';
    private static final char NAME_ESCAPE        = '~';
    private static final int  NAME_ESCAPE_GROWTH = 5;

    /** The most bytes in UTF-8 one character of a text takes. */
    private static final int MOST_BYTES_PER_CHARACTER = 3;

    private static final String NAME      = "name";
    private static final String ENTITY    = "entity";
    private static final String ARGUMENTS = "arguments";

    /** A value the database holds in a form this class never writes. */
    public static final Unavailable MALFORMED     = new Unavailable(Value.error(ERROR_MALFORMED_VALUE));
    private static final JsonMapper READER        = JsonMapper
            .builder(JsonFactory.builder().streamReadConstraints(storedTextConstraints()).build()).build();
    private static final JsonMapper RECORD_READER = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(storedTextConstraints().rebuild().maxStringLength(Integer.MAX_VALUE).build())
            .build()).build();

    /**
     * @param value a value
     * @return its text for the database
     */
    public static String valueText(Value value) {
        val tagged = !ValueJsonMarshaller.isJsonCompatible(value);
        val text   = new StringBuilder().append(tagged ? TAGGED : PLAIN);
        append(value, text, tagged, false);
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
            append(argument, text, true, true);
        }
        text.append(']');
        val entity = address.entity();
        if (entity != null) {
            text.append(",\"").append(ENTITY).append("\":");
            append(entity, text, true, true);
        }
        text.append(",\"").append(NAME).append("\":");
        appendString(address.name(), text);
        text.append('}');
        return text.toString();
    }

    /**
     * @param part the entity or an argument of an address
     * @return its canonical text, as the text of an address holds it, so that
     * equal values have the same text
     */
    public static String partText(Value part) {
        val text = new StringBuilder();
        append(part, text, true, true);
        return text.toString();
    }

    /**
     * @param text the text of an address as {@link #addressText(AttributeAddress)}
     * writes it
     * @return the address, or {@code null} if the text is not written so
     */
    public static @Nullable AttributeAddress addressFromText(String text) {
        try (val parser = READER.createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return null;
            }
            String      name      = null;
            Value       entity    = null;
            List<Value> arguments = null;
            val         members   = new HashSet<String>();
            for (var token = parser.nextToken(); token == JsonToken.PROPERTY_NAME; token = parser.nextToken()) {
                val member = parser.currentName();
                if (!members.add(member)) {
                    return null;
                }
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
            return new AttributeAddress(entity, name, arguments);
        } catch (JacksonException | IllegalArgumentException | MalformedText e) {
            return null;
        }
    }

    /**
     * Tells whether a text has at most so many bytes in UTF-8. A character
     * takes one to three bytes, a pair of surrogates four, so a text that fits
     * or does not fit in any case is not encoded.
     *
     * @param text a text
     * @param maxBytes the most bytes of the text
     * @return whether the text has at most so many bytes in UTF-8
     */
    public static boolean fitsIn(String text, long maxBytes) {
        if (text.length() > maxBytes) {
            return false;
        }
        if ((long) text.length() * MOST_BYTES_PER_CHARACTER <= maxBytes) {
            return true;
        }
        return text.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }

    /**
     * @param value a value that JSON can express
     * @return its JSON text
     */
    public static String toJson(Value value) {
        return ValueJsonMarshaller.toJsonString(value);
    }

    /**
     * Reads the JSON text of a record. Its strings hold whole values as text,
     * so a string may be as long as the text of any value.
     *
     * @param json JSON text
     * @return the value, or {@code null} if the text is not JSON or repeats a
     * member
     */
    public static @Nullable Value fromJson(String json) {
        try (val parser = RECORD_READER.createParser(json)) {
            parser.nextToken();
            val value = read(parser, false);
            return parser.nextToken() == null ? value : null;
        } catch (JacksonException | MalformedText e) {
            return null;
        }
    }

    private static @Nullable Value valueOrNull(String text) {
        if (text.isEmpty() || (text.charAt(0) != PLAIN && text.charAt(0) != TAGGED)) {
            return null;
        }
        try (val parser = READER.createParser(text.substring(1))) {
            parser.nextToken();
            val value = read(parser, text.charAt(0) == TAGGED);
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

    /**
     * The limits of the value model, widened by what writing adds: a name
     * grows at most five times by its escapes, a string by its tag.
     */
    private static StreamReadConstraints storedTextConstraints() {
        val model = ValueJsonMarshaller.STREAM_READ_CONSTRAINTS;
        return model.rebuild().maxNameLength(model.getMaxNameLength() * NAME_ESCAPE_GROWTH)
                .maxStringLength(model.getMaxStringLength() + 1).build();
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
            val names   = new HashSet<String>();
            for (var next = parser.nextToken(); next == JsonToken.PROPERTY_NAME; next = parser.nextToken()) {
                val name = unescapeName(parser.currentName());
                if (!names.add(name)) {
                    throw new MalformedText();
                }
                parser.nextToken();
                members.put(name, read(parser, tagged));
            }
            yield members.build();
        }
        case VALUE_STRING                         -> tagged ? untag(parser.getString()) : Value.of(parser.getString());
        case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> number(parser.getString());
        case VALUE_TRUE                           -> Value.TRUE;
        case VALUE_FALSE                          -> Value.FALSE;
        case VALUE_NULL                           -> Value.NULL;
        default                                   -> throw new MalformedText();
        };
    }

    /** A number of the value model. A number beyond its limits is not written as this class writes it. */
    private static Value number(String text) {
        final Value number;
        try {
            number = Value.of(new BigDecimal(text));
        } catch (NumberFormatException e) {
            throw new MalformedText();
        }
        if (!(number instanceof NumberValue)) {
            throw new MalformedText();
        }
        return number;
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
        default        -> throw new MalformedText();
        };
    }

    /**
     * Writes a value as JSON, or as tagged JSON. Canonical text orders the
     * members of an object by name and writes numbers in their shortest form.
     */
    private static void append(Value value, StringBuilder text, boolean tagged, boolean canonical) {
        switch (value) {
        case ObjectValue object      -> appendObject(object, text, tagged, canonical);
        case ArrayValue array        -> appendArray(array, text, tagged, canonical);
        case NumberValue(var number) -> text.append(canonical ? shortest(number) : number.toString());
        case TextValue(var string)   -> appendString(tagged ? TEXT + string : string, text);
        case UndefinedValue ignored  -> appendString(String.valueOf(UNDEFINED), text);
        case BooleanValue bool       -> text.append(bool.value());
        case NullValue ignored       -> text.append("null");
        default                      -> throw new IllegalArgumentException(value.getClass().getName());
        }
    }

    private static void appendObject(ObjectValue object, StringBuilder text, boolean tagged, boolean canonical) {
        text.append('{');
        var                      first   = true;
        final Map<String, Value> members = canonical ? new TreeMap<>(object) : object;
        for (val member : members.entrySet()) {
            if (!first) {
                text.append(',');
            }
            first = false;
            appendString(escapeName(member.getKey()), text);
            text.append(':');
            append(member.getValue(), text, tagged, canonical);
        }
        text.append('}');
    }

    private static void appendArray(ArrayValue array, StringBuilder text, boolean tagged, boolean canonical) {
        text.append('[');
        for (var index = 0; index < array.size(); index++) {
            if (index > 0) {
                text.append(',');
            }
            append(array.get(index), text, tagged, canonical);
        }
        text.append(']');
    }

    /**
     * Writes a JSON string. Control characters and a surrogate without its
     * partner are escaped, so that the text is valid Unicode and keeps every
     * Java string as it is.
     */
    private static void appendString(String string, StringBuilder text) {
        text.append('"');
        for (var index = 0; index < string.length(); index++) {
            val character = string.charAt(index);
            if (character == '"' || character == '\\') {
                text.append('\\').append(character);
            } else if (character < 0x20 || isLoneSurrogate(string, index)) {
                text.append("\\u%04x".formatted((int) character));
            } else {
                text.append(character);
            }
        }
        text.append('"');
    }

    /**
     * Escapes the name of a member, since a JSON reader does not keep a
     * surrogate without its partner in a name: {@code ~} becomes {@code ~~}
     * and such a surrogate {@code ~} followed by its four hex digits.
     */
    private static String escapeName(String name) {
        if (name.indexOf(NAME_ESCAPE) < 0
                && name.chars().noneMatch(character -> Character.isSurrogate((char) character))) {
            return name;
        }
        val escaped = new StringBuilder();
        for (var index = 0; index < name.length(); index++) {
            val character = name.charAt(index);
            if (character == NAME_ESCAPE) {
                escaped.append(NAME_ESCAPE).append(NAME_ESCAPE);
            } else if (isLoneSurrogate(name, index)) {
                escaped.append(NAME_ESCAPE).append("%04x".formatted((int) character));
            } else {
                escaped.append(character);
            }
        }
        return escaped.toString();
    }

    /** Reads an escaped name, which must be written as {@link #escapeName(String)} writes it. */
    private static String unescapeName(String escaped) {
        if (escaped.indexOf(NAME_ESCAPE) < 0) {
            return escaped;
        }
        val name = unescapedName(escaped);
        if (!escapeName(name).equals(escaped)) {
            throw new MalformedText();
        }
        return name;
    }

    private static String unescapedName(String escaped) {
        val name = new StringBuilder();
        for (var index = 0; index < escaped.length(); index++) {
            val character = escaped.charAt(index);
            if (character != NAME_ESCAPE) {
                name.append(character);
            } else if (index + 1 < escaped.length() && escaped.charAt(index + 1) == NAME_ESCAPE) {
                name.append(NAME_ESCAPE);
                index++;
            } else if (index + 4 < escaped.length()) {
                name.append(escapedSurrogate(escaped, index + 1));
                index += 4;
            } else {
                throw new MalformedText();
            }
        }
        return name.toString();
    }

    /** The surrogate written as four lower case hex digits at a position, which is all an escape may stand for. */
    private static char escapedSurrogate(String escaped, int start) {
        for (var index = start; index < start + 4; index++) {
            val digit = escaped.charAt(index);
            if ((digit < '0' || digit > '9') && (digit < 'a' || digit > 'f')) {
                throw new MalformedText();
            }
        }
        val character = (char) Integer.parseInt(escaped, start, start + 4, 16);
        if (!Character.isSurrogate(character)) {
            throw new MalformedText();
        }
        return character;
    }

    private static boolean isLoneSurrogate(String string, int index) {
        val character = string.charAt(index);
        if (Character.isHighSurrogate(character)) {
            return index + 1 >= string.length() || !Character.isLowSurrogate(string.charAt(index + 1));
        }
        return Character.isLowSurrogate(character)
                && (index == 0 || !Character.isHighSurrogate(string.charAt(index - 1)));
    }

    private static String shortest(BigDecimal number) {
        return number.signum() == 0 ? "0" : number.stripTrailingZeros().toString();
    }

    /** The text is not written as this class writes it. */
    private static final class MalformedText extends RuntimeException {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        MalformedText() {
            super(null, null, false, false);
        }
    }
}
