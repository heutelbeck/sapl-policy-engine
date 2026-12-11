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
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("UnitsFunctionLibrary")
class UnitsFunctionLibraryTests {

    @Test
    @ResourceLock(Resources.LOCALE)
    @DisplayName("Unit suffixes are recognized independently of the JVM default locale")
    void whenTurkishIsTheDefaultLocaleThenOnlyStandardBinarySuffixesAreRecognized() {
        val previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            val quantity = UnitsFunctionLibrary.parse(Value.of("2K\u0130"));
            val bytes    = UnitsFunctionLibrary.parseBytes(Value.of("2K\u0130B"));
            assertThat(List.of(quantity, bytes)).hasOnlyElementsOfType(ErrorValue.class);
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new UnitsFunctionLibrary())).doesNotThrowAnyException();
    }

    private static final TextValue VERY_LONG_NUMBER = Value.of("1".repeat(10000) + "X");

    @ParameterizedTest(name = "{1}")
    @MethodSource("reDoSPatternCases")
    @Timeout(value = 100, unit = TimeUnit.MILLISECONDS)
    void parseWhenPotentialReDoSPatternsThenCompletesQuickly(String input, String description) {
        val result = UnitsFunctionLibrary.parse(Value.of(input));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    private static Stream<Arguments> reDoSPatternCases() {
        return Stream.of(arguments("1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1X", "many decimal points with unknown unit"),
                arguments("1111111111111111111111111111111111111111111111111111111111111111111111X",
                        "very long digit sequence with unknown unit"),
                arguments("1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1eX", "repeated scientific notation pattern"),
                arguments("................................K", "many dots with kilo unit"),
                arguments("1.2.3.4.5.6.7.8.9.0.1.2.3.4.5.6.7.8.9.0Z", "IP-like pattern with unknown unit"));
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("reDoSBytePatternCases")
    @Timeout(value = 100, unit = TimeUnit.MILLISECONDS)
    void parseBytesWhenPotentialReDoSPatternsThenCompletesQuickly(String input, String description) {
        val result = UnitsFunctionLibrary.parseBytes(Value.of(input));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    private static Stream<Arguments> reDoSBytePatternCases() {
        return Stream.of(arguments("1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1.1KB", "many decimal points with KB"),
                arguments("1111111111111111111111111111111111111111111111111111111111111111111111XB",
                        "very long digit sequence with unknown byte unit"),
                arguments("................................MB", "many dots with MB unit"));
    }

    @Test
    @Timeout(value = 100, unit = TimeUnit.MILLISECONDS)
    void parseWhenVeryLongInvalidStringThenCompletesQuickly() {
        val result = UnitsFunctionLibrary.parse(VERY_LONG_NUMBER);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

}
