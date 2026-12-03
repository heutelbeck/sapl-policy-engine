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

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("NumberValue Tests")
class NumberValueTests {

    @ParameterizedTest(name = "NumberValue({0}) construction")
    @MethodSource
    @DisplayName("Constructor creates value correctly")
    void when_constructed_then_createsValue(BigDecimal number) {
        var value = new NumberValue(number);

        assertThat(value.value()).isEqualByComparingTo(number);
    }

    static Stream<Arguments> when_constructed_then_createsValue() {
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
    void when_constructedWithNullValue_then_throws() {
        assertThatThrownBy(() -> new NumberValue(null)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest(name = "Value.of({0}L) returns singleton")
    @ValueSource(longs = { 0, 1, 10 })
    @DisplayName("Factory with singleton values returns singleton")
    void when_factoryLongCalledWithSingletonValue_then_returnsSingleton(long value) {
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
    void when_factoryDoubleCalledWithSingletonValue_then_returnsSingleton(double value) {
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
    void when_factoryBigDecimalCalledWithSingletonValue_then_returnsSingleton() {
        assertThat(Value.of(BigDecimal.ZERO)).isSameAs(Value.ZERO);
        assertThat(Value.of(BigDecimal.ONE)).isSameAs(Value.ONE);
        assertThat(Value.of(BigDecimal.TEN)).isSameAs(Value.TEN);
    }

    @Test
    @DisplayName("Factory with NaN returns an ErrorValue")
    void when_factoryDoubleCalledWithNaN_then_errorValue() {
        assertThat(Value.of(Double.NaN)).isEqualTo(Value.error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_NAN));
    }

    @ParameterizedTest(name = "Value.of({0}) returns an ErrorValue")
    @ValueSource(doubles = { Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY })
    @DisplayName("Factory with infinity returns an ErrorValue")
    void when_factoryDoubleCalledWithInfinity_then_errorValue(double value) {
        assertThat(Value.of(value))
                .isEqualTo(Value.error(Value.ERROR_CANNOT_CREATE_VALUE_FROM_INFINITE_DOUBLE.formatted(value)));
    }

    @ParameterizedTest(name = "{0} equals {1} numerically")
    @MethodSource
    @DisplayName("Numerically equal values are equal")
    void when_comparedNumerically_then_equalValuesAreEqual(BigDecimal value1, BigDecimal value2) {
        var num1 = new NumberValue(value1);
        var num2 = new NumberValue(value2);

        assertThat(num1).isEqualTo(num2).hasSameHashCodeAs(num2);
    }

    static Stream<Arguments> when_comparedNumerically_then_equalValuesAreEqual() {
        return Stream.of(arguments(new BigDecimal("1"), new BigDecimal("1.0")),
                arguments(new BigDecimal("10"), new BigDecimal("10.00")),
                arguments(new BigDecimal("0"), new BigDecimal("0.0")),
                arguments(new BigDecimal("-0.0"), new BigDecimal("0.0")),
                arguments(new BigDecimal("100"), new BigDecimal("100.000")),
                arguments(new BigDecimal("1E+3"), new BigDecimal("1000")));
    }

    @Test
    @DisplayName("Different values have different hashCodes")
    void when_equalsAndHashCodeCompared_then_differForDifferentValues() {
        var one = new NumberValue(BigDecimal.ONE);
        var ten = new NumberValue(BigDecimal.TEN);

        assertThat(one).isNotEqualTo(ten).doesNotHaveSameHashCodeAs(ten);
    }

    @ParameterizedTest(name = "{0} toString()={1}")
    @MethodSource
    @DisplayName("toString() shows value")
    void when_toStringCalled_then_showsValue(BigDecimal number, String expected) {
        var value = new NumberValue(number);

        assertThat(value).hasToString(expected);
    }

    static Stream<Arguments> when_toStringCalled_then_showsValue() {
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
    void when_veryLargeBigDecimalUsed_then_handlesCorrectly() {
        var huge  = new BigDecimal("1" + "0".repeat(1000));
        var value = new NumberValue(huge);

        assertThat(value.value()).isEqualByComparingTo(huge);
    }

    @Test
    @DisplayName("Very small BigDecimal is handled correctly")
    void when_verySmallBigDecimalUsed_then_handlesCorrectly() {
        var tiny  = new BigDecimal("0." + "0".repeat(999) + "1");
        var value = new NumberValue(tiny);

        assertThat(value.value()).isEqualByComparingTo(tiny);
    }

    @Test
    @DisplayName("Pattern matching extracts value correctly")
    void when_patternMatchingUsed_then_extractsValueCorrectly() {
        Value accessLevel = Value.of(3);

        assertThat(accessLevel).isInstanceOf(NumberValue.class);
        if (accessLevel instanceof NumberValue(BigDecimal level)) {
            assertThat(level).isEqualByComparingTo(BigDecimal.valueOf(3));
        }
    }

    @Test
    @DisplayName("Constants have expected types")
    void when_constantsChecked_then_haveExpectedTypes() {
        assertThat(Value.ZERO).isInstanceOf(NumberValue.class);
        assertThat(Value.ONE).isInstanceOf(NumberValue.class);
        assertThat(Value.TEN).isInstanceOf(NumberValue.class);
    }

    // HASH CONTRACT AND EDGE CASES

    @ParameterizedTest(name = "Zero with scale {0} hashes identically")
    @MethodSource
    @DisplayName("Zero with different scales has same hashCode")
    void when_zeroWithDifferentScale_then_hashesIdentically(int scale) {
        var zero1 = new NumberValue(BigDecimal.ZERO);
        var zero2 = new NumberValue(BigDecimal.ZERO.setScale(scale));
        var zero3 = new NumberValue(new BigDecimal(BigInteger.ZERO, scale));

        assertThat(zero1).isEqualTo(zero2).isEqualTo(zero3);
        assertThat(zero1.hashCode()).isEqualTo(zero2.hashCode()).isEqualTo(zero3.hashCode());
    }

    static Stream<Integer> when_zeroWithDifferentScale_then_hashesIdentically() {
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
    void when_commonValuesHashed_then_haveDistinctHashes() {
        var values = Stream
                .of(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("0.1"), new BigDecimal("0.01"),
                        new BigDecimal("-1"), new BigDecimal("100"), new BigDecimal("1000"))
                .map(NumberValue::new).toList();

        var hashes = values.stream().map(NumberValue::hashCode).distinct().count();

        assertThat(hashes).isEqualTo(values.size());
    }

    @ParameterizedTest(name = "Powers of 10: {0} equals {1}")
    @MethodSource
    @DisplayName("Powers of 10 hash consistently")
    void when_powersOfTen_then_hashConsistently(String decimalNotation, String exponentialNotation) {
        var decimal     = new NumberValue(new BigDecimal(decimalNotation));
        var exponential = new NumberValue(new BigDecimal(exponentialNotation));

        assertThat(decimal).isEqualTo(exponential).hasSameHashCodeAs(exponential);
    }

    static Stream<Arguments> when_powersOfTen_then_hashConsistently() {
        return Stream.of(arguments("10", "1E1"), arguments("100", "1E2"), arguments("1000", "1E3"),
                arguments("0.1", "1E-1"), arguments("0.01", "1E-2"), arguments("0.001", "1E-3"));
    }

    @Test
    @DisplayName("Zero hash uses fast path")
    void when_zeroHashed_then_usesFastPath() {
        var zero         = new NumberValue(BigDecimal.ZERO);
        var expectedHash = BigDecimal.ZERO.hashCode();

        assertThat(zero.hashCode()).isEqualTo(expectedHash);
    }

    @ParameterizedTest(name = "JSON number: {0}")
    @MethodSource
    @DisplayName("Typical JSON numbers hash correctly")
    void when_typicalJsonNumbersHashed_then_hashCorrectly(String jsonValue) {
        var value1 = new NumberValue(new BigDecimal(jsonValue));
        var value2 = new NumberValue(new BigDecimal(jsonValue));

        assertThat(value1).hasSameHashCodeAs(value2);
    }

    static Stream<String> when_typicalJsonNumbersHashed_then_hashCorrectly() {
        return Stream.of("0", "1", "-1", "0.5", "1.5", "10.5", "123.456", "-789.012", "1000000", "0.000001",
                "3.41159265", "2.71828182");
    }

    @Test
    @DisplayName("High precision values compare correctly")
    void when_highPrecisionValuesCompared_then_precisionPreservedInHash() {
        var highPrecision = new BigDecimal("1.23456789012345678901234567890");
        var rounded       = new BigDecimal("1.23456789012345678901234567891");

        var num1 = new NumberValue(highPrecision);
        var num2 = new NumberValue(rounded);

        assertThat(num1).isNotEqualTo(num2);
    }

    @Test
    @DisplayName("NumberValue is not equal to other value types")
    void when_comparedToOtherValueTypes_then_notEqual() {
        var number = Value.of(42);

        assertThat(number).isNotEqualTo(Value.of("42")).isNotEqualTo(Value.TRUE).isNotEqualTo(Value.NULL);
    }
}
