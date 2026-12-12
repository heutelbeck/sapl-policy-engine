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
package io.sapl.api.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;

@DisplayName("Values in messages")
class ValueKindNamesTests {

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("A value that cannot be large is shown as it is")
    void whenValueCannotBeLargeThenMessageShowsTheValue(String description, Value value) {
        assertThat(ValueKindNames.inMessage(value)).isEqualTo(value.toString());
    }

    static Stream<Arguments> whenValueCannotBeLargeThenMessageShowsTheValue() {
        return Stream.of(arguments("undefined", Value.UNDEFINED), arguments("null", Value.NULL),
                arguments("a Boolean", Value.TRUE), arguments("a number", Value.of(5)),
                arguments("a text", Value.of("text")), arguments("an error", Value.error("failed")));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("An array or an object is named by its kind instead of being repeated")
    void whenValueCanBeLargeThenMessageNamesItsKind(String description, Value value, String kind) {
        assertThat(ValueKindNames.inMessage(value)).isEqualTo(kind);
    }

    static Stream<Arguments> whenValueCanBeLargeThenMessageNamesItsKind() {
        return Stream.of(arguments("an array", Value.ofArray(Value.of(1), Value.of(2)), ValueKindNames.ARRAY),
                arguments("an empty array", Value.EMPTY_ARRAY, ValueKindNames.ARRAY),
                arguments("an object", Value.ofObject(Map.of("key", Value.of("text"))), ValueKindNames.OBJECT),
                arguments("an empty object", Value.EMPTY_OBJECT, ValueKindNames.OBJECT));
    }

}
