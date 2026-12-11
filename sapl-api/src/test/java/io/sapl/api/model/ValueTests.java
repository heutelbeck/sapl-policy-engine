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
package io.sapl.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import lombok.val;

@DisplayName("Value Factory Tests")
class ValueTests {

    @Nested
    @DisplayName("Singleton Factories")
    class SingletonFactoryTests {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("Factory returns the singleton constant")
        void whenFactoryCalledThenReturnsSingletonConstant(String description, Supplier<Value> factory,
                Value expected) {
            assertThat(factory.get()).isSameAs(expected);
        }

        static Stream<Arguments> whenFactoryCalledThenReturnsSingletonConstant() {
            return Stream.of(arguments("of(true) is TRUE", (Supplier<Value>) () -> Value.of(true), Value.TRUE),
                    arguments("of(false) is FALSE", (Supplier<Value>) () -> Value.of(false), Value.FALSE),
                    arguments("of(0L) is ZERO", (Supplier<Value>) () -> Value.of(0L), Value.ZERO),
                    arguments("of(1L) is ONE", (Supplier<Value>) () -> Value.of(1L), Value.ONE),
                    arguments("of(10L) is TEN", (Supplier<Value>) () -> Value.of(10L), Value.TEN),
                    arguments("of(0.0) is ZERO", (Supplier<Value>) () -> Value.of(0.0), Value.ZERO),
                    arguments("of(-0.0) is ZERO", (Supplier<Value>) () -> Value.of(-0.0), Value.ZERO),
                    arguments("of(1.0) is ONE", (Supplier<Value>) () -> Value.of(1.0), Value.ONE),
                    arguments("of(10.0) is TEN", (Supplier<Value>) () -> Value.of(10.0), Value.TEN),
                    arguments("of(BigDecimal.ZERO) is ZERO", (Supplier<Value>) () -> Value.of(BigDecimal.ZERO),
                            Value.ZERO),
                    arguments("of(BigDecimal.ONE) is ONE", (Supplier<Value>) () -> Value.of(BigDecimal.ONE), Value.ONE),
                    arguments("of(BigDecimal.TEN) is TEN", (Supplier<Value>) () -> Value.of(BigDecimal.TEN), Value.TEN),
                    arguments("of(BigDecimal 0) is ZERO", (Supplier<Value>) () -> Value.of(new BigDecimal("0")),
                            Value.ZERO),
                    arguments("of(BigDecimal 0.00) is ZERO", (Supplier<Value>) () -> Value.of(new BigDecimal("0.00")),
                            Value.ZERO),
                    arguments("of(empty string) is EMPTY_TEXT", (Supplier<Value>) () -> Value.of(""), Value.EMPTY_TEXT),
                    arguments("ofArray() is EMPTY_ARRAY", (Supplier<Value>) Value::ofArray, Value.EMPTY_ARRAY),
                    arguments("ofArray(empty list) is EMPTY_ARRAY", (Supplier<Value>) () -> Value.ofArray(List.of()),
                            Value.EMPTY_ARRAY),
                    arguments("ofObject(empty map) is EMPTY_OBJECT", (Supplier<Value>) () -> Value.ofObject(Map.of()),
                            Value.EMPTY_OBJECT));
        }
    }

    @Nested
    @DisplayName("Long Factory")
    class LongFactoryTests {

        @ParameterizedTest
        @DisplayName("of(other values) creates new NumberValue")
        @ValueSource(longs = { 2L, 5L, 42L, 100L, 1000L, -1L, -10L, -100L })
        void whenOfOtherValuesThenCreatesNumberValue(long value) {
            val result = Value.of(value);

            assertThat(result).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(BigDecimal.valueOf(value));
        }

        @Test
        @DisplayName("of(Long.MAX_VALUE) does not overflow")
        void whenOfMaxValueThenDoesNotOverflow() {
            val result = Value.of(Long.MAX_VALUE);

            assertThat(result).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(BigDecimal.valueOf(Long.MAX_VALUE));
        }

