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
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.extensions.attributerepository.RepositoryStore.StoredValue;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * How the record of a transaction lists its changes, the same for every
 * database: a JSON array with one object per changed address,
 * {@code {"name": ..., "entity": ..., "arguments": [...], "value": ..., "expiresAt": ...}}.
 * The address and the value are written as {@link AttributeEncoding} writes
 * them. The value is {@code null} if the address has no value afterwards. The
 * end of its time to live is given in microseconds since the epoch of the
 * database clock, or {@code null}.
 *
 * @since 5.0.0
 */
@UtilityClass
public class RecordEncoding {

    /** The member that holds the value after the transaction. */
    public static final String VALUE = "value";

    /** The member that holds when the time to live of the value ends. */
    public static final String EXPIRES_AT = "expiresAt";

    /**
     * @param encodedAddress the address as {@link AttributeEncoding} writes it
     * @param value the value afterwards, or {@code null} for none
     * @param expiresAtMicros when its time to live ends, or {@code null}
     * @return the change as the record lists it
     */
    public static ObjectValue encodeChange(ObjectValue encodedAddress, @Nullable Value value,
            @Nullable Long expiresAtMicros) {
        return ObjectValue.builder().putAll(encodedAddress)
                .put(VALUE, value == null ? Value.NULL : AttributeEncoding.encodeValue(value))
                .put(EXPIRES_AT, expiresAtMicros == null ? Value.NULL : Value.of(expiresAtMicros)).build();
    }

    /**
     * Reads the changes of a record. A later change of an address decides its
     * value. A change whose address cannot be read concerns no address the
     * repository can subscribe, and is left out.
     *
     * @param json the changes as the record lists them
     * @param pdpId the PDP id of the record
     * @param nowMicros the time of the database clock when the record was read
     * @return the value of every changed address afterwards
     */
    public static Map<AttributeAddress, StoredValue> decodeChanges(String json, String pdpId, long nowMicros) {
        val changes = new LinkedHashMap<AttributeAddress, StoredValue>();
        if (!(AttributeEncoding.fromJson(json) instanceof ArrayValue written)) {
            return changes;
        }
        for (val change : written) {
            if (change instanceof ObjectValue object) {
                val address = AttributeEncoding.decodeAddress(object, pdpId);
                if (address != null) {
                    changes.remove(address);
                    changes.put(address, decodeChange(object, nowMicros));
                }
            }
        }
        return changes;
    }

    /**
     * @param value the attribute value
     * @param expiresAtMicros when its time to live ends, or {@code null}
     * @param nowMicros the time of the database clock when it was read
     * @return the stored value with the time to live it still has
     */
    public static StoredValue stored(AttributeValue value, @Nullable Long expiresAtMicros, long nowMicros) {
        return new StoredValue(value,
                expiresAtMicros == null ? null : Duration.of(expiresAtMicros - nowMicros, ChronoUnit.MICROS));
    }

    private static StoredValue decodeChange(ObjectValue change, long nowMicros) {
        val value = change.get(VALUE);
        if (value == null || value instanceof NullValue) {
            return StoredValue.ABSENT;
        }
        val expiresAt = change.get(EXPIRES_AT) instanceof NumberValue(var micros) ? micros.longValue() : null;
        return stored(AttributeEncoding.decodeValue(value), expiresAt, nowMicros);
    }
}
