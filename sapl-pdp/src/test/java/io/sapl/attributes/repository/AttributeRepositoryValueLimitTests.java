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

import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.B;
import static io.sapl.attributes.repository.RepositoryTestSupport.PDP_ID;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import lombok.val;

@DisplayName("Whether a transaction keeps a value limit")
class AttributeRepositoryValueLimitTests {

    @MethodSource("texts")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A transaction keeps a limit of exactly the bytes in UTF-8 of the text of its largest value, and not one byte less")
    void whenLimitIsBytesOfTextOfLargestValueThenKeptAndNotWithOneByteLess(String text) {
        val largest     = Value.of(text);
        val transaction = Transaction.of(PDP_ID, new Put(A, Value.of("")), new Put(B, largest));
        val bytes       = AttributeEncoding.valueText(largest).getBytes(StandardCharsets.UTF_8).length;

        assertThat(
                List.of(AttributeRepository.fits(transaction, bytes), AttributeRepository.fits(transaction, bytes - 1)))
                .containsExactly(true, false);
    }

    // Characters of one, two and three bytes in UTF-8, and a pair of surrogates of four.
    static Stream<String> texts() {
        return Stream.of("plain", "umlaut " + Character.toString(0xE4), "euro " + Character.toString(0x20AC),
                "pair " + Character.toString(0x1F600));
    }

    @Test
    @DisplayName("A transaction that only removes keeps every value limit, since an address does not count")
    void whenTransactionOnlyRemovesThenEveryLimitKept() {
        assertThat(AttributeRepository.fits(Transaction.of(PDP_ID, new Remove(A)), 1)).isTrue();
    }
}
