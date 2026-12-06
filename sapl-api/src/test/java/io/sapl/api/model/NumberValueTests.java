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

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("NumberValue Tests")
class NumberValueTests {

    @ParameterizedTest(name = "NumberValue({0}) construction")
    @MethodSource
    @DisplayName("Constructor creates value correctly")
    void whenConstructedThenCreatesValue(BigDecimal number) {
        val value = new NumberValue(number);

        assertThat(value.value()).isEqualByComparingTo(number);
    }

    static Stream<Arguments> whenConstructedThenCreatesValue() {
        return Stream.of(arguments(BigDecimal.ZERO), arguments(BigDecimal.ONE), arguments(new BigDecimal("3.41")),
                arguments(new BigDecimal("-100")));
    }

    @ParameterizedTest(name = "{0} negated is {1}")
    @CsvSource({ "0, 0", "5, -5", "-5, 5", "2.50, -2.50", "-9223372036854775808, 9223372036854775808",
            "9223372036854775808, -9223372036854775808", "9223372036854775808.0, -9223372036854775808", "1E+30, -1E+30",
            "-1.5E-7, 1.5E-7" })
    @DisplayName("a negated number has the opposite sign, its scale, and one form within 64 bits")
    void whenNumberIsNegatedThenOnlyItsSignChanges(String number, String negated) {
        assertThat(new NumberValue(new BigDecimal(number)).negated().value()).isEqualTo(new BigDecimal(negated));
    }

    @Test
    @DisplayName("Constructor with null throws NullPointerException")
    void whenConstructedWithNullValueThenThrows() {
        assertThatThrownBy(() -> new NumberValue(null)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest(name = "Value.of({0}L) returns singleton")
    @ValueSource(longs = { 0, 1, 10 })
    @DisplayName("Factory with singleton values returns singleton")
    void whenFactoryLongCalledWithSingletonValueThenReturnsSingleton(long value) {
        Value expected = switch ((int) value) {
        case 0  -> Value.ZERO;
        case 1  -> Value.ONE;
        case 10 -> Value.TEN;
        default -> throw new IllegalArgumentException();
        };

        assertThat(Value.of(value)).isSameAs(expected);
    }

    @ParameterizedTest(name = "Value.of({0}) returns singleton")
    @ValueSource(doubles = { 0.0, 1.0, 10.0 })
    @DisplayName("Factory with double singleton values returns singleton")
    void whenFactoryDoubleCalledWithSingletonValueThenReturnsSingleton(double value) {
        Value expected = switch ((int) value) {
        case 0  -> Value.ZERO;
        case 1  -> Value.ONE;
        case 10 -> Value.TEN;
        default -> throw new IllegalArgumentException();
        };

        assertThat(Value.of(value)).isSameAs(expected);
    }

    @Test
    @DisplayName("Factory with BigDecimal singletons returns singleton")
    void whenFactoryBigDecimalCalledWithSingletonValueThenReturnsSingleton() {
        assertThat(Value.of(BigDecimal.ZERO)).isSameAs(Value.ZERO);
        assertThat(Value.of(BigDecimal.ONE)).isSameAs(Value.ONE);
        assertThat(Value.of(BigDecimal.TEN)).isSameAs(Value.TEN);
    }

    @Test
    @DisplayName("Factory with NaN returns an ErrorValue")
    void whenFactoryDoubleCalledWithNaNThenErrorValue() {
        assertThat(Value.of(Double.NaN)).isEqualTo(Value.error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_NAN));
    }

    @ParameterizedTest(name = "Value.of({0}) returns an ErrorValue")
    @ValueSource(doubles = { Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY })
    @DisplayName("Factory with infinity returns an ErrorValue")
    void whenFactoryDoubleCalledWithInfinityThenErrorValue(double value) {
        assertThat(Value.of(value))
                .isEqualTo(Value.error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_INFINITE_DOUBLE.formatted(value)));
    }

    @ParameterizedTest(name = "{0} equals {1} numerically")
    @MethodSource
    @DisplayName("Numerically equal values are equal")
    void whenComparedNumericallyThenEqualValuesAreEqual(BigDecimal value1, BigDecimal value2) {
        val num1 = new NumberValue(value1);
        val num2 = new NumberValue(value2);

        assertThat(num1).isEqualTo(num2).hasSameHashCodeAs(num2);
    }

    static Stream<Arguments> whenComparedNumericallyThenEqualValuesAreEqual() {
        return Stream.of(arguments(new BigDecimal("1"), new BigDecimal("1.0")),
                arguments(new BigDecimal("10"), new BigDecimal("10.00")),
                arguments(new BigDecimal("0"), new BigDecimal("0.0")),
                arguments(new BigDecimal("-0.0"), new BigDecimal("0.0")),
                arguments(new BigDecimal("100"), new BigDecimal("100.000")),
                arguments(new BigDecimal("1E+3"), new BigDecimal("1000")));
    }

