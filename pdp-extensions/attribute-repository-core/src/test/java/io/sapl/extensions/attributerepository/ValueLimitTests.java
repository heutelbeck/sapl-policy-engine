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
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.TimeToLive;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The limit of the text of the operations of a transaction")
class ValueLimitTests {

    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of(), "alpha");

    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    @DisplayName("The operations fit a limit of exactly the bytes of their text in UTF-8, and not one byte less")
    void whenLimitIsBytesOfTextThenOperationsFitAndNotWithOneByteLess(String value) {
        val operations = List.<AttributeOperation>of(new Put(ADDRESS, Value.of(value), TimeToLive.UNLIMITED),
                new Remove(ADDRESS));
        val bytes      = RecordEncoding.operationsText(operations).getBytes(StandardCharsets.UTF_8).length;
        assertThat(
                List.of(ValueLimit.operationsFit(operations, bytes), ValueLimit.operationsFit(operations, bytes - 1)))
                .containsExactly(true, false);
    }

    // Characters of one, two and three bytes in UTF-8, and a pair of surrogates of four.
    static Stream<String> texts() {
        return Stream.of("plain", "umlaut " + Character.toString(0xE4), "euro " + Character.toString(0x20AC),
                "pair " + Character.toString(0x1F600));
    }
}
