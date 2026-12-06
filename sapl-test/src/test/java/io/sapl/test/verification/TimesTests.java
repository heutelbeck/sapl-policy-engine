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
package io.sapl.test.verification;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Stream;

import static io.sapl.test.verification.Times.atLeast;
import static io.sapl.test.verification.Times.atMost;
import static io.sapl.test.verification.Times.between;
import static io.sapl.test.verification.Times.never;
import static io.sapl.test.verification.Times.once;
import static io.sapl.test.verification.Times.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Times verification tests")
class TimesTests {

    @Test
    @DisplayName("once verifies exactly one")
    void onceVerifiesExactlyOne() {
        val once = once();

        assertThat(once.verify(1)).isTrue();
        assertThat(once.verify(0)).isFalse();
        assertThat(once.verify(2)).isFalse();
    }

    @Test
    @DisplayName("never verifies zero")
    void neverVerifiesZero() {
        val never = never();

        assertThat(never.verify(0)).isTrue();
        assertThat(never.verify(1)).isFalse();
        assertThat(never.verify(5)).isFalse();
    }

    @DisplayName("times verifies exact count")
    @ValueSource(ints = { 0, 1, 2, 5, 10, 100 })
    @ParameterizedTest(name = "times({0}) verifies exact count")
    void timesVerifiesExactCount(int expected) {
        val times = times(expected);

        assertThat(times.verify(expected)).isTrue();
        assertThat(times.verify(expected - 1)).isFalse();
        assertThat(times.verify(expected + 1)).isFalse();
    }