        @Test
        @DisplayName("of(Long.MIN_VALUE) does not overflow")
        void whenOfMinValueThenDoesNotOverflow() {
            val result = Value.of(Long.MIN_VALUE);

            assertThat(result).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(BigDecimal.valueOf(Long.MIN_VALUE));
        }

        @Test
        @DisplayName("of(4294967296L) does not truncate to 0")
        void whenOfLargeValueThenDoesNotTruncate() {
            long value  = 4_294_967_296L; // 2^32, would truncate to 0 with (int) cast
            var  result = Value.of(value);

            assertThat(result).isNotSameAs(Value.ZERO);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(new BigDecimal("4294967296"));
        }

        @Test
        @DisplayName("of(4294967297L) does not truncate to 1")
        void whenOfLargeValuePlusOneThenDoesNotTruncate() {
            long value  = 4_294_967_297L; // 2^32 + 1, would truncate to 1 with (int) cast
            var  result = Value.of(value);

            assertThat(result).isNotSameAs(Value.ONE);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(new BigDecimal("4294967297"));
        }
    }

    @Nested
    @DisplayName("Double Factory")
    class DoubleFactoryTests {

        @ParameterizedTest
        @DisplayName("of(other values) creates new NumberValue")
        @ValueSource(doubles = { 1.5, 2.5, 3.7, -1.0, 0.001, 1e10, 1e-10 })
        void whenOfOtherValuesThenCreatesNumberValue(double value) {
            val result = Value.of(value);

            assertThat(result).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(BigDecimal.valueOf(value));
        }

        @Test
        @DisplayName("of(NaN) returns an ErrorValue")
        void whenOfNaNThenErrorValue() {
            assertThat(Value.of(Double.NaN)).isEqualTo(Value.error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_NAN));
        }

