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
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.attributes.repository.TimeToLive.Limited;

import static io.sapl.attributes.repository.TimeToLive.Limited.ERROR_LONGER_THAN_MAX;
import static io.sapl.attributes.repository.TimeToLive.Limited.ERROR_NOT_POSITIVE;
import static io.sapl.attributes.repository.TimeToLive.Limited.MAX;
import static io.sapl.attributes.repository.TimeToLive.Limited.MAX_YEARS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("TimeToLive")
class TimeToLiveTests {

    static Stream<Arguments> invalidDurations() {
        return Stream.of(arguments(Duration.ZERO, ERROR_NOT_POSITIVE),
                arguments(Duration.ofNanos(-1), ERROR_NOT_POSITIVE),
                arguments(MAX.plusNanos(1), ERROR_LONGER_THAN_MAX.formatted(MAX_YEARS)));
    }

    @ParameterizedTest(name = "{0} is rejected")
    @MethodSource("invalidDurations")
    @DisplayName("a limited time to live outside of its bounds is rejected")
    void whenDurationOutOfBoundsThenRejected(Duration duration, String expectedMessage) {
        assertThatThrownBy(() -> new Limited(duration)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(expectedMessage);
    }

    static Stream<Duration> boundaryDurations() {
        return Stream.of(Duration.ofNanos(1), MAX);
    }

    @ParameterizedTest(name = "{0} is accepted")
    @MethodSource("boundaryDurations")
    @DisplayName("a limited time to live at its bounds is accepted")
    void whenDurationAtBoundThenAccepted(Duration duration) {
        assertThat(new Limited(duration).duration()).isEqualTo(duration);
    }
}
