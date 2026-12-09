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

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeEncoding;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.extensions.attributerepository.RepositoryStore.StoredValue;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * How the record of a transaction lists its changes, the same for every
 * database: a JSON array with one object per changed address,
 * {@code {"address": "...", "value": "...", "expiresAt": ...}}. The address
 * and the value are JSON strings that hold their text as
 * {@link AttributeEncoding} writes it, so a database that reads the record as
 * JSON never touches a number of SAPL. The value is {@code null} if the
 * address has no value afterwards. The end of its time to live is given in
 * microseconds since the epoch of the database clock, or {@code null}.
 *
 * @since 5.0.0
 */
@UtilityClass
public class RecordEncoding {

    /** The member that holds the text of the address. */
    public static final String ADDRESS = "address";

    /** The member that holds the text of the value afterwards. */
    public static final String VALUE = "value";

    /** The member that holds when the time to live of the value ends. */
    public static final String EXPIRES_AT = "expiresAt";

    /** The member of an operation that holds its time to live. */
    public static final String TIME_TO_LIVE = "timeToLive";

    /** A value the database holds with a time to live that cannot be told. */
    public static final StoredValue MALFORMED = new StoredValue(AttributeEncoding.MALFORMED, null);

    /**
     * @param addressText the text of the address
     * @param value the value afterwards, or {@code null} for none
     * @param expiresAtMicros when its time to live ends, or {@code null}
     * @return the change as the record lists it
     */
    public static ObjectValue change(String addressText, @Nullable Value value, @Nullable Long expiresAtMicros) {
        return ObjectValue.builder().put(ADDRESS, Value.of(addressText))
                .put(VALUE, value == null ? Value.NULL : Value.of(AttributeEncoding.valueText(value)))
                .put(EXPIRES_AT, expiresAtMicros == null ? Value.NULL : Value.of(expiresAtMicros)).build();
    }

    /**
     * @param changes the changes of a transaction, or the operations of a commit
     * @return their JSON text
     */
    public static String jsonArray(List<ObjectValue> changes) {
        return AttributeEncoding.toJson(Value.ofArray(new ArrayList<Value>(changes)));
    }

    /**
     * Tells whether the text of the operations of a transaction, as
     * {@link #operationsText} writes it for the database, has at most so many
     * bytes in UTF-8.
     *
     * @param operations the operations of a transaction
     * @param maxBytes the most bytes of the text of the operations
     * @return whether the text of the operations has at most so many bytes
     */
    public static boolean operationsFit(List<AttributeOperation> operations, long maxBytes) {
        return AttributeEncoding.fitsIn(operationsText(operations), maxBytes);
    }

    /**
     * Lists operations for a commit as a JSON array, each
     * {@code {"address": "...", "value": "...", "timeToLive": ...}} with the
     * value {@code null} to remove and the time to live in microseconds, at
     * least one, or {@code null}.
     *
     * @param operations the operations
     * @return their JSON text
     */
    public static String operationsText(List<AttributeOperation> operations) {
        val encoded = new ArrayList<ObjectValue>();
        for (val operation : operations) {
            val builder = ObjectValue.builder().put(ADDRESS,
                    Value.of(AttributeEncoding.addressText(operation.address())));
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                builder.put(VALUE, Value.of(AttributeEncoding.valueText(value)));
                builder.put(TIME_TO_LIVE,
                        timeToLive instanceof Limited(var duration) ? Value.of(microsRoundedUp(duration)) : Value.NULL);
            }
            case Remove ignored                              -> builder.put(VALUE, Value.NULL);
            }
            encoded.add(builder.build());
        }
        return jsonArray(encoded);
    }

    /**
     * Reads the changes of a record. A later change of an address decides its
     * value.
     *
     * @param json the text of the record
     * @param nowMicros the time of the database clock when the record was read
     * @return the value of every changed address afterwards, or {@code null}
     * if the record or one of its changes cannot be read
     */
    public static @Nullable Map<AttributeAddress, StoredValue> decodeChanges(String json, long nowMicros) {
        if (!(AttributeEncoding.fromJson(json) instanceof ArrayValue written)) {
            return null;
        }
        val changes = new LinkedHashMap<AttributeAddress, StoredValue>();
        for (val change : written) {
            if (!(change instanceof ObjectValue object) || !(object.get(ADDRESS) instanceof TextValue(var text))) {
                return null;
            }
            val address = AttributeEncoding.addressFromText(text);
            if (address == null) {
                return null;
            }
            val stored = decodeChange(object, nowMicros);
            if (stored == null) {
                return null;
            }
            changes.remove(address);
            changes.put(address, stored);
        }
        return changes;
    }

    /**
     * @param value the attribute value
     * @param expiresAtMicros when its time to live ends, or {@code null}
     * @param nowMicros the time of the database clock when it was read
     * @return the stored value with the time to live it still has, or
     * {@link #MALFORMED} if that time cannot be told
     */
    public static StoredValue stored(AttributeValue value, @Nullable Long expiresAtMicros, long nowMicros) {
        if (expiresAtMicros == null) {
            return new StoredValue(value, null);
        }
        try {
            return new StoredValue(value,
                    Duration.of(Math.subtractExact(expiresAtMicros, nowMicros), ChronoUnit.MICROS));
        } catch (ArithmeticException e) {
            return MALFORMED;
        }
    }

    /** A positive time to live below one microsecond still lives one microsecond. */
    private static long microsRoundedUp(Duration duration) {
        val micros = duration.toNanos() / 1000;
        return duration.toNanos() % 1000 == 0 ? micros : micros + 1;
    }

    /**
     * @return the value of a change, or {@code null} if a member is missing or
     * not written as {@link #change(String, Value, Long)} writes it
     */
    private static @Nullable StoredValue decodeChange(ObjectValue change, long nowMicros) {
        val value     = change.get(VALUE);
        val expiresAt = change.get(EXPIRES_AT);
        if (value instanceof NullValue && expiresAt instanceof NullValue) {
            return StoredValue.ABSENT;
        }
        if (!(value instanceof TextValue(var text))) {
            return null;
        }
        val decoded = AttributeEncoding.valueFromText(text);
        if (decoded instanceof Unavailable) {
            return null;
        }
        if (expiresAt instanceof NullValue) {
            return stored(decoded, null, nowMicros);
        }
        if (!(expiresAt instanceof NumberValue(var micros))) {
            return null;
        }
        try {
            val stored = stored(decoded, micros.longValueExact(), nowMicros);
            return MALFORMED.equals(stored) ? null : stored;
        } catch (ArithmeticException e) {
            return null;
        }
    }
}
