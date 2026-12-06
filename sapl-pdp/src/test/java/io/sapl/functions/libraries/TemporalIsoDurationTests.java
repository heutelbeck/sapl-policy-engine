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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ISO 8601 durations with calendar and clock parts")
class TemporalIsoDurationTests {

    @ParameterizedTest(name = "{0} is {1} ms")
    @CsvSource({ "P1Y2M3DT4H5M6S, 37090350000", "P1MT1M, 2629806000", "P2W, 1209600000", "P1W2D, 777600000",
            "P1Y, 31556952000", "P2Y, 63113904000", "P1M, 2629746000", "PT1M, 60000", "P1DT12H, 129600000",
            "PT0.5S, 500" })
    @DisplayName("A duration sums its calendar and clock parts")
    void whenDurationHasCalendarAndClockPartsThenAllPartsAreSummed(String duration, long milliseconds) {
        assertThat(TemporalFunctionLibrary.durationFromISO((TextValue) Value.of(duration)))
                .isEqualTo(Value.of(milliseconds));
    }

    @ParameterizedTest(name = "{0} ms is {1}")
    @DisplayName("A verbose duration counts a year as 365.2425 days")
    @CsvSource({ "31556952000, P1Y", "63113904000, P2Y", "2629746000, P1M", "31556951999, P11M30DT10H29M5S" })
    void whenDurationIsWrittenVerboselyThenAYearIsExact(long milliseconds, String duration) {
        assertThat(TemporalFunctionLibrary.durationToISOVerbose((NumberValue) Value.of(milliseconds)))
                .isEqualTo(Value.of(duration));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("A malformed duration is an error")
    @ValueSource(strings = { "P", "PT", "P1YT", "P1Y2", "1Y", "P1H", "PT1Y", "P1M2Y" })
    void whenDurationIsMalformedThenError(String duration) {
        assertThat(TemporalFunctionLibrary.durationFromISO((TextValue) Value.of(duration)))
                .isInstanceOf(ErrorValue.class);
    }
}