    @Test
    @DisplayName("Different values have different hashCodes")
    void whenEqualsAndHashCodeComparedThenDifferForDifferentValues() {
        val one = new NumberValue(BigDecimal.ONE);
        val ten = new NumberValue(BigDecimal.TEN);

        assertThat(one).isNotEqualTo(ten).doesNotHaveSameHashCodeAs(ten);
    }

    @ParameterizedTest(name = "{0} toString()={1}")
    @MethodSource
    @DisplayName("toString() shows value")
    void whenToStringCalledThenShowsValue(BigDecimal number, String expected) {
        val value = new NumberValue(number);

        assertThat(value).hasToString(expected);
    }

    static Stream<Arguments> whenToStringCalledThenShowsValue() {
        return Stream.of(arguments(new BigDecimal("3.41"), "3.41"), arguments(BigDecimal.ZERO, "0"),
                arguments(new BigDecimal("-5"), "-5"));
    }

    @ParameterizedTest(name = "{0} is written as {1}")
    @CsvSource(textBlock = """
            5.0,                      5
            1E+3,                     1000
            -0.0,                     0
            0E+5,                     0
            12.50,                    12.5
            150E-2,                   1.5
            0.5,                      0.5
            0.00000100,               0.000001
            1E-7,                     1E-7
            -1.50E-7,                 -1.5E-7
            9.223372036854775808E+19, 92233720368547758080
            1E+20,                    100000000000000000000
            999999999999999999999,    999999999999999999999
            1E+21,                    1E+21
            1000000000000000000001,   1.000000000000000000001E+21
            -1.2300E+21,              -1.23E+21
            """)
    @DisplayName("numbers have an exact text independent of scale")
    void whenWrittenAsTextThenTheExactValueDeterminesTheNotation(String number, String text) {
        val value = new NumberValue(new BigDecimal(number));
        assertThat(value).hasToString(text);
        assertThat(new NumberValue(new BigDecimal(text))).isEqualTo(value);
    }

    @Test
    @DisplayName("Very large BigDecimal is handled correctly")
    void whenVeryLargeBigDecimalUsedThenHandlesCorrectly() {
        val huge  = new BigDecimal("1" + "0".repeat(1000));
        val value = new NumberValue(huge);

        assertThat(value.value()).isEqualByComparingTo(huge);
    }

    @Test
    @DisplayName("Very small BigDecimal is handled correctly")
    void whenVerySmallBigDecimalUsedThenHandlesCorrectly() {
        val tiny  = new BigDecimal("0." + "0".repeat(999) + "1");
        val value = new NumberValue(tiny);

        assertThat(value.value()).isEqualByComparingTo(tiny);
    }

    @Test
    @DisplayName("Pattern matching extracts value correctly")
    void whenPatternMatchingUsedThenExtractsValueCorrectly() {
        Value accessLevel = Value.of(3);

        assertThat(accessLevel).isInstanceOf(NumberValue.class);
        if (accessLevel instanceof NumberValue(BigDecimal level)) {
            assertThat(level).isEqualByComparingTo(BigDecimal.valueOf(3));
        }
    }

    @Test
    @DisplayName("Constants have expected types")
    void whenConstantsCheckedThenHaveExpectedTypes() {
        assertThat(Value.ZERO).isInstanceOf(NumberValue.class);
        assertThat(Value.ONE).isInstanceOf(NumberValue.class);
        assertThat(Value.TEN).isInstanceOf(NumberValue.class);
    }

    // HASH CONTRACT AND EDGE CASES

    @ParameterizedTest(name = "Zero with scale {0} hashes identically")
    @MethodSource
    @DisplayName("Zero with different scales has same hashCode")
    void whenZeroWithDifferentScaleThenHashesIdentically(int scale) {
        val zero1 = new NumberValue(BigDecimal.ZERO);
        val zero2 = new NumberValue(BigDecimal.ZERO.setScale(scale));
        val zero3 = new NumberValue(new BigDecimal(BigInteger.ZERO, scale));

        assertThat(zero1).satisfies(actual -> {
            assertThat(actual).isEqualTo(zero2).isEqualTo(zero3);
            assertThat(actual.hashCode()).isEqualTo(zero2.hashCode()).isEqualTo(zero3.hashCode());
        });
    }

