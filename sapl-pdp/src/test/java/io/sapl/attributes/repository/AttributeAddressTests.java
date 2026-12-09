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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.Value;
import lombok.val;

import static io.sapl.api.model.ValueJsonMarshaller.MAX_DEPTH;
import static io.sapl.attributes.repository.RepositoryTestSupport.DEEPER_THAN_A_STACK;
import static io.sapl.attributes.repository.RepositoryTestSupport.nested;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("AttributeAddress")
class AttributeAddressTests {

    private static final AttributeAccessContext CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    @Test
    @DisplayName("is unaffected by later changes to the given arguments")
    void whenGivenArgumentsChangeLaterThenAddressUnaffected() {
        val arguments = new ArrayList<Value>(List.of(Value.of(1)));

        val address = new AttributeAddress(Value.of("weber"), "test.a", arguments);
        arguments.clear();

        assertThat(address.arguments()).containsExactly(Value.of(1));
    }

    @ParameterizedTest(name = "\"{0}\" is rejected")
    @DisplayName("an invalid attribute name is rejected")
    @ValueSource(strings = { "", "a", "a.", ".a", "a b.c" })
    void whenNameInvalidThenRejected(String name) {
        val noArguments = List.<Value>of();

        assertThatThrownBy(() -> new AttributeAddress(null, name, noArguments))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Arguments> errorsInAddresses() {
        val error = Value.error("broken");
        return Stream.of(arguments("an error as the entity", error, List.of()),
                arguments("an error in an array as the entity", Value.ofArray(Value.of(1), error), List.of()),
                arguments("an error in an object as the entity", Value.ofObject(Map.of("a", error)), List.of()),
                arguments("an error as an argument", null, List.of(Value.of(1), error)),
                arguments("an error in an array as an argument", null, List.of(Value.ofArray(error))));
    }

    @MethodSource("errorsInAddresses")
    @ParameterizedTest(name = "{0} is rejected")
    @DisplayName("an address holding an error is rejected, since an error never reaches a repository")
    void whenAddressHoldsErrorThenRejected(String description, Value entity, List<Value> arguments) {
        assertThatThrownBy(() -> new AttributeAddress(entity, "test.a", arguments))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(AttributeAddress.ERROR_ERROR_VALUE);
    }

    static Stream<Arguments> addressesNestedTooDeeply() {
        return Stream.of(
                arguments("an entity nested one level beyond the limit",
                        (Supplier<AttributeAddress>) () -> withEntity(nested(MAX_DEPTH + 1))),
                arguments("an argument nested one level beyond the limit",
                        (Supplier<AttributeAddress>) () -> withArguments(Value.of(1), nested(MAX_DEPTH + 1))),
                arguments("an entity nested deeper than a stack reaches",
                        (Supplier<AttributeAddress>) () -> withEntity(nested(DEEPER_THAN_A_STACK))),
                arguments("an argument nested deeper than a stack reaches",
                        (Supplier<AttributeAddress>) () -> withArguments(nested(DEEPER_THAN_A_STACK))));
    }

    @MethodSource("addressesNestedTooDeeply")
    @ParameterizedTest(name = "{0} is rejected")
    @DisplayName("an address nested deeper than a value on a wire is rejected, however deep")
    void whenAddressNestedBeyondLimitThenRejected(String description, Supplier<AttributeAddress> address) {
        assertThatThrownBy(address::get).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AttributeAddress.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH));
    }

    private static AttributeAddress withEntity(Value entity) {
        return new AttributeAddress(entity, "test.a", List.of());
    }

    private static AttributeAddress withArguments(Value... arguments) {
        return new AttributeAddress(null, "test.a", List.of(arguments));
    }

    @Test
    @DisplayName("an address whose entity and arguments are nested to the limit is accepted")
    void whenAddressNestedToLimitThenAccepted() {
        val atLimit = nested(MAX_DEPTH);

        val address = new AttributeAddress(atLimit, "test.a", List.of(atLimit));

        assertThat(address).returns(atLimit, AttributeAddress::entity).returns(List.of(atLimit),
                AttributeAddress::arguments);
    }

    @Test
    @DisplayName("invocations that differ only in their options have the same address")
    void whenInvocationsDifferOnlyInOptionsThenSameAddress() {
        val slow = invocation(new AttributeOptions(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1),
                Duration.ZERO, 3L, false));
        val fast = invocation(new AttributeOptions(Duration.ofMillis(50), Duration.ofMillis(50), Duration.ofMillis(10),
                Duration.ofSeconds(1), 1L, true));

        assertThat(AttributeAddress.fromInvocation(slow)).isEqualTo(AttributeAddress.fromInvocation(fast))
                .isEqualTo(new AttributeAddress(Value.of("weber"), "test.a", List.of(Value.of(1))));
    }

    @Test
    @DisplayName("invocations of two PDP ids with the same name, entity and arguments have the same address")
    void whenInvocationsDifferOnlyInPdpIdThenSameAddress() {
        val options = new AttributeOptions(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1),
                Duration.ZERO, 3L, false);

        assertThat(AttributeAddress.fromInvocation(invocation("alpha", options)))
                .isEqualTo(AttributeAddress.fromInvocation(invocation("beta", options)));
    }

    private static AttributeFinderInvocation invocation(AttributeOptions options) {
        return invocation("alpha", options);
    }

    private static AttributeFinderInvocation invocation(String pdpId, AttributeOptions options) {
        return new AttributeFinderInvocation(pdpId, "test.a", Value.of("weber"), List.of(Value.of(1)), options,
                CONTEXT);
    }
}
