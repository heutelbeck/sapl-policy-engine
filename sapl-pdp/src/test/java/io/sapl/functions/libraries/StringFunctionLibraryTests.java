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

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("StringFunctionLibrary")
class StringFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new StringFunctionLibrary())).doesNotThrowAnyException();
    }

    @Nested
    @DisplayName("locale-independent case normalization")
    class LocaleIndependence {

        private Locale originalDefault;

        @BeforeEach
        void pinTurkishLocale() {
            originalDefault = Locale.getDefault();
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        }

        @AfterEach
        void restoreLocale() {
            Locale.setDefault(originalDefault);
        }

        @Test
        @DisplayName("toLowerCase folds ASCII identifiers regardless of the JVM default locale")
        void toLowerCaseUnderTurkishLocaleStillFoldsAsciiIToAsciiI() {
            val result = (TextValue) StringFunctionLibrary.toLowerCase((TextValue) Value.of("ADMIN"));
            assertThat(result.value()).isEqualTo("admin").doesNotContain("ı");
        }

        @Test
        @DisplayName("toUpperCase folds ASCII identifiers regardless of the JVM default locale")
        void toUpperCaseUnderTurkishLocaleStillFoldsAsciiIToAsciiI() {
            val result = (TextValue) StringFunctionLibrary.toUpperCase((TextValue) Value.of("admin"));
            assertThat(result.value()).isEqualTo("ADMIN").doesNotContain("İ");
        }
    }
}
