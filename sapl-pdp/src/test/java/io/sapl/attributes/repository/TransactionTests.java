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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import lombok.val;

import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.B;
import static io.sapl.attributes.repository.Transaction.ERROR_SEVERAL_PDP_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Transaction")
class TransactionTests {

    @Test
    @DisplayName("operations under several PDP ids are a programming error")
    void whenOperationsUnderSeveralPdpIdsThenRejected() {
        val first  = new Put(new AttributeAddress(null, "test.a", List.of(), "first"), Value.of(1));
        val second = new Remove(new AttributeAddress(null, "test.a", List.of(), "second"));

        assertThatThrownBy(() -> Transaction.of(first, second)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ERROR_SEVERAL_PDP_IDS);
    }

    @Test
    @DisplayName("keeps the operations in their order, unaffected by later changes to the given list")
    void whenGivenListChangesLaterThenTransactionUnaffected() {
        val put        = new Put(A, Value.of(1));
        val remove     = new Remove(B);
        val operations = new ArrayList<AttributeOperation>(List.of(put, remove));

        val transaction = new Transaction(operations);
        operations.clear();

        assertThat(transaction.operations()).containsExactly(put, remove);
    }

    @Test
    @DisplayName("a transaction without operations is allowed")
    void whenNoOperationsThenAllowed() {
        assertThat(Transaction.of().operations()).isEmpty();
    }

    @Test
    @DisplayName("a missing operation is a programming error")
    void whenOperationNullThenRejected() {
        val operations = Arrays.<AttributeOperation>asList(new Put(A, Value.of(1)), null);

        assertThatThrownBy(() -> new Transaction(operations)).isInstanceOf(NullPointerException.class);
    }

    @MethodSource("putsWithError")
    @ParameterizedTest(name = "an error as {0}")
    @DisplayName("an error is no attribute value, so a put with an error as or in its value is rejected")
    void whenPutHoldsErrorThenRejected(String where, AttributeAddress address, Value value) {
        assertThatThrownBy(() -> new Put(address, value)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Put.ERROR_ERROR_VALUE);
    }

    static Stream<Arguments> putsWithError() {
        val error = Value.error("failed");
        return Stream.of(arguments("value", A, error),
                arguments("member of the value", A, ObjectValue.builder().put("broken", error).build()));
    }

    @MethodSource("addressesWithNul")
    @ParameterizedTest(name = "the character U+0000 in {0}")
    @DisplayName("a put to an address with the character U+0000 is rejected, since not every database stores it")
    void whenPutAddressHoldsNulThenRejected(String where, AttributeAddress address) {
        val value = Value.of(1);

        assertThatThrownBy(() -> new Put(address, value)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Put.ERROR_NUL_IN_ADDRESS);
    }

    static Stream<Arguments> addressesWithNul() {
        val nul = Value.of("a\u0000b");
        return Stream.of(arguments("the entity", new AttributeAddress(nul, "test.a", List.of())),
                arguments("an argument", new AttributeAddress(null, "test.a", List.of(Value.of(1), nul))),
                arguments("a text in the entity", new AttributeAddress(Value.ofArray(nul), "test.a", List.of())),
                arguments("the name of a member of an argument", new AttributeAddress(null, "test.a",
                        List.of(ObjectValue.builder().put("a\u0000b", Value.of(1)).build()))));
    }

    @Test
    @DisplayName("a remove of an address with the character U+0000 is allowed, since it stores nothing")
    void whenRemoveAddressHoldsNulThenAllowed() {
        val address = new AttributeAddress(Value.of("a\u0000b"), "test.a", List.of());

        assertThat(Transaction.of(new Remove(address)).operations()).containsExactly(new Remove(address));
    }
}
