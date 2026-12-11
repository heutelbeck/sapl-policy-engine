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
package io.sapl.api.semver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("Semantic versions and node style ranges")
class SemVerTests {
    @NullSource
    @ValueSource(strings = { "", "1.2", "1.2.3-\u00e9", "\u0661.2.3", "1.2.3\n" })
    @ParameterizedTest(name = "Invalid optional version {0}")
    @DisplayName("An absent or invalid optional version is not a parsed version")
    void whenOptionalVersionIsAbsentOrInvalidThenParsingReturnsNull(String text) {
        assertThat(Version.tryParse(text)).isNull();
    }

    @MethodSource("rangeWhitespace")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Ranges ignore ASCII whitespace and refuse other control characters")
    void whenRangeContainsWhitespaceThenOnlyWhitespaceIsIgnored(String name, String expression, boolean valid) {
        val version = Version.parse("1.5.0");
        if (valid) {
            assertThat(VersionRange.parse(expression).contains(version)).isTrue();
        } else {
            assertThatIllegalArgumentException().isThrownBy(() -> VersionRange.parse(expression))
                    .withMessage(VersionRange.ERROR_INVALID_RANGE, expression);
        }
    }

    private static Stream<Arguments> rangeWhitespace() {
        return Stream.of(arguments("vertical tab separates comparators", ">=1.0.0\013<2.0.0", true),
                arguments("line endings separate comparators", "\r\n>=1.0.0\t<2.0.0\f", true),
                arguments("zero bytes are not whitespace", "\0>=1.0.0", false),
                arguments("control bytes are not whitespace", ">=1.0.0\037", false),
                arguments("non ASCII space is refused", "\u00a0>=1.0.0", false));
    }
}