        @Test
        @DisplayName("of(POSITIVE_INFINITY) returns an ErrorValue")
        void whenOfPositiveInfinityThenErrorValue() {
            assertThat(Value.of(Double.POSITIVE_INFINITY)).isEqualTo(Value
                    .error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_INFINITE_DOUBLE.formatted(Double.POSITIVE_INFINITY)));
        }

        @Test
        @DisplayName("of(NEGATIVE_INFINITY) returns an ErrorValue")
        void whenOfNegativeInfinityThenErrorValue() {
            assertThat(Value.of(Double.NEGATIVE_INFINITY)).isEqualTo(Value
                    .error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_INFINITE_DOUBLE.formatted(Double.NEGATIVE_INFINITY)));
        }
    }

    @Nested
    @DisplayName("BigDecimal Factory")
    class BigDecimalFactoryTests {

        @ParameterizedTest
        @MethodSource("provideBigDecimalValues")
        @DisplayName("of(other values) creates new NumberValue")
        void whenOfOtherValuesThenCreatesNumberValue(BigDecimal value) {
            val result = Value.of(value);

            assertThat(result).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) result).value()).isEqualByComparingTo(value);
        }

        static Stream<BigDecimal> provideBigDecimalValues() {
            return Stream.of(new BigDecimal("2.5"), new BigDecimal("3.7"), new BigDecimal("-1.5"),
                    new BigDecimal("1000000000000"), new BigDecimal("0.000000001"));
        }

        @Test
        @DisplayName("of(null) throws NullPointerException")
        void whenOfNullThenThrows() {
            assertThatThrownBy(() -> Value.of((BigDecimal) null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("String Factory")
    class StringFactoryTests {

        @ParameterizedTest
        @DisplayName("of(non-empty strings) creates new TextValue")
        @ValueSource(strings = { "hello", "world", "test", " ", "  ", "\t", "\n" })
        void whenOfNonEmptyStringsThenCreatesTextValue(String value) {
            val result = Value.of(value);

            assertThat(result).isInstanceOf(TextValue.class);
            assertThat(((TextValue) result).value()).isEqualTo(value);
        }

        @Test
        @DisplayName("of(null) throws NullPointerException")
        void whenOfNullThenThrows() {
            assertThatThrownBy(() -> Value.of((String) null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("Array Factory")
    class ArrayFactoryTests {

        @Test
        @DisplayName("ofArray(varargs) creates ArrayValue")
        void whenOfArrayVarargsThenCreatesArrayValue() {
            val result = Value.ofArray(Value.of(1), Value.of(2), Value.of(3));

            assertThat(result).isInstanceOf(ArrayValue.class);
            val array = (ArrayValue) result;
            assertThat(array).satisfies(actual -> {
                assertThat(actual).hasSize(3);
                assertThat(actual.get(0)).isEqualTo(Value.of(1));
                assertThat(actual.get(1)).isEqualTo(Value.of(2));
                assertThat(actual.get(2)).isEqualTo(Value.of(3));
            });
        }

        @Test
        @DisplayName("ofArray(list) creates ArrayValue")
        void whenOfArrayListThenCreatesArrayValue() {
            val list   = List.<Value>of(Value.of("a"), Value.of("b"));
            val result = Value.ofArray(list);

            assertThat(result).isInstanceOf(ArrayValue.class);
            val array = (ArrayValue) result;
            assertThat(array).satisfies(actual -> {
                assertThat(actual).hasSize(2);
                assertThat(actual.get(0)).isEqualTo(Value.of("a"));
                assertThat(actual.get(1)).isEqualTo(Value.of("b"));
            });
        }

        @Test
        @DisplayName("ofArray(null list) throws NullPointerException")
        void whenOfArrayNullListThenThrows() {
            assertThatThrownBy(() -> Value.ofArray((List<Value>) null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("Object Factory")
    class ObjectFactoryTests {

        @Test
        @DisplayName("ofObject(map) creates ObjectValue")
        void whenOfObjectMapThenCreatesObjectValue() {
            val map    = Map.<String, Value>of("name", Value.of("Alice"), "age", Value.of(30));
            val result = Value.ofObject(map);

            assertThat(result).isInstanceOf(ObjectValue.class);
            val obj = (ObjectValue) result;
            assertThat(obj).hasSize(2).containsEntry("name", Value.of("Alice")).containsEntry("age", Value.of(30));
        }

        @Test
        @DisplayName("ofObject(null) throws NullPointerException")
        void whenOfObjectNullThenThrows() {
            assertThatThrownBy(() -> Value.ofObject(null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("Error Factory")
    class ErrorFactoryTests {

        @Test
        @DisplayName("error(message) creates ErrorValue")
        void whenErrorWithMessageThenCreatesErrorValue() {
            val result = Value.error("Test error");

            assertThat(result).isInstanceOf(ErrorValue.class);
            val error = (ErrorValue) result;
            assertThat(error).satisfies(actual -> {
                assertThat(actual.message()).isEqualTo("Test error");
                assertThat(actual.cause()).isNull();
            });
        }

        @Test
        @DisplayName("error(message, cause) creates ErrorValue")
        void whenErrorWithMessageAndCauseThenCreatesErrorValue() {
            val cause  = new RuntimeException("Cause");
            val result = Value.error("Test error", cause);

            assertThat(result).isInstanceOf(ErrorValue.class);
            val error = (ErrorValue) result;
            assertThat(error).satisfies(actual -> {
                assertThat(actual.message()).isEqualTo("Test error");
                assertThat(actual.cause()).isSameAs(cause);
            });
        }

        @Test
        @DisplayName("error(cause) creates ErrorValue with cause message")
        void whenErrorWithCauseThenCreatesErrorValue() {
            val cause  = new RuntimeException("Cause message");
            val result = Value.error(cause);

            assertThat(result).isInstanceOf(ErrorValue.class);
            val error = (ErrorValue) result;
            assertThat(error).satisfies(actual -> {
                assertThat(actual.message()).isEqualTo("Cause message");
                assertThat(actual.cause()).isSameAs(cause);
            });
        }

        @Test
        @DisplayName("error(null message) throws NullPointerException")
        void whenErrorNullMessageThenThrows() {
            assertThatThrownBy(() -> Value.error((String) null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("error(null cause) throws NullPointerException")
        void whenErrorNullCauseThenThrows() {
            assertThatThrownBy(() -> Value.error((Throwable) null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("Factory Edge Cases")
    class FactoryEdgeCasesTests {

        @Test
        @DisplayName("ofArray with varargs consistency")
        void whenOfArrayVarargsThenConsistentEquality() {
            val v1 = Value.ofArray(Value.of(1), Value.of(2));
            val v2 = Value.ofArray(Value.of(1), Value.of(2));

            assertThat(v1).isEqualTo(v2);
        }

        @Test
        @DisplayName("ofObject creates defensive copy")
        void whenOfObjectThenCreatesDefensiveCopy() {
            val mutableMap = new HashMap<String, Value>();
            mutableMap.put("key", Value.of(1));

            val obj = Value.ofObject(mutableMap);
            mutableMap.put("key2", Value.of(2));

            assertThat(((ObjectValue) obj)).hasSize(1);
        }

        @Test
        @DisplayName("Factory methods return appropriate types")
        void whenFactoryMethodsThenReturnAppropriateTypes() {
            assertThat(Value.of(true)).isInstanceOf(BooleanValue.class);
            assertThat(Value.of(1L)).isInstanceOf(NumberValue.class);
            assertThat(Value.of(1.5)).isInstanceOf(NumberValue.class);
            assertThat(Value.of(BigDecimal.ONE)).isInstanceOf(NumberValue.class);
            assertThat(Value.of("text")).isInstanceOf(TextValue.class);
            assertThat(Value.ofArray()).isInstanceOf(ArrayValue.class);
            assertThat(Value.ofObject(Map.of())).isInstanceOf(ObjectValue.class);
            assertThat(Value.error("error")).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("BigDecimal with different scales but same value are equal")
        void whenBigDecimalDifferentScalesThenEqual() {
            val v1 = Value.of(new BigDecimal("1.0"));
            val v2 = Value.of(new BigDecimal("1.00"));

            assertThat(v1).isEqualTo(v2);
        }

        @Test
        @DisplayName("Long values beyond int range")
        void whenLongValuesBeyondIntRangeThenHandledCorrectly() {
            long large = 10_000_000_000L; // Beyond int range
            var  value = Value.of(large);

            assertThat(value).isInstanceOf(NumberValue.class);
            val numValue = (NumberValue) value;
            assertThat(numValue.value()).isEqualByComparingTo(BigDecimal.valueOf(large));
        }

        @Test
        @DisplayName("Array with mixed value types")
        void whenArrayWithMixedTypesThenCreatesCorrectly() {
            val array = Value.ofArray(Value.of(1), Value.of("text"), Value.of(true), Value.NULL, Value.UNDEFINED);

            assertThat(array).isInstanceOf(ArrayValue.class);
            assertThat((ArrayValue) array).hasSize(5);
        }

        @Test
        @DisplayName("Object with all value types")
        void whenObjectWithAllTypesThenCreatesCorrectly() {
            val obj = Value.ofObject(Map.of("number", Value.of(1), "text", Value.of("hello"), "bool", Value.of(true),
                    "null", Value.NULL));

            assertThat(obj).isInstanceOf(ObjectValue.class);
            assertThat((ObjectValue) obj).hasSize(4);
        }

        @Test
        @DisplayName("Error factory with null cause is allowed")
        void whenErrorFactoryNullCauseThenAllowed() {
            val error = Value.error("message", (Throwable) null);

            assertThat(error).isInstanceOf(ErrorValue.class);
            val errorValue = (ErrorValue) error;
            assertThat(errorValue).satisfies(actual -> {
                assertThat(actual.message()).isEqualTo("message");
                assertThat(actual.cause()).isNull();
            });
        }
    }

}
