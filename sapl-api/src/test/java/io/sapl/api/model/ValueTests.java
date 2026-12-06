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

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import lombok.val;

@DisplayName("Value Factory Tests")
class ValueTests {

    @Nested
    @DisplayName("Boolean Factory")
    class BooleanFactoryTests {

        @Test
        @DisplayName("of(true) returns TRUE singleton")
        void whenOfTrueThenReturnsSingleton() {
            val result = Value.of(true);

            assertThat(result).isSameAs(Value.TRUE).isInstanceOf(BooleanValue.class);
        }

        @Test
        @DisplayName("of(false) returns FALSE singleton")
        void whenOfFalseThenReturnsSingleton() {
            val result = Value.of(false);

            assertThat(result).isSameAs(Value.FALSE).isInstanceOf(BooleanValue.class);
        }

        @Test
        @DisplayName("Multiple calls return same singleton")
        void whenMultipleCallsThenReturnSameSingleton() {
            assertThat(Value.of(true)).isSameAs(Value.of(true));
            assertThat(Value.of(false)).isSameAs(Value.of(false));
        }
    }

    @Nested
    @DisplayName("Long Factory")
    class LongFactoryTests {

        @Test
        @DisplayName("of(0L) returns ZERO singleton")
        void whenOfZeroThenReturnsSingleton() {
            val result = Value.of(0L);

            assertThat(result).isSameAs(Value.ZERO);
        }

        @Test
        @DisplayName("of(1L) returns ONE singleton")
        void whenOfOneThenReturnsSingleton() {
            val result = Value.of(1L);

            assertThat(result).isSameAs(Value.ONE);
        }

        @Test
        @DisplayName("of(10L) returns TEN singleton")
        void whenOfTenThenReturnsSingleton() {
            val result = Value.of(10L);

            assertThat(result).isSameAs(Value.TEN);
        }

        @ParameterizedTest
        @ValueSource(longs = { 2L, 5L, 42L, 100L, 1000L, -1L, -10L, -100L })
        @DisplayName("of(other values) creates new NumberValue")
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
        @ValueSource(doubles = { 0.0, -0.0 })
        @DisplayName("of(0.0 variants) returns ZERO singleton")
        void whenOfZeroThenReturnsSingleton(double value) {
            val result = Value.of(value);

            assertThat(result).isSameAs(Value.ZERO);
        }

        @Test
        @DisplayName("of(1.0) returns ONE singleton")
        void whenOfOneThenReturnsSingleton() {
            val result = Value.of(1.0);

            assertThat(result).isSameAs(Value.ONE);
        }

        @Test
        @DisplayName("of(10.0) returns TEN singleton")
        void whenOfTenThenReturnsSingleton() {
            val result = Value.of(10.0);

            assertThat(result).isSameAs(Value.TEN);
        }

        @ParameterizedTest
        @ValueSource(doubles = { 1.5, 2.5, 3.7, -1.0, 0.001, 1e10, 1e-10 })
        @DisplayName("of(other values) creates new NumberValue")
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

        @Test
        @DisplayName("of(BigDecimal.ZERO) returns ZERO singleton")
        void whenOfZeroThenReturnsSingleton() {
            val result = Value.of(BigDecimal.ZERO);

            assertThat(result).isSameAs(Value.ZERO);
        }

        @Test
        @DisplayName("of(BigDecimal.ONE) returns ONE singleton")
        void whenOfOneThenReturnsSingleton() {
            val result = Value.of(BigDecimal.ONE);

            assertThat(result).isSameAs(Value.ONE);
        }

        @Test
        @DisplayName("of(BigDecimal.TEN) returns TEN singleton")
        void whenOfTenThenReturnsSingleton() {
            val result = Value.of(BigDecimal.TEN);

            assertThat(result).isSameAs(Value.TEN);
        }

        @Test
        @DisplayName("of(new BigDecimal(0)) returns ZERO singleton")
        void whenOfNewZeroThenReturnsSingleton() {
            val result = Value.of(new BigDecimal("0"));

            assertThat(result).isSameAs(Value.ZERO);
        }

        @Test
        @DisplayName("of(new BigDecimal(0.00)) returns ZERO singleton")
        void whenOfZeroWithScaleThenReturnsSingleton() {
            val result = Value.of(new BigDecimal("0.00"));

            assertThat(result).isSameAs(Value.ZERO);
        }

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

        @Test
        @DisplayName("of(empty string) returns EMPTY_TEXT singleton")
        void whenOfEmptyStringThenReturnsSingleton() {
            val result = Value.of("");

            assertThat(result).isSameAs(Value.EMPTY_TEXT);
        }

        @ParameterizedTest
        @ValueSource(strings = { "hello", "world", "test", " ", "  ", "\t", "\n" })
        @DisplayName("of(non-empty strings) creates new TextValue")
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
        @DisplayName("ofArray() with no args returns EMPTY_ARRAY singleton")
        void whenOfArrayNoArgsThenReturnsSingleton() {
            val result = Value.ofArray();

            assertThat(result).isSameAs(Value.EMPTY_ARRAY);
        }

        @Test
        @DisplayName("ofArray(empty list) returns EMPTY_ARRAY singleton")
        void whenOfArrayEmptyListThenReturnsSingleton() {
            val result = Value.ofArray(List.of());

            assertThat(result).isSameAs(Value.EMPTY_ARRAY);
        }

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
        @DisplayName("ofObject(empty map) returns EMPTY_OBJECT singleton")
        void whenOfObjectEmptyMapThenReturnsSingleton() {
            val result = Value.ofObject(Map.of());

            assertThat(result).isSameAs(Value.EMPTY_OBJECT);
        }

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
    @DisplayName("Constants")
    class ConstantsTests {

