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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeEncoding;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.extensions.attributerepository.RepositoryStore.StoredValue;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Changes listed in the record of a transaction")
class RecordEncodingTests {

    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of());
    private static final String           TEXT    = AttributeEncoding.addressText(ADDRESS);

    @Test
    @DisplayName("Written changes are read back, and a later change of an address decides")
    void whenChangesWrittenThenReadBack() {
        val encoded = RecordEncoding.jsonArray(List.of(RecordEncoding.change(TEXT, Value.of(1), 2_000_000L),
                RecordEncoding.change(TEXT, null, null), RecordEncoding.change(TEXT, Value.of(2), 3_000_000L)));
        assertThat(RecordEncoding.decodeChanges(encoded, 1_000_000L))
                .isEqualTo(Map.of(ADDRESS, new StoredValue(new Present(Value.of(2)), Duration.ofSeconds(2))));
    }

    @Test
    @DisplayName("A removal is read as absent")
    void whenRemovalWrittenThenAbsent() {
        val encoded = RecordEncoding.jsonArray(List.of(RecordEncoding.change(TEXT, null, null)));
        assertThat(RecordEncoding.decodeChanges(encoded, 0)).isEqualTo(Map.of(ADDRESS, StoredValue.ABSENT));
    }

    @Test
    @DisplayName("A value whose time to live cannot be told is a malformed stored value")
    void whenTimeToLiveCannotBeToldThenStoredValueMalformed() {
        assertThat(RecordEncoding.stored(new Present(Value.of(1)), Long.MIN_VALUE, 1L))
                .isEqualTo(RecordEncoding.MALFORMED);
    }

    @Test
    @DisplayName("A record with a change whose time to live cannot be told cannot be read as a whole")
    void whenTimeToLiveOfChangeCannotBeToldThenRecordUnreadable() {
        val encoded = RecordEncoding.jsonArray(List.of(RecordEncoding.change(TEXT, Value.of(1), Long.MIN_VALUE)));
        assertThat(RecordEncoding.decodeChanges(encoded, 1L)).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "{}", "[1]", "[{}]", "[{\"address\":1,\"value\":null,\"expiresAt\":null}]",
            "[{\"address\":\"x\",\"value\":null,\"expiresAt\":null}]", "[{\"address\":\"%s\"}]",
            "[{\"address\":\"%s\",\"value\":515,\"expiresAt\":null}]",
            "[{\"address\":\"%s\",\"value\":\"x\",\"expiresAt\":null}]",
            "[{\"address\":\"%s\",\"value\":\"v1\",\"expiresAt\":\"soon\"}]",
            "[{\"address\":\"%s\",\"value\":\"v1\",\"expiresAt\":1.5}]",
            "[{\"address\":\"%s\",\"value\":\"v1\",\"expiresAt\":1E+30}]",
            "[{\"address\":\"%s\",\"value\":null,\"expiresAt\":5}]",
            "[{\"address\":\"%s\",\"value\":\"v1\",\"value\":\"v2\",\"expiresAt\":null}]" })
    @DisplayName("A record with a change that cannot be read cannot be read as a whole")
    void whenChangeMalformedThenRecordUnreadable(String template) {
        val encoded = template.formatted(TEXT.replace("\"", "\\\""));
        assertThat(RecordEncoding.decodeChanges(encoded, 0)).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    @DisplayName("The operations fit a limit of exactly the bytes of their text in UTF-8, and not one byte less")
    void whenLimitIsBytesOfTextThenOperationsFitAndNotWithOneByteLess(String value) {
        val operations = List.<AttributeOperation>of(new Put(ADDRESS, Value.of(value), TimeToLive.UNLIMITED),
                new Remove(ADDRESS));
        val bytes      = RecordEncoding.operationsText(operations).getBytes(StandardCharsets.UTF_8).length;
        assertThat(List.of(RecordEncoding.operationsFit(operations, bytes),
                RecordEncoding.operationsFit(operations, bytes - 1))).containsExactly(true, false);
    }

    // Characters of one, two and three bytes in UTF-8, and a pair of surrogates of four.
    static Stream<String> texts() {
        return Stream.of("plain", "umlaut " + Character.toString(0xE4), "euro " + Character.toString(0x20AC),
                "pair " + Character.toString(0x1F600));
    }
}
