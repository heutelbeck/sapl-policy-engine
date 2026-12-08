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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeFilter.EntityCondition;
import io.sapl.attributes.repository.AttributeFilter.NameCondition;
import lombok.val;

import static io.sapl.api.model.ValueJsonMarshaller.MAX_DEPTH;
import static io.sapl.api.shared.NameValidator.MAX_NAME_LENGTH;
import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static io.sapl.attributes.repository.RepositoryTestSupport.DEEPER_THAN_A_STACK;
import static io.sapl.attributes.repository.RepositoryTestSupport.nested;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("AttributeFilter")
class AttributeFilterTests {

    private static final AttributeAddress       ROLE_OF_ALICE  = new AttributeAddress(Value.of("alice"), "user.role",
            List.of());
    private static final AttributeAddress       CLEARANCE_EU   = new AttributeAddress(Value.of("alice"),
            "user.clearance", List.of(Value.of(42), Value.of("eu")));
    private static final AttributeAddress       CLEARANCE_US   = new AttributeAddress(Value.of("bob"), "user.clearance",
            List.of(Value.of(42), Value.of("us")));
    private static final AttributeAddress       SITE_MODE      = new AttributeAddress(null, "site.mode", List.of());
    private static final AttributeAddress       SITE_MODE_ZONE = new AttributeAddress(null, "site.mode",
            List.of(Value.ofObject(Map.of("zone", Value.of(1), "floor", Value.of(2)))));
    private static final List<AttributeAddress> ADDRESSES      = List.of(ROLE_OF_ALICE, CLEARANCE_EU, CLEARANCE_US,
            SITE_MODE, SITE_MODE_ZONE);

    @MethodSource("selections")
    @ParameterizedTest(name = "{0}")
    @DisplayName("selects exactly the addresses that meet all of its conditions")
    void whenFilteredThenOnlyAddressesMeetingAllConditions(String description, AttributeFilter filter,
            List<AttributeAddress> expected) {
        assertThat(ADDRESSES.stream().filter(filter::matches).toList()).containsExactlyElementsOf(expected);
    }

    static Stream<Arguments> selections() {
        return Stream.of(arguments("no condition selects all", ALL, ADDRESSES),
                arguments("a name", ALL.withName("user.clearance"), List.of(CLEARANCE_EU, CLEARANCE_US)),
                arguments("a library", ALL.withLibrary("user"), List.of(ROLE_OF_ALICE, CLEARANCE_EU, CLEARANCE_US)),
                arguments("a library is not a prefix of a library", ALL.withLibrary("use"), List.of()),
                arguments("a later condition on the name replaces the earlier",
                        ALL.withName("user.clearance").withLibrary("site"), List.of(SITE_MODE, SITE_MODE_ZONE)),
                arguments("any name after a name", ALL.withName("user.role").withName(NameCondition.ANY), ADDRESSES),
                arguments("environment attributes only", ALL.withEntity(EntityCondition.ENVIRONMENT),
                        List.of(SITE_MODE, SITE_MODE_ZONE)),
                arguments("an entity", ALL.withEntity(new EntityCondition.EqualTo(Value.of("alice"))),
                        List.of(ROLE_OF_ALICE, CLEARANCE_EU)),
                arguments("an argument at a position", ALL.withArgument(1, Value.of("eu")), List.of(CLEARANCE_EU)),
                arguments("a number argument equals the same number written otherwise",
                        ALL.withArgument(0, Value.of(new BigDecimal("42.0"))), List.of(CLEARANCE_EU, CLEARANCE_US)),
                arguments("an object argument equals regardless of the order of its members",
                        ALL.withArgument(0,
                                Value.ofObject(new TreeMap<>(Map.of("floor", Value.of(2), "zone", Value.of(1))))),
                        List.of(SITE_MODE_ZONE)),
                arguments("a position beyond the arguments selects nothing", ALL.withArgument(2, Value.of(42)),
                        List.of()),
                arguments("a number of arguments", ALL.withArgumentCount(0), List.of(ROLE_OF_ALICE, SITE_MODE)),
                arguments(
                        "several conditions together", ALL.withName("user.clearance")
                                .withEntity(new EntityCondition.EqualTo(Value.of("bob"))).withArgument(0, Value.of(42)),
                        List.of(CLEARANCE_US)));
    }

