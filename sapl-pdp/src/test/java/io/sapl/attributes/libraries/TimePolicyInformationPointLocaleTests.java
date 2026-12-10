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
package io.sapl.attributes.libraries;

import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static org.junit.jupiter.params.provider.Arguments.arguments;

@Isolated
@ResourceLock(Resources.LOCALE)
@DisplayName("TimePolicyInformationPoint names of days and months under a default locale")
class TimePolicyInformationPointLocaleTests {

    // A Friday in April.
    private static final Instant NOW = Instant.parse("2021-04-09T13:00:00Z");

    private Locale previous;

    @BeforeEach
    void rememberLocale() {
        previous = Locale.getDefault();
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(previous);
    }

    @MethodSource
    @ParameterizedTest(name = "{1} under the locale \"{0}\"")
    @DisplayName("A name is read in any case of its letters, whatever the default locale is")
    void whenADayOrMonthIsNamedThenTheDefaultLocaleDoesNotChangeHowItIsRead(String languageTag, String attribute,
            Function<TimePolicyInformationPoint, Stream<Value>> opened) {
        Locale.setDefault(Locale.forLanguageTag(languageTag));
        val pip = new TimePolicyInformationPoint(new MutableClock(NOW), new TestTimeScheduler(NOW));
        try (val stream = opened.apply(pip)) {
            StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
        }
    }

    // In Turkish the capital of "i" is a dotted letter that no name of a day or
    // month has. The language tag "und" names the root locale.
    static List<Arguments> whenADayOrMonthIsNamedThenTheDefaultLocaleDoesNotChangeHowItIsRead() {
        return List.of("und", "tr-TR").stream().flatMap(languageTag -> namesUnder(languageTag).stream()).toList();
    }

    private static List<Arguments> namesUnder(String languageTag) {
        return List.of(named(languageTag, "weekdayIn FRIDAY", pip -> pip.weekdayIn(Value.ofArray(Value.of("FRIDAY")))),
                named(languageTag, "weekdayIn friday", pip -> pip.weekdayIn(Value.ofArray(Value.of("friday")))),
                named(languageTag, "dayOfWeekBetween friday and friday",
                        pip -> pip.dayOfWeekBetween(Value.of("friday"), Value.of("friday"))),
                named(languageTag, "monthIn april", pip -> pip.monthIn(Value.ofArray(Value.of("april")))));
    }

    private static Arguments named(String languageTag, String attribute,
            Function<TimePolicyInformationPoint, Stream<Value>> opened) {
        return arguments(languageTag, attribute, opened);
    }
}
