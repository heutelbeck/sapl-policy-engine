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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.documentation.LibraryDocumentationExtractor.extractFunctionLibrary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for ArrayFunctionLibrary using the new Value model.
 */
@DisplayName("ArrayFunctionLibrary")
class ArrayFunctionLibraryTests {

    private static ArrayValue array(int... numbers) {
        return Value.ofArray(IntStream.of(numbers).mapToObj(Value::of).toArray(Value[]::new));
    }

    private static Value[] values(int... numbers) {
        return IntStream.of(numbers).mapToObj(Value::of).toArray(Value[]::new);
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new ArrayFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void whenConcatenateNoParametersThenReturnsEmptyArray() {
        val result = ArrayFunctionLibrary.concatenate();
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).isEmpty());
    }

    @Test
    void whenConcatenateThenConcatenatesCorrectly() {
        val result = ArrayFunctionLibrary.concatenate(array(1, 2), Value.EMPTY_ARRAY, array(3, 4), array(5, 6));
        assertThat(result).isInstanceOf(ArrayValue.class).isEqualTo(array(1, 2, 3, 4, 5, 6));
    }

    @Test
    void whenIntersectNoParametersThenReturnsEmptyArray() {
        val result = ArrayFunctionLibrary.intersect();
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).isEmpty());
    }

    @Test
    void whenIntersectThenReturnsIntersection() {
        val result = ArrayFunctionLibrary.intersect(array(1, 2, 3, 4), array(3, 4), array(4, 1, 3));
        assertThat(result).isInstanceOf(ArrayValue.class).satisfies(
                actual -> assertThat((ArrayValue) actual).hasSize(2).containsExactlyInAnyOrder(values(4, 3)));
    }

    @Test
    void whenIntersectWithOneEmptySetThenReturnsEmptyArray() {
        val result = ArrayFunctionLibrary.intersect(array(1, 2, 3, 4), Value.EMPTY_ARRAY, array(3, 4), array(4, 1, 3));
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).isEmpty());
    }

    @Test
    void whenIntersectWithManyArraysThenPerformsCorrectly() {
        val result = ArrayFunctionLibrary.intersect(array(1, 2, 3, 4, 5), array(2, 3, 4, 5, 6), array(3, 4, 5, 6, 7),
                array(4, 5, 6, 7, 8), array(5, 6, 7, 8, 9));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).hasSize(1).satisfies(actual -> assertThat(actual.getFirst()).isEqualTo(Value.of(5)));
    }

    @Test
    void whenIntersectWithNoCommonElementsThenReturnsEmpty() {
        val result = ArrayFunctionLibrary.intersect(array(1, 2, 3), array(4, 5, 6), array(7, 8, 9));
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).isEmpty());
    }

    @Test
    void whenUnionNoParametersThenReturnsEmptyArray() {
        val result = ArrayFunctionLibrary.union();
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).isEmpty());
    }

    @Test
    void whenUnionThenReturnsUnion() {
        val result = ArrayFunctionLibrary.union(array(1, 2, 3), Value.EMPTY_ARRAY, array(3, 4), array(4, 1, 3));
        assertThat(result).isInstanceOf(ArrayValue.class).satisfies(
                actual -> assertThat((ArrayValue) actual).hasSize(4).containsExactlyInAnyOrder(values(4, 3, 1, 2)));
    }

    @Test
    void whenUnionWithManyArraysThenPerformsCorrectly() {
        val result = ArrayFunctionLibrary.union(array(1, 2), array(2, 3), array(3, 4), array(4, 5));
        assertThat(result).isInstanceOf(ArrayValue.class).satisfies(
                actual -> assertThat((ArrayValue) actual).hasSize(5).containsExactlyInAnyOrder(values(1, 2, 3, 4, 5)));
    }

    @Test
    void whenToSetThenReturnsSet() {
        val result = ArrayFunctionLibrary.toSet(array(1, 2, 3, 2, 1, 1, 1, 5, 8, 10, 8, 10, 3));
        assertThat(result).isInstanceOf(ArrayValue.class).satisfies(actual -> assertThat((ArrayValue) actual).hasSize(6)
                .containsExactlyInAnyOrder(values(1, 2, 3, 5, 8, 10)));
    }

    // Performance tests continue with builder pattern
    @Test
    void whenUnionWithLargeArraysThenPerformsEfficiently() {
        val array1 = ArrayValue.builder();
        val array2 = ArrayValue.builder();

        for (int i = 0; i < 10000; i++) {
            array1.add(Value.of(i));
        }
        for (int i = 5000; i < 15000; i++) {
            array2.add(Value.of(i));
        }

        val startTime = System.currentTimeMillis();
        val result    = ArrayFunctionLibrary.union(array1.build(), array2.build());
        val endTime   = System.currentTimeMillis();

        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(15000));
        assertThat(endTime - startTime).isLessThan(1000);
    }

    @Test
    void whenRangeExceedsMaximumThenError() {
        val result = ArrayFunctionLibrary.range(Value.of(0), Value.of(100000));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenRangeBoundsWouldOverflowThenErrorWithoutHanging() {
        val result = ArrayFunctionLibrary.range(Value.of(0), Value.of(Long.MAX_VALUE));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("range accepts bounds and step written as whole decimals")
    void whenRangeBoundsAndStepAreWholeDecimalsThenRangeIncludesEachInteger() {
        val result = ArrayFunctionLibrary.rangeStepped(new NumberValue(new BigDecimal("4.0")),
                new NumberValue(new BigDecimal("2.00")), new NumberValue(new BigDecimal("-1.0")));

        assertThat(result).isEqualTo(array(4, 3, 2));
    }

    @Test
    @DisplayName("range rejects a bound with a fractional part")
    void whenRangeStartsAtAFractionThenItIsRejected() {
        val result = ArrayFunctionLibrary.range(new NumberValue(new BigDecimal("2.1")), Value.of(4));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @MethodSource
    @DisplayName("sort orders numbers by their exact value")
    @ParameterizedTest(name = "{0} sorts to {1}")
    void whenSortingNumbersThenComparisonIsExact(List<String> input, List<String> expected) {
        val builder = ArrayValue.builder();
        input.forEach(number -> builder.add(Value.of(new BigDecimal(number))));

        val result = ArrayFunctionLibrary.sort(builder.build());

        assertThat(result).isInstanceOfSatisfying(ArrayValue.class,
                sorted -> assertThat(sorted.stream().map(value -> ((NumberValue) value).value().toPlainString()))
                        .containsExactlyElementsOf(expected));
    }

    private static Stream<Arguments> whenSortingNumbersThenComparisonIsExact() {
        return Stream.of(
                arguments(List.of("9007199254740993", "9007199254740992"),
                        List.of("9007199254740992", "9007199254740993")),
                arguments(List.of("-9007199254740992", "-9007199254740993"),
                        List.of("-9007199254740993", "-9007199254740992")),
                arguments(List.of("1.00000000000000000002", "1.00000000000000000001"),
                        List.of("1.00000000000000000001", "1.00000000000000000002")));
    }

    @Test
    void whenCrossProductWouldExceedMaximumPairsThenError() {
        val result = ArrayFunctionLibrary.crossProduct(arrayWithSize(256), arrayWithSize(256));

        assertThat(result)
                .isEqualTo(Value.error(ArrayFunctionLibrary.ERROR_CROSS_PRODUCT_EXCEEDS_MAXIMUM, 256 * 256, 65535));
    }

    @Nested
    @DisplayName("numeric aggregation precision and overflow")
    class NumericAggregationTests {

        private static ArrayValue arrayOf(BigDecimal... numbers) {
            val builder = ArrayValue.builder();
            for (val number : numbers) {
                builder.add(Value.of(number));
            }
            return builder.build();
        }

        @Test
        @DisplayName("max returns the true largest integer beyond double precision")
        void whenIntegersExceedDoublePrecisionThenMaxReturnsTrueLargestElement() {
            val larger  = new BigDecimal("9007199254740993");
            val smaller = new BigDecimal("9007199254740992");

            val result = ArrayFunctionLibrary.max(arrayOf(larger, smaller));

            assertThat(result).isInstanceOf(NumberValue.class).extracting(value -> ((NumberValue) value).value())
                    .satisfies(value -> assertThat(value).isEqualByComparingTo(larger));
        }

        @Test
        @DisplayName("min returns the true smallest high-precision decimal")
        void whenDecimalsDifferBelowDoublePrecisionThenMinReturnsTrueSmallestElement() {
            val smaller = new BigDecimal("0.10000000000000001");
            val larger  = new BigDecimal("0.10000000000000002");

            val result = ArrayFunctionLibrary.min(arrayOf(larger, smaller));

            assertThat(result).isInstanceOf(NumberValue.class).extracting(value -> ((NumberValue) value).value())
                    .satisfies(value -> assertThat(value).isEqualByComparingTo(smaller));
        }

        @Test
        @DisplayName("sum of values whose total exceeds double range stays numeric and exact")
        void whenSumExceedsDoubleRangeThenNumericResultNotError() {
            val huge = new BigDecimal("1E308");

            val result = ArrayFunctionLibrary.sum(arrayOf(huge, huge));

            assertThat(result).isInstanceOf(NumberValue.class).extracting(value -> ((NumberValue) value).value())
                    .satisfies(value -> assertThat(value).isEqualByComparingTo(new BigDecimal("2E308")));
        }

        @Test
        @DisplayName("multiply of values whose product exceeds double range stays numeric and exact")
        void whenProductExceedsDoubleRangeThenNumericResultNotError() {
            val huge = new BigDecimal("1E308");

            val result = ArrayFunctionLibrary.multiply(arrayOf(huge, huge));

            assertThat(result).isInstanceOf(NumberValue.class).extracting(value -> ((NumberValue) value).value())
                    .satisfies(value -> assertThat(value).isEqualByComparingTo(new BigDecimal("1E616")));
        }
    }

    private static ArrayValue arrayWithSize(int size) {
        val builder = ArrayValue.builder();
        for (int i = 0; i < size; i++) {
            builder.add(Value.of(i));
        }
        return builder.build();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "min", "max" })
    @DisplayName("min and max document that they return text for text arrays")
    void extremumSchemaWhenExtractedThenAllowsText(String function) {
        assertThat(extractFunctionLibrary(ArrayFunctionLibrary.class).findEntry(function).schema()).contains("string");
    }
}