    @Test
    @DisplayName("times negative throws")
    void timesNegativeThrows() {
        assertThatThrownBy(() -> times(-1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Times.ERROR_TIMES_NON_NEGATIVE.formatted(-1));
    }

    @MethodSource("atLeastTestCases")
    @DisplayName("at least verifies minimum")
    @ParameterizedTest(name = "atLeast({0}).verify({1}) = {2}")
    void atLeastVerifiesMinimum(int minimum, int actual, boolean expected) {
        assertThat(atLeast(minimum).verify(actual)).isEqualTo(expected);
    }

    static Stream<Arguments> atLeastTestCases() {
        return Stream.of(arguments(0, 0, true), arguments(0, 5, true), arguments(1, 0, false), arguments(1, 1, true),
                arguments(1, 5, true), arguments(3, 2, false), arguments(3, 3, true), arguments(3, 10, true));
    }

    @Test
    @DisplayName("at least negative throws")
    void atLeastNegativeThrows() {
        assertThatThrownBy(() -> atLeast(-1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Times.ERROR_AT_LEAST_NON_NEGATIVE.formatted(-1));
    }

    @MethodSource("atMostTestCases")
    @DisplayName("at most verifies maximum")
    @ParameterizedTest(name = "atMost({0}).verify({1}) = {2}")
    void atMostVerifiesMaximum(int maximum, int actual, boolean expected) {
        assertThat(atMost(maximum).verify(actual)).isEqualTo(expected);
    }

    static Stream<Arguments> atMostTestCases() {
        return Stream.of(arguments(0, 0, true), arguments(0, 1, false), arguments(1, 0, true), arguments(1, 1, true),
                arguments(1, 2, false), arguments(5, 3, true), arguments(5, 5, true), arguments(5, 6, false));
    }

    @Test
    @DisplayName("at most negative throws")
    void atMostNegativeThrows() {
        assertThatThrownBy(() -> atMost(-1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Times.ERROR_AT_MOST_NON_NEGATIVE.formatted(-1));
    }

    @MethodSource("betweenTestCases")
    @DisplayName("between verifies range")
    @ParameterizedTest(name = "between({0}, {1}).verify({2}) = {3}")
    void betweenVerifiesRange(int min, int max, int actual, boolean expected) {
        assertThat(between(min, max).verify(actual)).isEqualTo(expected);
    }

    static Stream<Arguments> betweenTestCases() {
        return Stream.of(arguments(1, 3, 0, false), arguments(1, 3, 1, true), arguments(1, 3, 2, true),
                arguments(1, 3, 3, true), arguments(1, 3, 4, false), arguments(0, 0, 0, true),
                arguments(0, 0, 1, false), arguments(5, 10, 4, false), arguments(5, 10, 7, true),
                arguments(5, 10, 11, false));
    }

    @Test
    @DisplayName("between min negative throws")
    void betweenMinNegativeThrows() {
        assertThatThrownBy(() -> between(-1, 5)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Times.ERROR_BETWEEN_MIN_NON_NEG.formatted(-1));
    }

    @Test
    @DisplayName("between max less than min throws")
    void betweenMaxLessThanMinThrows() {
        assertThatThrownBy(() -> between(5, 3)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Times.ERROR_BETWEEN_MAX_GE_MIN.formatted(3, 5));
    }

    @Test
    @DisplayName("once describes correctly")
    void onceDescribesCorrectly() {
        assertThat(once().describe()).isEqualTo("exactly once");
    }

    @Test
    @DisplayName("never describes correctly")
    void neverDescribesCorrectly() {
        assertThat(never().describe()).isEqualTo("never");
    }

    @Test
    @DisplayName("times describes correctly")
    void timesDescribesCorrectly() {
        assertThat(times(0).describe()).isEqualTo("never");
        assertThat(times(1).describe()).isEqualTo("exactly once");
        assertThat(times(3).describe()).isEqualTo("exactly 3 times");
        assertThat(times(10).describe()).isEqualTo("exactly 10 times");
    }

    @Test
    @DisplayName("at least describes correctly")
    void atLeastDescribesCorrectly() {
        assertThat(atLeast(1).describe()).isEqualTo("at least once");
        assertThat(atLeast(3).describe()).isEqualTo("at least 3 times");
    }

    @Test
    @DisplayName("at most describes correctly")
    void atMostDescribesCorrectly() {
        assertThat(atMost(1).describe()).isEqualTo("at most once");
        assertThat(atMost(5).describe()).isEqualTo("at most 5 times");
    }

    @Test
    @DisplayName("between describes correctly")
    void betweenDescribesCorrectly() {
        assertThat(between(1, 3).describe()).isEqualTo("between 1 and 3 times");
        assertThat(between(5, 10).describe()).isEqualTo("between 5 and 10 times");
    }

    @Test
    @DisplayName("failure message formats correctly")
    void failureMessageFormatsCorrectly() {
        assertThat(once().failureMessage(0)).isEqualTo("Expected exactly once but was invoked 0 time(s).");
        assertThat(once().failureMessage(5)).isEqualTo("Expected exactly once but was invoked 5 time(s).");
        assertThat(never().failureMessage(3)).isEqualTo("Expected never but was invoked 3 time(s).");
        assertThat(atLeast(2).failureMessage(1)).isEqualTo("Expected at least 2 times but was invoked 1 time(s).");
        assertThat(between(1, 3).failureMessage(5))
                .isEqualTo("Expected between 1 and 3 times but was invoked 5 time(s).");
    }

    @Test
    @DisplayName("exactly record has expected value")
    void exactlyRecordHasExpectedValue() {
        val exactly = times(5);

        assertThat(exactly).isInstanceOf(Times.Exactly.class);
        assertThat(((Times.Exactly) exactly).expected()).isEqualTo(5);
    }

    @Test
    @DisplayName("at least record has minimum value")
    void atLeastRecordHasMinimumValue() {
        val minimum = atLeast(3);

        assertThat(minimum).isInstanceOf(Times.AtLeast.class);
        assertThat(((Times.AtLeast) minimum).minimum()).isEqualTo(3);
    }

    @Test
    @DisplayName("at most record has maximum value")
    void atMostRecordHasMaximumValue() {
        val maximum = atMost(7);

        assertThat(maximum).isInstanceOf(Times.AtMost.class);
        assertThat(((Times.AtMost) maximum).maximum()).isEqualTo(7);
    }

    @Test
    @DisplayName("between record has min and max values")
    void betweenRecordHasMinAndMaxValues() {
        val range = between(2, 8);

        assertThat(range).isInstanceOf(Times.Between.class);
        assertThat(((Times.Between) range).minimum()).isEqualTo(2);
        assertThat(((Times.Between) range).maximum()).isEqualTo(8);
    }
}
