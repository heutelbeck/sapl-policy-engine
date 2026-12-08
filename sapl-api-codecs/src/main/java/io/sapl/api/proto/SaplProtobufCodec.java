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
package io.sapl.api.proto;

import static com.google.protobuf.WireFormat.WIRETYPE_LENGTH_DELIMITED;
import static com.google.protobuf.WireFormat.getTagFieldNumber;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.IdentifiableAuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Direct protobuf wire format codec for SAPL domain types.
 * <p>
 * Serializes/deserializes directly to/from domain objects without intermediate
 * generated protobuf classes. Wire format is compatible with the .proto schema
 * definitions in src/main/proto/.
 * <p>
 * Field numbers match sapl_types.proto exactly.
 */
@UtilityClass
public class SaplProtobufCodec {

    // Value oneof field numbers (from sapl_types.proto)
    private static final int VALUE_NULL      = 1;
    private static final int VALUE_BOOL      = 2;
    private static final int VALUE_NUMBER    = 3;
    private static final int VALUE_TEXT      = 4;
    private static final int VALUE_ARRAY     = 5;
    private static final int VALUE_OBJECT    = 6;
    private static final int VALUE_UNDEFINED = 7;
    private static final int VALUE_ERROR     = 8;

    // ArrayValue field numbers
    private static final int ARRAY_ELEMENTS = 1;

    // ObjectValue field numbers (map<string, Value>)
    private static final int OBJECT_FIELDS   = 1;
    private static final int MAP_ENTRY_KEY   = 1;
    private static final int MAP_ENTRY_VALUE = 2;

    // ErrorValue field numbers
    private static final int ERROR_MESSAGE = 1;

    // Bounds decode nesting so a deep payload fails closed instead of overflowing
    // the stack. Matches the JSON parser's limit.
    static final int    MAX_VALUE_DEPTH                         = ValueJsonMarshaller.MAX_DEPTH;
    static final String ERROR_DUPLICATE_DECISION_ID             = "Duplicate subscription id in multi-decision payload: %s.";
    static final String ERROR_DUPLICATE_SUBSCRIPTION_ID         = "Duplicate subscription id in multi-subscription payload.";
    static final String ERROR_FIELD_TWICE                       = "The field %d is given twice in a protobuf message.";
    static final String ERROR_INVALID_NUMBER                    = "Malformed or out-of-bounds number value in protobuf payload.";
    static final String ERROR_MAX_DEPTH_EXCEEDED                = "Protobuf value nesting exceeds the maximum depth of %d.";
    static final String ERROR_MAX_MULTI_SUBSCRIPTION_COUNT      = "Maximum multi-subscription count must be positive.";
    static final String ERROR_MEMBER_TWICE                      = "An object has a member twice.";
    static final String ERROR_MULTI_SUBSCRIPTION_COUNT_EXCEEDED = "Multi-subscription exceeds the maximum of %d entries.";
    static final String ERROR_SECRETS_NOT_OBJECT                = "The secrets of an authorization subscription must be an object.";
    static final String ERROR_VALUE_FIELDS                      = "A protobuf value has more than one field.";

    // AuthorizationSubscription field numbers
    private static final int SUBSCRIPTION_SUBJECT     = 1;
    private static final int SUBSCRIPTION_ACTION      = 2;
    private static final int SUBSCRIPTION_RESOURCE    = 3;
    private static final int SUBSCRIPTION_ENVIRONMENT = 4;
    private static final int SUBSCRIPTION_SECRETS     = 5;

    // AuthorizationDecision field numbers
    private static final int DECISION_DECISION    = 1;
    private static final int DECISION_OBLIGATIONS = 2;
    private static final int DECISION_ADVICE      = 3;
    private static final int DECISION_RESOURCE    = 4;

    // Decision enum values (INDETERMINATE=0 is proto default)
    private static final int DECISION_ENUM_INDETERMINATE  = 0;
    private static final int DECISION_ENUM_PERMIT         = 1;
    private static final int DECISION_ENUM_DENY           = 2;
    private static final int DECISION_ENUM_NOT_APPLICABLE = 3;
    private static final int DECISION_ENUM_SUSPEND        = 4;

    // IdentifiableAuthorizationSubscription field numbers
    private static final int ID_SUB_ID           = 1;
    private static final int ID_SUB_SUBSCRIPTION = 2;

    // IdentifiableAuthorizationDecision field numbers
    private static final int ID_DEC_ID       = 1;
    private static final int ID_DEC_DECISION = 2;

    // MultiAuthorizationSubscription field numbers
    private static final int MULTI_SUB_SUBSCRIPTIONS = 1;

    // MultiAuthorizationDecision field numbers
    private static final int MULTI_DEC_DECISIONS = 1;

    private static final AuthorizationSubscription EMPTY_SUBSCRIPTION = new AuthorizationSubscription(Value.UNDEFINED,
            Value.UNDEFINED, Value.UNDEFINED, Value.UNDEFINED, Value.EMPTY_OBJECT);