        @Test
        @DisplayName("TRUE is BooleanValue(true)")
        void whenTrueConstantThenIsBooleanValue() {
            assertThat(Value.TRUE).isInstanceOf(BooleanValue.class);
            assertThat(((BooleanValue) Value.TRUE).value()).isTrue();
        }

        @Test
        @DisplayName("FALSE is BooleanValue(false)")
        void whenFalseConstantThenIsBooleanValue() {
            assertThat(Value.FALSE).isInstanceOf(BooleanValue.class);
            assertThat(((BooleanValue) Value.FALSE).value()).isFalse();
        }

        @Test
        @DisplayName("NULL is NullValue")
        void whenNullConstantThenIsNullValue() {
            assertThat(Value.NULL).isInstanceOf(NullValue.class);
        }

        @Test
        @DisplayName("UNDEFINED is UndefinedValue")
        void whenUndefinedConstantThenIsUndefinedValue() {
            assertThat(Value.UNDEFINED).isInstanceOf(UndefinedValue.class);
        }

        @Test
        @DisplayName("ZERO is NumberValue(0)")
        void whenZeroConstantThenIsNumberValue() {
            assertThat(Value.ZERO).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) Value.ZERO).value()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        @DisplayName("ONE is NumberValue(1)")
        void whenOneConstantThenIsNumberValue() {
            assertThat(Value.ONE).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) Value.ONE).value()).isEqualByComparingTo(BigDecimal.ONE);
        }

        @Test
        @DisplayName("TEN is NumberValue(10)")
        void whenTenConstantThenIsNumberValue() {
            assertThat(Value.TEN).isInstanceOf(NumberValue.class);
            assertThat(((NumberValue) Value.TEN).value()).isEqualByComparingTo(BigDecimal.TEN);
        }

        @Test
        @DisplayName("EMPTY_ARRAY is empty ArrayValue")
        void whenEmptyArrayConstantThenIsEmptyArrayValue() {
            assertThat(Value.EMPTY_ARRAY).isInstanceOf(ArrayValue.class).isEmpty();
        }

        @Test
        @DisplayName("EMPTY_OBJECT is empty ObjectValue")
        void whenEmptyObjectConstantThenIsEmptyObjectValue() {
            assertThat(Value.EMPTY_OBJECT).isInstanceOf(ObjectValue.class).isEmpty();
        }

        @Test
        @DisplayName("EMPTY_TEXT is empty TextValue")
        void whenEmptyTextConstantThenIsEmptyTextValue() {
            assertThat(Value.EMPTY_TEXT).isInstanceOf(TextValue.class);
            assertThat(((TextValue) Value.EMPTY_TEXT).value()).isEmpty();
        }
    }

    @Nested
    @DisplayName("Pattern Matching Examples")
    class PatternMatchingTests {

        @Test
        @DisplayName("Pattern matching for policy decision")
        void whenPatternMatchingPolicyDecisionThenReturnsCorrectDecision() {
            Value policyResult = Value.of(true);

            val decision = switch (policyResult) {
            case BooleanValue(boolean allowed) -> allowed ? "PERMIT" : "DENY";
            case ErrorValue ignore             -> "INDETERMINATE";
            case UndefinedValue ignore         -> "NOT_APPLICABLE";
            default                            -> "INDETERMINATE";
            };

            assertThat(decision).isEqualTo("PERMIT");
        }

        @Test
        @DisplayName("Pattern matching with guards for access control")
        void whenPatternMatchingWithGuardsThenReturnsCorrectAccess() {
            val clearanceLevel = Value.of(7);

            val access = switch (clearanceLevel) {
            case NumberValue(BigDecimal level) when level.compareTo(BigDecimal.valueOf(10)) >= 0 -> "TOP SECRET";
            case NumberValue(BigDecimal level) when level.compareTo(BigDecimal.valueOf(5)) >= 0  -> "SECRET";
            case NumberValue(BigDecimal level) when level.compareTo(BigDecimal.ZERO) > 0         -> "CONFIDENTIAL";
            default                                                                              -> "PUBLIC";
            };

            assertThat(access).isEqualTo("SECRET");
        }

        @Test
        @DisplayName("Pattern matching for attribute extraction")
        void whenPatternMatchingAttributeExtractionThenExtractsCorrectly() {
            Value user = Value.ofObject(Map.of("name", Value.of("alice"), "role", Value.of("admin")));

            boolean isAdmin = switch (user) {
            case ObjectValue obj -> {
                val role = obj.get("role");
                yield role instanceof TextValue(String r) && "admin".equals(r);
            }
            default              -> false;
            };

            assertThat(isAdmin).isTrue();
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
        @DisplayName("Singleton constants are consistent")
        void whenSingletonConstantsThenConsistent() {
            assertThat(Value.of(true)).isSameAs(Value.TRUE);
            assertThat(Value.of(false)).isSameAs(Value.FALSE);
            assertThat(Value.of(0L)).isSameAs(Value.ZERO);
            assertThat(Value.of(1L)).isSameAs(Value.ONE);
            assertThat(Value.of(10L)).isSameAs(Value.TEN);
            assertThat(Value.of("")).isSameAs(Value.EMPTY_TEXT);
            assertThat(Value.ofArray()).isSameAs(Value.EMPTY_ARRAY);
            assertThat(Value.ofObject(Map.of())).isSameAs(Value.EMPTY_OBJECT);
        }

        @Test
        @DisplayName("Double zero variants return same singleton")
        void whenDoubleZeroVariantsThenReturnSameSingleton() {
            assertThat(Value.of(0.0)).isSameAs(Value.ZERO);
            assertThat(Value.of(-0.0)).isSameAs(Value.ZERO);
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
