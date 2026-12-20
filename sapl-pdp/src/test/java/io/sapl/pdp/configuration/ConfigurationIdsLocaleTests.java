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
package io.sapl.pdp.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static java.lang.String.format;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import lombok.val;

@Isolated
@DisplayName("Configuration ids under a locale with non-ASCII digits")
class ConfigurationIdsLocaleTests {

    private static final PDPConfiguration CONFIGURATION = new PDPConfiguration("pdp", "id", CombiningAlgorithm.DEFAULT,
            Value.EMPTY_OBJECT, List.of("policy \"a\" permit"), new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT),
            Map.of(), Map.of(), Set.of());

    @Test
    @ResourceLock(Resources.LOCALE)
    @DisplayName("Document limit errors use the same digits on every host")
    void whenFormatLocaleUsesArabicDigitsThenFileCountUsesAsciiDigits() {
        val previous = Locale.getDefault(Locale.Category.FORMAT);
        val files    = Map.of("a.sapl", "first", "b.sapl", "second");
        val json     = """
                {"compilerOptions":{"maxPolicyDocuments":1}}""";
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"));
            assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent(json, files, "audit", "access"))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(format(Locale.ROOT, PDPConfigurationLoader.ERROR_FILE_COUNT_EXCEEDS_MAXIMUM, 1));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous);
        }
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    @DisplayName("the same configuration has the same id on every host")
    void whenLocaleDiffersThenDerivedIdIsIdentical() {
        val expected = ConfigurationIds.deriveEmbedded(CONFIGURATION);
        val previous = Locale.getDefault();
        val format   = Locale.getDefault(Locale.Category.FORMAT);
        val display  = Locale.getDefault(Locale.Category.DISPLAY);
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
            assertThat(ConfigurationIds.deriveEmbedded(CONFIGURATION)).isEqualTo(expected);
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.FORMAT, format);
            Locale.setDefault(Locale.Category.DISPLAY, display);
        }
    }
}
