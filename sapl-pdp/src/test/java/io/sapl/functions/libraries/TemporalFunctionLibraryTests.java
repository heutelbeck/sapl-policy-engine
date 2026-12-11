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
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * What the conformance cases of the library time cannot state: that the library
 * loads, that the default locale and the default time zone of the JVM change no
 * result, and the message of a refused time zone. The values of the functions
 * are stated by the conformance cases that
 * {@link FunctionLibraryConformanceTests} runs.
 */
@DisplayName("TemporalFunctionLibrary")
class TemporalFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new TemporalFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    @DisplayName("Time unit names are resolved independently of the JVM default locale")
    void whenTimeUnitIsLowercaseThenUsesSameUnitInTurkishLocale() {
        val previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            val start = Value.of("2021-11-08T13:00:00Z");
            val end   = Value.of("2021-11-08T15:00:00Z");
            assertThat(TemporalFunctionLibrary.timeBetween(start, end, Value.of("minutes"))).isEqualTo(Value.of(120));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    @DisplayName("timeBetween compares calendar units in UTC under any default time zone")
    void whenDefaultZoneDiffersThenTimeBetweenComparesCalendarUnitsInUtc() {
        val defaultZoneId = ZoneId.of("Asia/Tokyo");
        try (MockedStatic<ZoneId> zoneIdMock = Mockito.mockStatic(ZoneId.class, Mockito.CALLS_REAL_METHODS)) {
            zoneIdMock.when(ZoneId::systemDefault).thenReturn(defaultZoneId);
            assertThat(TemporalFunctionLibrary.timeBetween(Value.of("2021-01-01T23:30:00Z"),
                    Value.of("2021-01-08T00:30:00Z"), Value.of("WEEKS"))).isEqualTo(Value.of(1L));
        }
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("refuses a name of a time zone that starts with SystemV/ as a time zone it does not know")
    void whenNameOfTimeZoneStartsWithSystemVThenItIsRefusedAsAnUnknownTimeZone(String call, Supplier<Value> result,
            String expectedMessage) {
        assertThat(result.get()).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error.message()).isEqualTo(expectedMessage));
    }

    static List<Arguments> whenNameOfTimeZoneStartsWithSystemVThenItIsRefusedAsAnUnknownTimeZone() {
        return List
                .of("SystemV/AST4", "SystemV/AST4ADT", "SystemV/CST6", "SystemV/CST6CDT", "SystemV/EST5",
                        "SystemV/EST5EDT", "SystemV/HST10", "SystemV/MST7", "SystemV/MST7MDT", "SystemV/PST8",
                        "SystemV/PST8PDT", "SystemV/YST9", "SystemV/YST9YDT")
                .stream().map(Value::of).flatMap(zone -> refusalsOf(zone).stream()).toList();
    }

    private static List<Arguments> refusalsOf(TextValue zone) {
        val localDateTime = Value.of("2021-11-08T13:12:35");
        val localTime     = Value.of("13:12:35");
        val localDate     = Value.of("2022-01-14");
        val utcTime       = Value.of("2021-11-08T13:00:00Z");
        return List.of(
                refusal("dateTimeAtZone", zone, () -> TemporalFunctionLibrary.dateTimeAtZone(localDateTime, zone),
                        TemporalFunctionLibrary.ERROR_INVALID_TIMEZONE.formatted(zone, localDateTime)),
                refusal("timeInZone", zone, () -> TemporalFunctionLibrary.timeInZone(localTime, localDate, zone),
                        TemporalFunctionLibrary.ERROR_INVALID_ZONE_TIME.formatted(zone, localTime, localDate)),
                refusal("toZone", zone, () -> TemporalFunctionLibrary.toZone(utcTime, zone),
                        TemporalFunctionLibrary.ERROR_INVALID_TIMEZONE.formatted(zone, utcTime)));
    }

    private static Arguments refusal(String function, TextValue zone, Supplier<Value> result, String expectedMessage) {
        return arguments(function + " " + zone.value(), result, expectedMessage);
    }

}
