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

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.attributes.libraries.TimePolicyInformationPoint;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Predicate;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The names of time zones a policy can use. The list holds one name per line in
 * the order of their characters. Every engine of SAPL reads these names and no
 * other name of a time zone database.
 */
@DisplayName("Names of time zones")
class TimeZoneNamesTests {

    private static final String  LIST = "/time/zone-names.txt";
    private static final Instant NOW  = Instant.parse("2021-11-08T13:00:00Z");

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("Of the names the JDK knows and the names of the list, exactly those of the list are read")
    void whenATimeZoneIsNamedThenExactlyTheNamesOfTheListAreRead(String reader, Predicate<String> reads)
            throws IOException {
        val listed = listedNames();
        val named  = new TreeSet<>(ZoneId.getAvailableZoneIds());
        named.addAll(listed);
        assertThat(named.stream().filter(reads).toList()).containsExactlyElementsOf(listed);
    }

    static List<Arguments> whenATimeZoneIsNamedThenExactlyTheNamesOfTheListAreRead() {
        return List.of(arguments("the time functions", (Predicate<String>) TimeZoneNamesTests::isReadByTheFunctions),
                arguments("the time attributes", (Predicate<String>) TimeZoneNamesTests::isReadByTheAttributes));
    }

    private static boolean isReadByTheFunctions(String name) {
        return !(TemporalFunctionLibrary.toZone(Value.of(NOW.toString()), Value.of(name)) instanceof ErrorValue);
    }

    // The first moment of the day is always reached, so the attribute tells its
    // one value, or the error of the time zone, as soon as it is opened.
    private static boolean isReadByTheAttributes(String name) {
        val pip = new TimePolicyInformationPoint(new MutableClock(NOW), new TestTimeScheduler(NOW));
        try (val stream = pip.localTimeIsAfter(Value.of("00:00"), Value.of(name))) {
            return stream.tryNext() instanceof Poll.Value<Value>(var told) && told instanceof BooleanValue;
        }
    }

    private static List<String> listedNames() throws IOException {
        val list = requireNonNull(TimeZoneNamesTests.class.getResourceAsStream(LIST));
        try (val lines = new BufferedReader(new InputStreamReader(list, StandardCharsets.UTF_8))) {
            return lines.lines().toList();
        }
    }
}