    static Stream<Integer> whenZeroWithDifferentScaleThenHashesIdentically() {
        return Stream.of(0, 1, 2, 5, 10, 100, -1, -2, -10);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithoutRepresentation")
    @DisplayName("a number without representation in the value model is refused by the constructor")
    void whenConstructedWithNumberWithoutRepresentationThenIllegalArgument(String description, BigDecimal number) {
        assertThatThrownBy(() -> new NumberValue(number)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(NumberValueLimits.ERROR_NUMBER_OUT_OF_BOUNDS);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithoutRepresentation")
    @DisplayName("a number without representation in the value model is an error of the factory")
    void whenFactoryCalledWithNumberWithoutRepresentationThenErrorValue(String description, BigDecimal number) {
        assertThat(Value.of(number)).isEqualTo(Value.error(NumberValueLimits.ERROR_NUMBER_OUT_OF_BOUNDS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersToFit")
    @DisplayName("a number held beyond the limits is stored as the same value within them")
    void whenConstructedWithNumberBeyondTheLimitsThenStoredWithinThem(String description, BigDecimal number) {
        assertThat(new NumberValue(number).value()).isEqualByComparingTo(number).satisfies(stored -> {
            assertThat(stored.precision()).isLessThanOrEqualTo(NumberValueLimits.MAX_DIGITS);
            assertThat(Math.abs(stored.scale())).isLessThanOrEqualTo(NumberValueLimits.MAX_SCALE);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.sapl.api.model.NumberValueLimitsTests#numbersWithinLimits")
    @DisplayName("a number within the limits is stored as it is held")
    void whenConstructedWithNumberWithinTheLimitsThenStoredAsHeld(String description, BigDecimal number) {
        assertThat(new NumberValue(number).value()).isSameAs(number);
    }

    @Test
    @DisplayName("Common values have distinct hashes")
    void whenCommonValuesHashedThenHaveDistinctHashes() {
        val values = Stream
                .of(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("0.1"), new BigDecimal("0.01"),
                        new BigDecimal("-1"), new BigDecimal("100"), new BigDecimal("1000"))
                .map(NumberValue::new).toList();

        val hashes = values.stream().map(NumberValue::hashCode).distinct().count();

        assertThat(hashes).isEqualTo(values.size());
    }

    @ParameterizedTest(name = "Powers of 10: {0} equals {1}")
    @MethodSource
    @DisplayName("Powers of 10 hash consistently")
    void whenPowersOfTenThenHashConsistently(String decimalNotation, String exponentialNotation) {
        val decimal     = new NumberValue(new BigDecimal(decimalNotation));
        val exponential = new NumberValue(new BigDecimal(exponentialNotation));

        assertThat(decimal).isEqualTo(exponential).hasSameHashCodeAs(exponential);
    }

    static Stream<Arguments> whenPowersOfTenThenHashConsistently() {
        return Stream.of(arguments("10", "1E1"), arguments("100", "1E2"), arguments("1000", "1E3"),
                arguments("0.1", "1E-1"), arguments("0.01", "1E-2"), arguments("0.001", "1E-3"));
    }

    @Test
    @DisplayName("Zero hash uses fast path")
    void whenZeroHashedThenUsesFastPath() {
        val zero         = new NumberValue(BigDecimal.ZERO);
        val expectedHash = BigDecimal.ZERO.hashCode();

        assertThat(zero.hashCode()).isEqualTo(expectedHash);
    }

    @ParameterizedTest(name = "JSON number: {0}")
    @MethodSource
    @DisplayName("Typical JSON numbers hash correctly")
    void whenTypicalJsonNumbersHashedThenHashCorrectly(String jsonValue) {
        val value1 = new NumberValue(new BigDecimal(jsonValue));
        val value2 = new NumberValue(new BigDecimal(jsonValue));

        assertThat(value1).hasSameHashCodeAs(value2);
    }

    static Stream<String> whenTypicalJsonNumbersHashedThenHashCorrectly() {
        return Stream.of("0", "1", "-1", "0.5", "1.5", "10.5", "123.456", "-789.012", "1000000", "0.000001",
                "3.41159265", "2.71828182");
    }

    @Test
    @DisplayName("High precision values compare correctly")
    void whenHighPrecisionValuesComparedThenPrecisionPreservedInHash() {
        val highPrecision = new BigDecimal("1.23456789012345678901234567890");
        val rounded       = new BigDecimal("1.23456789012345678901234567891");

        val num1 = new NumberValue(highPrecision);
        val num2 = new NumberValue(rounded);

        assertThat(num1).isNotEqualTo(num2);
    }

    @Test
    @DisplayName("NumberValue is not equal to other value types")
    void whenComparedToOtherValueTypesThenNotEqual() {
        val number = Value.of(42);

        assertThat(number).isNotEqualTo(Value.of("42")).isNotEqualTo(Value.TRUE).isNotEqualTo(Value.NULL);
    }
}
