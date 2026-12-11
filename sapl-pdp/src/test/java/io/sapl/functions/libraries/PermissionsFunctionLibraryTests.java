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
package io.sapl.functions.libraries;

import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PermissionsFunctionLibrary")
class PermissionsFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new PermissionsFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0} element = {1}")
    @MethodSource("provideArrayElementOutOfLongRangeCases")
    void whenArrayMaskElementIsOutOfLongRangeThenReturnsError(String functionName, String element) {
        val         outOfRange = Value.of(new BigDecimal(element));
        val         masks      = ArrayValue.builder().add(Value.of(1L)).add(outOfRange).build();
        final Value actual     = switch (functionName) {
                               case "combine"    -> PermissionsFunctionLibrary.combine(masks);
                               case "combineAll" -> PermissionsFunctionLibrary.combineAll(masks);
                               default           ->
                                   throw new IllegalArgumentException("Unknown function: " + functionName);
                               };

        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_VALUE_OUT_OF_LONG_RANGE));
    }

    private static Stream<Arguments> provideArrayElementOutOfLongRangeCases() {
        val aboveLongMax = "9223372036854775808";  // Long.MAX_VALUE + 1
        val belowLongMin = "-9223372036854775809"; // Long.MIN_VALUE - 1
        return Stream.of(arguments("combine", aboveLongMax), arguments("combine", belowLongMin),
                arguments("combineAll", aboveLongMax), arguments("combineAll", belowLongMin));
    }

    @Test
    void whenCombineAllWithEmptyArrayThenReturnsError() {
        val emptyArray = ArrayValue.builder().build();
        val actual     = PermissionsFunctionLibrary.combineAll(emptyArray);

        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_CANNOT_COMBINE_EMPTY_ARRAY));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(longs = { -1L, 8L, 10L, 100L })
    void whenUnixModeWithInvalidPermissionThenReturnsError(long invalidValue) {
        val actual = PermissionsFunctionLibrary.unixMode(Value.of(invalidValue), Value.of(5L), Value.of(5L));
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_OWNER_PERMISSIONS_INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(longs = { -1L, -10L, 64L, 65L, 100L })
    void whenBitWithInvalidPositionThenReturnsError(long invalidPosition) {
        val actual = PermissionsFunctionLibrary.bit(Value.of(invalidPosition));
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_BIT_POSITION_INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "5.5", "0.1", "63.9" })
    void whenBitWithFractionalPositionThenReturnsError(String fractionalPosition) {
        val actual = PermissionsFunctionLibrary.bit((NumberValue) Value.of(new BigDecimal(fractionalPosition)));
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_BIT_POSITION_INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "18446744073709551621", "9223372036854775808", "-9223372036854775809" })
    void whenBitWithPositionOutsideLongRangeThenReturnsError(String hugePosition) {
        val actual = PermissionsFunctionLibrary.bit((NumberValue) Value.of(new BigDecimal(hugePosition)));
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_BIT_POSITION_INVALID));
    }

    @Test
    void whenCombineWithNonIntegerElementThenReturnsError() {
        val array  = ArrayValue.builder().add(Value.of("not a number")).build();
        val actual = PermissionsFunctionLibrary.combine(array);
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_MASKS_MUST_BE_NUMBERS));
    }

    @Test
    void whenCombineWithFloatingPointNumberThenReturnsError() {
        val array  = ArrayValue.builder().add(Value.of(3.55)).build();
        val actual = PermissionsFunctionLibrary.combine(array);
        assertThat(actual).isEqualTo(Value.error(PermissionsFunctionLibrary.ERROR_MASKS_MUST_BE_INTEGERS));
    }

}