    @Test
    @DisplayName("a filter that compares with values nested to the limit selects the address that holds equal ones")
    void whenFilterComparesWithValuesNestedToLimitThenAddressSelected() {
        val address = new AttributeAddress(nested(MAX_DEPTH), "test.nested", List.of(nested(MAX_DEPTH)));
        val filter  = ALL.withEntity(new EntityCondition.EqualTo(nested(MAX_DEPTH))).withArgument(0, nested(MAX_DEPTH));

        assertThat(filter.matches(address)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "role", "user.role.extra", "" })
    @DisplayName("a name that is not fully qualified is rejected")
    void whenNameNotQualifiedThenRejected(String name) {
        assertThatThrownBy(() -> ALL.withName(name)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = { "user.role", "", "1user", "us er", "us\u0000er", "us-er" })
    @DisplayName("a library that is no name of one segment is rejected, as the library of an attribute name is")
    void whenLibraryNoNameOfOneSegmentThenRejected(String library) {
        assertThatThrownBy(() -> ALL.withLibrary(library)).isInstanceOf(IllegalArgumentException.class);
    }

    @MethodSource("invalidFilters")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a filter that cannot select consistently is rejected")
    void whenFilterInvalidThenRejected(String description, Supplier<AttributeFilter> filter, String message) {
        assertThatThrownBy(filter::get).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }

    static Stream<Arguments> invalidFilters() {
        return Stream.of(
                arguments("a library beyond the longest name",
                        (Supplier<AttributeFilter>) () -> ALL.withLibrary("u".repeat(MAX_NAME_LENGTH + 1)),
                        AttributeFilter.ERROR_LIBRARY_TOO_LONG.formatted(MAX_NAME_LENGTH, MAX_NAME_LENGTH + 1)),
                arguments("an argument holding U+0000",
                        (Supplier<AttributeFilter>) () -> ALL.withArgument(0, Value.of("a\u0000b")),
                        AttributeFilter.ERROR_NUL),
                arguments("an entity with a member name holding U+0000",
                        (Supplier<AttributeFilter>) () -> ALL.withEntity(
                                new EntityCondition.EqualTo(Value.ofObject(Map.of("a\u0000b", Value.of(1))))),
                        AttributeFilter.ERROR_NUL),
                arguments("an entity holding U+0000 in an array",
                        (Supplier<AttributeFilter>) () -> ALL
                                .withEntity(new EntityCondition.EqualTo(Value.ofArray(Value.of("a\u0000b")))),
                        AttributeFilter.ERROR_NUL),
                arguments("a negative position", (Supplier<AttributeFilter>) () -> ALL.withArgument(-1, Value.of(1)),
                        AttributeFilter.ERROR_POSITION_NEGATIVE),
                arguments("a negative number of arguments", (Supplier<AttributeFilter>) () -> ALL.withArgumentCount(-1),
                        AttributeFilter.ERROR_ARGUMENT_COUNT_NEGATIVE),
                arguments("a position beyond the number of arguments",
                        (Supplier<AttributeFilter>) () -> ALL.withArgumentCount(1).withArgument(1, Value.of(1)),
                        AttributeFilter.ERROR_POSITION_BEYOND_COUNT),
                arguments("an error as argument",
                        (Supplier<AttributeFilter>) () -> ALL.withArgument(0, Value.error("failed")),
                        AttributeFilter.ERROR_ERROR_VALUE),
                arguments("an error as entity",
                        (Supplier<AttributeFilter>) () -> ALL
                                .withEntity(new EntityCondition.EqualTo(Value.error("failed"))),
                        AttributeFilter.ERROR_ERROR_VALUE),
                arguments("an argument nested one level beyond the limit",
                        (Supplier<AttributeFilter>) () -> ALL.withArgument(0, nested(MAX_DEPTH + 1)),
                        AttributeFilter.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH)),
                arguments("an entity nested one level beyond the limit",
                        (Supplier<AttributeFilter>) () -> ALL
                                .withEntity(new EntityCondition.EqualTo(nested(MAX_DEPTH + 1))),
                        AttributeFilter.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH)),
                arguments("an argument nested deeper than a stack reaches",
                        (Supplier<AttributeFilter>) () -> ALL.withArgument(0, nested(DEEPER_THAN_A_STACK)),
                        AttributeFilter.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH)),
                arguments("an entity nested deeper than a stack reaches",
                        (Supplier<AttributeFilter>) () -> ALL
                                .withEntity(new EntityCondition.EqualTo(nested(DEEPER_THAN_A_STACK))),
                        AttributeFilter.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH)));
    }
}