    /**
     * Serializes a Value to protobuf bytes.
     *
     * @param value the value to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeValue(Value value) throws IOException {
        checkDepth(value, 0);
        val size   = computeValueSize(value);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        writeValueFields(value, output);
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes a Value from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized Value
     * @throws IOException if deserialization fails
     */
    public static Value readValue(byte[] bytes) throws IOException {
        return readValueFields(CodedInputStream.newInstance(bytes), 0);
    }

    // Nothing is written that the reader refuses. Checked before the sizes are
    // computed, which recurses over the whole value.
    private static void checkDepth(Value value, int enclosingDepth) throws IOException {
        if (value instanceof ArrayValue array) {
            checkDepthOfAll(array, nested(enclosingDepth));
        } else if (value instanceof ObjectValue object) {
            checkDepthOfAll(object.values(), nested(enclosingDepth));
        }
    }

    private static void checkDepthOfAll(Iterable<Value> values, int enclosingDepth) throws IOException {
        for (val value : values) {
            checkDepth(value, enclosingDepth);
        }
    }

    private static void checkDepth(AuthorizationSubscription subscription) throws IOException {
        checkDepth(subscription.subject(), 0);
        checkDepth(subscription.action(), 0);
        checkDepth(subscription.resource(), 0);
        checkDepth(subscription.environment(), 0);
        // The object of the secrets is the first level, as for the reader.
        checkDepthOfAll(subscription.secrets().expose().values(), 1);
    }

    // The arrays of the obligations and of the advice belong to the decision
    // and are no level, as for the reader.
    private static void checkDepth(AuthorizationDecision decision) throws IOException {
        checkDepthOfAll(decision.obligations(), 0);
        checkDepthOfAll(decision.advice(), 0);
        checkDepth(decision.resource(), 0);
    }

    private static Value readEmbeddedValue(CodedInputStream input, int enclosingDepth) throws IOException {
        val limit = input.pushLimit(input.readRawVarint32());
        val value = readValueFields(input, enclosingDepth);
        input.popLimit(limit);
        return value;
    }

    // The depth of an array or object inside enclosingDepth arrays and objects.
    // Only these are levels of nesting, for the reader and the writer alike.
    private static int nested(int enclosingDepth) throws IOException {
        if (enclosingDepth >= MAX_VALUE_DEPTH) {
            throw new IOException(ERROR_MAX_DEPTH_EXCEEDED.formatted(MAX_VALUE_DEPTH));
        }
        return enclosingDepth + 1;
    }

