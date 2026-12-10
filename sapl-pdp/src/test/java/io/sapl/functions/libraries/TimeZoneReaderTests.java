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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Names of time zones of policies")
class TimeZoneReaderTests {

    @ParameterizedTest(name = "\"{0}\"")
    @DisplayName("A name of the time zone database and an offset from UTC name a time zone")
    @CsvSource(delimiter = '|', textBlock = """
            # name | time zone
            Europe/Berlin | Europe/Berlin
            America/Argentina/Buenos_Aires | America/Argentina/Buenos_Aires
            Etc/GMT+5 | Etc/GMT+5
            UTC | UTC
            Z | Z
            +01:00 | +01:00
            -05:30 | -05:30
            UTC+2 | UTC+02:00
            GMT-3 | GMT-03:00
            """)
    void whenNameIsOfATimeZoneThenItIsRead(String name, String timeZone) {
        assertThat(TimeZoneReader.read(name)).contains(ZoneId.of(timeZone));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @DisplayName("No other text names a time zone, and no name under SystemV/")
    @ValueSource(strings = { "SystemV/EST5", "SystemV/AST4ADT", "SystemV/YST9YDT", "SystemV/", "SystemV/Nowhere",
            "Nowhere/None", "", " ", " Europe/Berlin", "Europe/Berlin ", "europe/berlin", "+25:00", "Europe" })
    void whenTextIsNoNameOfATimeZoneThenNothingIsRead(String text) {
        assertThat(TimeZoneReader.read(text)).isEmpty();
    }
}
