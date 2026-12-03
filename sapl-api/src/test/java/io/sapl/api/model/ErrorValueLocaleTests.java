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
package io.sapl.api.model;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

@Isolated
@ResourceLock(Resources.LOCALE)
@DisplayName("Formatted error messages under a locale with non-ASCII digits")
class ErrorValueLocaleTests {

    private static final String FORMAT   = "Range size %d exceeds the maximum of %d.";
    private static final String EXPECTED = "Range size 70000 exceeds the maximum of 65535.";

    private Locale previous;

    @BeforeEach
    void useArabicIndicDigits() {
        previous = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-u-nu-arab"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(previous);
    }

    @Test
    @DisplayName("A formatted error names numbers in ASCII digits")
    void whenErrorIsFormattedThenNumbersUseAsciiDigits() {
        assertThat(Value.error(FORMAT, 70000, 65535).message()).isEqualTo(EXPECTED);
    }

    @Test
    @DisplayName("A formatted error with a location names numbers in ASCII digits")
    void whenLocatedErrorIsFormattedThenNumbersUseAsciiDigits() {
        assertThat(Value.errorAt(null, FORMAT, 70000, 65535).message()).isEqualTo(EXPECTED);
    }
}