    private static Value readValueFields(CodedInputStream input, int enclosingDepth) throws IOException {
        Value result = Value.UNDEFINED;
        var   given  = false;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            if (fieldNumber >= VALUE_NULL && fieldNumber <= VALUE_ERROR) {
                if (given) {
                    throw new IOException(ERROR_VALUE_FIELDS);
                }
                given = true;
            }
            result = switch (fieldNumber) {
            case VALUE_NULL      -> {
                input.skipRawBytes(input.readRawVarint32());
                yield Value.NULL;
            }
            case VALUE_BOOL      -> Value.of(input.readBool());
            case VALUE_NUMBER    -> readNumberValue(input.readStringRequireUtf8());
            case VALUE_TEXT      -> Value.of(input.readStringRequireUtf8());
            case VALUE_ARRAY     -> readArrayValue(input, nested(enclosingDepth));
            case VALUE_OBJECT    -> readObjectValue(input, nested(enclosingDepth));
            case VALUE_UNDEFINED -> {
                input.readBool();
                yield Value.UNDEFINED;
            }
            case VALUE_ERROR     -> readErrorValue(input);
            default              -> {
                input.skipField(tag);
                yield result;
            }
            };
        }
        return result;
    }

    private static NumberValue readNumberValue(String literal) throws IOException {
        // Bounds length and scale before the BigDecimal is constructed.
        if (NumberValueLimits.parseBoundedNumber(literal) instanceof NumberValue numberValue) {
            return numberValue;
        }
        throw new IOException(ERROR_INVALID_NUMBER);
    }

    private static ArrayValue readArrayValue(CodedInputStream input, int depth) throws IOException {
        val limit   = input.pushLimit(input.readRawVarint32());
        val builder = ArrayValue.builder();
        while (!input.isAtEnd()) {
            val tag = input.readTag();
            if (getTagFieldNumber(tag) == ARRAY_ELEMENTS) {
                builder.add(readEmbeddedValue(input, depth));
            } else {
                input.skipField(tag);
            }
        }
        input.popLimit(limit);
        return builder.build();
    }

    private static ObjectValue readObjectValue(CodedInputStream input, int depth) throws IOException {
        val limit   = input.pushLimit(input.readRawVarint32());
        val builder = ObjectValue.builder();
        var entries = 0;
        while (!input.isAtEnd()) {
            val tag = input.readTag();
            if (getTagFieldNumber(tag) == OBJECT_FIELDS) {
                readMapEntry(input, builder, depth);
                entries++;
            } else {
                input.skipField(tag);
            }
        }
        input.popLimit(limit);
        return withEveryEntry(builder.build(), entries);
    }

    // An object with fewer entries than were read was given a key twice.
    private static ObjectValue withEveryEntry(ObjectValue object, int entries) throws IOException {
        if (object.size() != entries) {
            throw new IOException(ERROR_MEMBER_TWICE);
        }
        return object;
    }

    // A field that is not repeated is given at most once. Protobuf would let the
    // later one win, so that two readers of one payload could act on different
    // values. In every message read here the fields 1 to lastSingular are not
    // repeated.
    private static int once(int given, int fieldNumber, int lastSingular) throws IOException {
        if (fieldNumber < 1 || fieldNumber > lastSingular) {
            return given;
        }
        val bit = 1 << fieldNumber;
        if ((given & bit) != 0) {
            throw new IOException(ERROR_FIELD_TWICE.formatted(fieldNumber));
        }
        return given | bit;
    }

    private static void readMapEntry(CodedInputStream input, ObjectValue.Builder builder, int depth)
            throws IOException {
        val    limit = input.pushLimit(input.readRawVarint32());
        String key   = "";
        Value  value = Value.UNDEFINED;
        var    given = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, MAP_ENTRY_VALUE);
            switch (fieldNumber) {
            case MAP_ENTRY_KEY   -> key = input.readStringRequireUtf8();
            case MAP_ENTRY_VALUE -> value = readEmbeddedValue(input, depth);
            default              -> input.skipField(tag);
            }
        }
        input.popLimit(limit);
        builder.put(key, value);
    }

    private static ErrorValue readErrorValue(CodedInputStream input) throws IOException {
        val limit   = input.pushLimit(input.readRawVarint32());
        var message = "";
        var given   = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, ERROR_MESSAGE);
            if (fieldNumber == ERROR_MESSAGE) {
                message = input.readStringRequireUtf8();
            } else {
                input.skipField(tag);
            }
        }
        input.popLimit(limit);
        return Value.error(message);
    }

    private static void writeValueFields(Value value, CodedOutputStream output) throws IOException {
        switch (value) {
        case NullValue ignored              -> {
            output.writeTag(VALUE_NULL, WIRETYPE_LENGTH_DELIMITED);
            output.writeUInt32NoTag(0); // empty message
        }
        case BooleanValue(boolean flag)     -> output.writeBool(VALUE_BOOL, flag);
        case NumberValue(BigDecimal number) -> output.writeString(VALUE_NUMBER, numberText(number));
        case TextValue(String text)         -> output.writeString(VALUE_TEXT, text);
        case ArrayValue array               -> writeArrayValue(array, output);
        case ObjectValue object             -> writeObjectValue(object, output);
        case UndefinedValue ignored         -> output.writeBool(VALUE_UNDEFINED, true);
        case ErrorValue error               -> writeErrorValue(error, output);
        }
    }

    /** The plain notation, or the scientific one of a number whose plain notation is too long to be read. */
    private static String numberText(BigDecimal number) {
        val plain = number.toPlainString();
        return plain.length() <= NumberValueLimits.MAX_NUMBER_LENGTH ? plain : number.toString();
    }

    private static void writeArrayValue(ArrayValue array, CodedOutputStream output) throws IOException {
        writeArrayValueField(VALUE_ARRAY, array, output);
    }

    private static void writeObjectValue(ObjectValue object, CodedOutputStream output) throws IOException {
        output.writeTag(VALUE_OBJECT, WIRETYPE_LENGTH_DELIMITED);
        output.writeUInt32NoTag(computeObjectValueContentSize(object));
        for (val entry : object.entrySet()) {
            writeMapEntry(entry.getKey(), entry.getValue(), output);
        }
    }

    private static void writeMapEntry(String key, Value value, CodedOutputStream output) throws IOException {
        output.writeTag(OBJECT_FIELDS, WIRETYPE_LENGTH_DELIMITED);
        val entrySize = CodedOutputStream.computeStringSizeNoTag(key) + 1 // key field tag
                + CodedOutputStream.computeUInt32SizeNoTag(computeValueSize(value)) + 1 // value field tag + length
                + computeValueSize(value);
        output.writeUInt32NoTag(entrySize);
        output.writeString(MAP_ENTRY_KEY, key);
        output.writeTag(MAP_ENTRY_VALUE, WIRETYPE_LENGTH_DELIMITED);
        output.writeUInt32NoTag(computeValueSize(value));
        writeValueFields(value, output);
    }

    private static void writeErrorValue(ErrorValue error, CodedOutputStream output) throws IOException {
        output.writeTag(VALUE_ERROR, WIRETYPE_LENGTH_DELIMITED);
        val contentSize = CodedOutputStream.computeStringSize(ERROR_MESSAGE, error.message());
        output.writeUInt32NoTag(contentSize);
        output.writeString(ERROR_MESSAGE, error.message());
    }

    private static int computeValueSize(Value value) {
        return switch (value) {
        case NullValue ignored              -> 1 + 1; // tag + 0 length
        case BooleanValue ignored           -> 1 + 1; // tag + bool
        case NumberValue(BigDecimal number) -> CodedOutputStream.computeStringSize(VALUE_NUMBER, numberText(number));
        case TextValue(String text)         -> CodedOutputStream.computeStringSize(VALUE_TEXT, text);
        case ArrayValue array               -> {
            // Compute the content size once. Sizing twice per level is exponential in the
            // value's depth.
            val content = computeArrayValueContentSize(array);
            yield 1 + CodedOutputStream.computeUInt32SizeNoTag(content) + content;
        }
        case ObjectValue object             -> {
            val content = computeObjectValueContentSize(object);
            yield 1 + CodedOutputStream.computeUInt32SizeNoTag(content) + content;
        }
        case UndefinedValue ignored         -> 1 + 1; // tag + bool
        case ErrorValue error               -> 1
                + CodedOutputStream
                        .computeUInt32SizeNoTag(CodedOutputStream.computeStringSize(ERROR_MESSAGE, error.message()))
                + CodedOutputStream.computeStringSize(ERROR_MESSAGE, error.message());
        };
    }

    private static int computeArrayValueContentSize(ArrayValue array) {
        var size = 0;
        for (val element : array) {
            val elementSize = computeValueSize(element);
            size += 1 + CodedOutputStream.computeUInt32SizeNoTag(elementSize) + elementSize;
        }
        return size;
    }

    private static int computeObjectValueContentSize(ObjectValue object) {
        var size = 0;
        for (val entry : object.entrySet()) {
            val valueSize = computeValueSize(entry.getValue());
            val entrySize = CodedOutputStream.computeStringSizeNoTag(entry.getKey()) + 1
                    + CodedOutputStream.computeUInt32SizeNoTag(valueSize) + 1 + valueSize;
            size += 1 + CodedOutputStream.computeUInt32SizeNoTag(entrySize) + entrySize;
        }
        return size;
    }

    /**
     * Serializes an AuthorizationSubscription to protobuf bytes.
     *
     * @param subscription the subscription to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeAuthorizationSubscription(AuthorizationSubscription subscription) throws IOException {
        checkDepth(subscription);
        val size   = computeAuthorizationSubscriptionSize(subscription);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        writeAuthorizationSubscriptionFields(subscription, output);
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes an AuthorizationSubscription from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized AuthorizationSubscription
     * @throws IOException if deserialization fails
     */
    public static AuthorizationSubscription readAuthorizationSubscription(byte[] bytes) throws IOException {
        return readAuthorizationSubscription(CodedInputStream.newInstance(bytes));
    }

    private static AuthorizationSubscription readAuthorizationSubscription(CodedInputStream input) throws IOException {
        Value       subject     = Value.UNDEFINED;
        Value       action      = Value.UNDEFINED;
        Value       resource    = Value.UNDEFINED;
        Value       environment = Value.UNDEFINED;
        ObjectValue secrets     = Value.EMPTY_OBJECT;
        var         given       = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, SUBSCRIPTION_SECRETS);
            switch (fieldNumber) {
            case SUBSCRIPTION_SUBJECT     -> subject = readEmbeddedValue(input, 0);
            case SUBSCRIPTION_ACTION      -> action = readEmbeddedValue(input, 0);
            case SUBSCRIPTION_RESOURCE    -> resource = readEmbeddedValue(input, 0);
            case SUBSCRIPTION_ENVIRONMENT -> environment = readEmbeddedValue(input, 0);
            case SUBSCRIPTION_SECRETS     -> secrets = readSecrets(input);
            default                       -> input.skipField(tag);
            }
        }
        return new AuthorizationSubscription(subject, action, resource, environment, secrets);
    }

    // The secrets are an ObjectValue message. Any field that is not an entry
    // means that something else was sent in their place.
    private static ObjectValue readSecrets(CodedInputStream input) throws IOException {
        val limit   = input.pushLimit(input.readRawVarint32());
        val builder = ObjectValue.builder();
        var entries = 0;
        while (!input.isAtEnd()) {
            if (getTagFieldNumber(input.readTag()) != OBJECT_FIELDS) {
                throw new IOException(ERROR_SECRETS_NOT_OBJECT);
            }
            readMapEntry(input, builder, 1);
            entries++;
        }
        input.popLimit(limit);
        return withEveryEntry(builder.build(), entries);
    }

    private static void writeAuthorizationSubscriptionFields(AuthorizationSubscription subscription,
            CodedOutputStream output) throws IOException {
        writeDefinedValueField(SUBSCRIPTION_SUBJECT, subscription.subject(), output);
        writeDefinedValueField(SUBSCRIPTION_ACTION, subscription.action(), output);
        writeDefinedValueField(SUBSCRIPTION_RESOURCE, subscription.resource(), output);
        writeDefinedValueField(SUBSCRIPTION_ENVIRONMENT, subscription.environment(), output);
        val secrets = subscription.secrets().expose();
        if (!secrets.isEmpty()) {
            output.writeTag(SUBSCRIPTION_SECRETS, WIRETYPE_LENGTH_DELIMITED);
            output.writeUInt32NoTag(computeObjectValueContentSize(secrets));
            for (val entry : secrets.entrySet()) {
                writeMapEntry(entry.getKey(), entry.getValue(), output);
            }
        }
    }

    // A field that holds its default is left out: an undefined value, an empty
    // array, empty secrets and the first value of an enumeration.
    private static void writeDefinedValueField(int fieldNumber, Value value, CodedOutputStream output)
            throws IOException {
        if (!(value instanceof UndefinedValue)) {
            writeValueField(fieldNumber, value, output);
        }
    }

    private static int computeDefinedValueFieldSize(int fieldNumber, Value value) {
        if (value instanceof UndefinedValue) {
            return 0;
        }
        return computeValueFieldSize(fieldNumber, value);
    }

    private static int computeSecretsFieldSize(ObjectValue secrets) {
        if (secrets.isEmpty()) {
            return 0;
        }
        val contentSize = computeObjectValueContentSize(secrets);
        return CodedOutputStream.computeTagSize(SUBSCRIPTION_SECRETS)
                + CodedOutputStream.computeUInt32SizeNoTag(contentSize) + contentSize;
    }

    private static void writeValueField(int fieldNumber, Value value, CodedOutputStream output) throws IOException {
        output.writeTag(fieldNumber, WIRETYPE_LENGTH_DELIMITED);
        output.writeUInt32NoTag(computeValueSize(value));
        writeValueFields(value, output);
    }

    private static int computeAuthorizationSubscriptionSize(AuthorizationSubscription subscription) {
        return computeDefinedValueFieldSize(SUBSCRIPTION_SUBJECT, subscription.subject())
                + computeDefinedValueFieldSize(SUBSCRIPTION_ACTION, subscription.action())
                + computeDefinedValueFieldSize(SUBSCRIPTION_RESOURCE, subscription.resource())
                + computeDefinedValueFieldSize(SUBSCRIPTION_ENVIRONMENT, subscription.environment())
                + computeSecretsFieldSize(subscription.secrets().expose());
    }

    private static int computeValueFieldSize(int fieldNumber, Value value) {
        val contentSize = computeValueSize(value);
        return CodedOutputStream.computeTagSize(fieldNumber) + CodedOutputStream.computeUInt32SizeNoTag(contentSize)
                + contentSize;
    }

    /**
     * Serializes an AuthorizationDecision to protobuf bytes.
     *
     * @param decision the decision to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeAuthorizationDecision(AuthorizationDecision decision) throws IOException {
        checkDepth(decision);
        val size   = computeAuthorizationDecisionSize(decision);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        writeAuthorizationDecisionFields(decision, output);
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes an AuthorizationDecision from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized AuthorizationDecision
     * @throws IOException if deserialization fails
     */
    public static AuthorizationDecision readAuthorizationDecision(byte[] bytes) throws IOException {
        return readAuthorizationDecision(CodedInputStream.newInstance(bytes));
    }

    private static AuthorizationDecision readAuthorizationDecision(CodedInputStream input) throws IOException {
        Decision   decision    = Decision.INDETERMINATE;
        ArrayValue obligations = Value.EMPTY_ARRAY;
        ArrayValue advice      = Value.EMPTY_ARRAY;
        Value      resource    = Value.UNDEFINED;
        var        given       = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, DECISION_RESOURCE);
            switch (fieldNumber) {
            case DECISION_DECISION    -> decision = readDecision(input);
            case DECISION_OBLIGATIONS -> obligations = readArrayValue(input, 0);
            case DECISION_ADVICE      -> advice = readArrayValue(input, 0);
            case DECISION_RESOURCE    -> resource = readEmbeddedValue(input, 0);
            default                   -> input.skipField(tag);
            }
        }
        return new AuthorizationDecision(decision, obligations, advice, resource);
    }

    // The number is read whole. Cut to 32 bits, a number the protocol does not
    // know could read as a decision it knows.
    private static Decision readDecision(CodedInputStream input) throws IOException {
        val number = input.readRawVarint64();
        if (number < DECISION_ENUM_INDETERMINATE || number > DECISION_ENUM_SUSPEND) {
            return Decision.INDETERMINATE;
        }
        return switch ((int) number) {
        case DECISION_ENUM_PERMIT         -> Decision.PERMIT;
        case DECISION_ENUM_DENY           -> Decision.DENY;
        case DECISION_ENUM_NOT_APPLICABLE -> Decision.NOT_APPLICABLE;
        case DECISION_ENUM_SUSPEND        -> Decision.SUSPEND;
        default                           -> Decision.INDETERMINATE;
        };
    }

    private static void writeAuthorizationDecisionFields(AuthorizationDecision decision, CodedOutputStream output)
            throws IOException {
        if (decision.decision() != Decision.INDETERMINATE) {
            output.writeEnum(DECISION_DECISION, toProtoDecision(decision.decision()));
        }
        if (!decision.obligations().isEmpty()) {
            writeArrayValueField(DECISION_OBLIGATIONS, decision.obligations(), output);
        }
        if (!decision.advice().isEmpty()) {
            writeArrayValueField(DECISION_ADVICE, decision.advice(), output);
        }
        writeDefinedValueField(DECISION_RESOURCE, decision.resource(), output);
    }

    private static void writeArrayValueField(int fieldNumber, ArrayValue array, CodedOutputStream output)
            throws IOException {
        output.writeTag(fieldNumber, WIRETYPE_LENGTH_DELIMITED);
        output.writeUInt32NoTag(computeArrayValueContentSize(array));
        for (val element : array) {
            output.writeTag(ARRAY_ELEMENTS, WIRETYPE_LENGTH_DELIMITED);
            output.writeUInt32NoTag(computeValueSize(element));
            writeValueFields(element, output);
        }
    }

    private static int toProtoDecision(Decision decision) {
        return switch (decision) {
        case PERMIT         -> DECISION_ENUM_PERMIT;
        case DENY           -> DECISION_ENUM_DENY;
        case NOT_APPLICABLE -> DECISION_ENUM_NOT_APPLICABLE;
        case INDETERMINATE  -> DECISION_ENUM_INDETERMINATE;
        case SUSPEND        -> DECISION_ENUM_SUSPEND;
        };
    }

    private static int computeAuthorizationDecisionSize(AuthorizationDecision decision) {
        var size = computeDefinedValueFieldSize(DECISION_RESOURCE, decision.resource());
        if (decision.decision() != Decision.INDETERMINATE) {
            size += CodedOutputStream.computeEnumSize(DECISION_DECISION, toProtoDecision(decision.decision()));
        }
        if (!decision.obligations().isEmpty()) {
            size += computeArrayValueFieldSize(DECISION_OBLIGATIONS, decision.obligations());
        }
        if (!decision.advice().isEmpty()) {
            size += computeArrayValueFieldSize(DECISION_ADVICE, decision.advice());
        }
        return size;
    }

    private static int computeArrayValueFieldSize(int fieldNumber, ArrayValue array) {
        val contentSize = computeArrayValueContentSize(array);
        return CodedOutputStream.computeTagSize(fieldNumber) + CodedOutputStream.computeUInt32SizeNoTag(contentSize)
                + contentSize;
    }

    /**
     * Serializes a MultiAuthorizationSubscription to protobuf bytes.
     *
     * @param multi the multi-subscription to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeMultiAuthorizationSubscription(MultiAuthorizationSubscription multi) throws IOException {
        for (val identifiableSubscription : multi) {
            checkDepth(identifiableSubscription.subscription());
        }
        val size   = computeMultiAuthorizationSubscriptionSize(multi);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        for (val identifiableSubscription : multi) {
            writeIdentifiableSubscription(identifiableSubscription, output);
        }
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes a MultiAuthorizationSubscription from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized MultiAuthorizationSubscription
     * @throws IOException if deserialization fails
     */
    public static MultiAuthorizationSubscription readMultiAuthorizationSubscription(byte[] bytes) throws IOException {
        return readMultiAuthorizationSubscription(bytes, Integer.MAX_VALUE);
    }

    /**
     * Deserializes a MultiAuthorizationSubscription from protobuf bytes with a
     * configured entry limit.
     *
     * @param bytes protobuf-encoded bytes
     * @param maxSubscriptions maximum number of subscriptions accepted
     * @return the deserialized MultiAuthorizationSubscription
     * @throws IOException if deserialization fails or the entry limit is exceeded
     * @throws IllegalArgumentException if the maximum is not positive
     */
    public static MultiAuthorizationSubscription readMultiAuthorizationSubscription(byte[] bytes, int maxSubscriptions)
            throws IOException {
        if (maxSubscriptions <= 0) {
            throw new IllegalArgumentException(ERROR_MAX_MULTI_SUBSCRIPTION_COUNT);
        }
        val input  = CodedInputStream.newInstance(bytes);
        val result = new MultiAuthorizationSubscription();
        var count  = 0;
        while (!input.isAtEnd()) {
            val tag = input.readTag();
            if (getTagFieldNumber(tag) == MULTI_SUB_SUBSCRIPTIONS) {
                count++;
                if (count > maxSubscriptions) {
                    throw new IOException(ERROR_MULTI_SUBSCRIPTION_COUNT_EXCEEDED.formatted(maxSubscriptions));
                }
                val identifiableSubscription = readIdentifiableSubscription(input);
                try {
                    result.addSubscription(identifiableSubscription.subscriptionId(),
                            identifiableSubscription.subscription());
                } catch (IllegalArgumentException e) {
                    // Duplicate id on the wire. Surface as IOException so the
                    // transport's fail-closed decode handler applies.
                    throw new IOException(ERROR_DUPLICATE_SUBSCRIPTION_ID, e);
                }
            } else {
                input.skipField(tag);
            }
        }
        return result;
    }

    private static IdentifiableAuthorizationSubscription readIdentifiableSubscription(CodedInputStream input)
            throws IOException {
        val                       limit        = input.pushLimit(input.readRawVarint32());
        String                    id           = "";
        AuthorizationSubscription subscription = EMPTY_SUBSCRIPTION;
        var                       given        = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, ID_SUB_SUBSCRIPTION);
            switch (fieldNumber) {
            case ID_SUB_ID           -> id = input.readStringRequireUtf8();
            case ID_SUB_SUBSCRIPTION -> subscription = readEmbeddedSubscription(input);
            default                  -> input.skipField(tag);
            }
        }
        input.popLimit(limit);
        return new IdentifiableAuthorizationSubscription(id, subscription);
    }

    private static AuthorizationSubscription readEmbeddedSubscription(CodedInputStream input) throws IOException {
        val limit  = input.pushLimit(input.readRawVarint32());
        val result = readAuthorizationSubscription(input);
        input.popLimit(limit);
        return result;
    }

    private static void writeIdentifiableSubscription(IdentifiableAuthorizationSubscription identifiableSubscription,
            CodedOutputStream output) throws IOException {
        output.writeTag(MULTI_SUB_SUBSCRIPTIONS, WIRETYPE_LENGTH_DELIMITED);
        val contentSize = CodedOutputStream.computeStringSize(ID_SUB_ID, identifiableSubscription.subscriptionId())
                + computeEmbeddedSubscriptionSize(identifiableSubscription.subscription());
        output.writeUInt32NoTag(contentSize);
        output.writeString(ID_SUB_ID, identifiableSubscription.subscriptionId());
        output.writeTag(ID_SUB_SUBSCRIPTION, WIRETYPE_LENGTH_DELIMITED);
        val subscriptionSize = computeAuthorizationSubscriptionSize(identifiableSubscription.subscription());
        output.writeUInt32NoTag(subscriptionSize);
        writeAuthorizationSubscriptionFields(identifiableSubscription.subscription(), output);
    }

    private static int computeEmbeddedSubscriptionSize(AuthorizationSubscription subscription) {
        val subscriptionSize = computeAuthorizationSubscriptionSize(subscription);
        return CodedOutputStream.computeTagSize(ID_SUB_SUBSCRIPTION)
                + CodedOutputStream.computeUInt32SizeNoTag(subscriptionSize) + subscriptionSize;
    }

    private static int computeMultiAuthorizationSubscriptionSize(MultiAuthorizationSubscription multi) {
        var size = 0;
        for (val identifiableSubscription : multi) {
            val contentSize = CodedOutputStream.computeStringSize(ID_SUB_ID, identifiableSubscription.subscriptionId())
                    + computeEmbeddedSubscriptionSize(identifiableSubscription.subscription());
            size += CodedOutputStream.computeTagSize(MULTI_SUB_SUBSCRIPTIONS)
                    + CodedOutputStream.computeUInt32SizeNoTag(contentSize) + contentSize;
        }
        return size;
    }

    /**
     * Serializes a MultiAuthorizationDecision to protobuf bytes.
     *
     * @param multi the multi-decision to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeMultiAuthorizationDecision(MultiAuthorizationDecision multi) throws IOException {
        for (val identifiableDecision : multi) {
            checkDepth(identifiableDecision.decision());
        }
        val size   = computeMultiAuthorizationDecisionSize(multi);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        for (val identifiableDecision : multi) {
            writeDecisionMapEntry(identifiableDecision.subscriptionId(), identifiableDecision.decision(), output);
        }
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes a MultiAuthorizationDecision from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized MultiAuthorizationDecision
     * @throws IOException if deserialization fails
     */
    public static MultiAuthorizationDecision readMultiAuthorizationDecision(byte[] bytes) throws IOException {
        val input   = CodedInputStream.newInstance(bytes);
        val result  = new MultiAuthorizationDecision();
        val seenIds = new HashSet<String>();
        while (!input.isAtEnd()) {
            val tag = input.readTag();
            if (getTagFieldNumber(tag) == MULTI_DEC_DECISIONS) {
                readDecisionMapEntry(input, result, seenIds);
            } else {
                input.skipField(tag);
            }
        }
        return result;
    }

    private static void readDecisionMapEntry(CodedInputStream input, MultiAuthorizationDecision result,
            Set<String> seenIds) throws IOException {
        val limit                = input.pushLimit(input.readRawVarint32());
        val identifiableDecision = readIdAndDecisionFields(input);
        input.popLimit(limit);
        if (!seenIds.add(identifiableDecision.subscriptionId())) {
            throw new IOException(ERROR_DUPLICATE_DECISION_ID.formatted(identifiableDecision.subscriptionId()));
        }
        result.setDecision(identifiableDecision.subscriptionId(), identifiableDecision.decision());
    }

    private static IdentifiableAuthorizationDecision readIdAndDecisionFields(CodedInputStream input)
            throws IOException {
        String                id       = "";
        AuthorizationDecision decision = AuthorizationDecision.INDETERMINATE;
        var                   given    = 0;
        while (!input.isAtEnd()) {
            val tag         = input.readTag();
            val fieldNumber = getTagFieldNumber(tag);
            given = once(given, fieldNumber, ID_DEC_DECISION);
            switch (fieldNumber) {
            case ID_DEC_ID       -> id = input.readStringRequireUtf8();
            case ID_DEC_DECISION -> decision = readEmbeddedDecision(input);
            default              -> input.skipField(tag);
            }
        }
        return new IdentifiableAuthorizationDecision(id, decision);
    }

    private static AuthorizationDecision readEmbeddedDecision(CodedInputStream input) throws IOException {
        val limit  = input.pushLimit(input.readRawVarint32());
        val result = readAuthorizationDecision(input);
        input.popLimit(limit);
        return result;
    }

    private static void writeDecisionMapEntry(String id, AuthorizationDecision decision, CodedOutputStream output)
            throws IOException {
        output.writeTag(MULTI_DEC_DECISIONS, WIRETYPE_LENGTH_DELIMITED);
        val decisionSize = computeAuthorizationDecisionSize(decision);
        val contentSize  = CodedOutputStream.computeStringSizeNoTag(id) + 1
                + CodedOutputStream.computeUInt32SizeNoTag(decisionSize) + 1 + decisionSize;
        output.writeUInt32NoTag(contentSize);
        output.writeString(MAP_ENTRY_KEY, id);
        output.writeTag(MAP_ENTRY_VALUE, WIRETYPE_LENGTH_DELIMITED);
        output.writeUInt32NoTag(decisionSize);
        writeAuthorizationDecisionFields(decision, output);
    }

    private static int computeMultiAuthorizationDecisionSize(MultiAuthorizationDecision multi) {
        var size = 0;
        for (val identifiableDecision : multi) {
            val decisionSize = computeAuthorizationDecisionSize(identifiableDecision.decision());
            val contentSize  = CodedOutputStream.computeStringSizeNoTag(identifiableDecision.subscriptionId()) + 1
                    + CodedOutputStream.computeUInt32SizeNoTag(decisionSize) + 1 + decisionSize;
            size += CodedOutputStream.computeTagSize(MULTI_DEC_DECISIONS)
                    + CodedOutputStream.computeUInt32SizeNoTag(contentSize) + contentSize;
        }
        return size;
    }

    /**
     * Serializes an IdentifiableAuthorizationDecision to protobuf bytes.
     *
     * @param identifiableDecision the identifiable decision to serialize
     * @return protobuf-encoded bytes
     * @throws IOException if serialization fails
     */
    public static byte[] writeIdentifiableAuthorizationDecision(IdentifiableAuthorizationDecision identifiableDecision)
            throws IOException {
        checkDepth(identifiableDecision.decision());
        val size   = computeIdentifiableAuthorizationDecisionSize(identifiableDecision);
        val buffer = new byte[size];
        val output = CodedOutputStream.newInstance(buffer);
        output.writeString(ID_DEC_ID, identifiableDecision.subscriptionId());
        output.writeTag(ID_DEC_DECISION, WIRETYPE_LENGTH_DELIMITED);
        val decisionSize = computeAuthorizationDecisionSize(identifiableDecision.decision());
        output.writeUInt32NoTag(decisionSize);
        writeAuthorizationDecisionFields(identifiableDecision.decision(), output);
        output.checkNoSpaceLeft();
        return buffer;
    }

    /**
     * Deserializes an IdentifiableAuthorizationDecision from protobuf bytes.
     *
     * @param bytes protobuf-encoded bytes
     * @return the deserialized IdentifiableAuthorizationDecision
     * @throws IOException if deserialization fails
     */
    public static IdentifiableAuthorizationDecision readIdentifiableAuthorizationDecision(byte[] bytes)
            throws IOException {
        return readIdAndDecisionFields(CodedInputStream.newInstance(bytes));
    }

    private static int computeIdentifiableAuthorizationDecisionSize(
            IdentifiableAuthorizationDecision identifiableDecision) {
        val decisionSize = computeAuthorizationDecisionSize(identifiableDecision.decision());
        return CodedOutputStream.computeStringSize(ID_DEC_ID, identifiableDecision.subscriptionId())
                + CodedOutputStream.computeTagSize(ID_DEC_DECISION)
                + CodedOutputStream.computeUInt32SizeNoTag(decisionSize) + decisionSize;
    }
}
