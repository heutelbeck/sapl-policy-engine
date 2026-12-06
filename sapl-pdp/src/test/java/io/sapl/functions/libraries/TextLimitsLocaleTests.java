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
import io.sapl.api.model.Value;
import io.sapl.functions.libraries.TextOutputLimits.OutputLimitExceededException;
import io.sapl.functions.libraries.TextOutputLimits.WriterAction;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

@Isolated
@ResourceLock(Resources.LOCALE)
@DisplayName("Text format limits under a locale with non-ASCII digits")
class TextLimitsLocaleTests {

    private static final String ASCII_ONLY = "\\p{ASCII}+";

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
    @DisplayName("The input limit is reported in ASCII digits")
    void whenInputExceedsLimitThenMessageNamesTheLimitInAsciiDigits() {
        val oversized = Value.of("A".repeat(TextParseLimits.MAX_INPUT_CHARS + 1));
        assertThat(JsonFunctionLibrary.jsonToVal(oversized)).asInstanceOf(type(ErrorValue.class))
                .extracting(ErrorValue::message).asString()
                .isEqualTo(TextParseLimits.ERROR_INPUT_TOO_LARGE.formatted(TextParseLimits.MAX_INPUT_CHARS))
                .matches(ASCII_ONLY);
    }

    @Test
    @DisplayName("The output limit is reported in ASCII digits")
    void whenOutputExceedsLimitThenMessageNamesTheLimitInAsciiDigits() {
        val                oversized = "A".repeat(TextOutputLimits.MAX_OUTPUT_CHARS + 1);
        final WriterAction action    = writer -> writer.write(oversized);
        assertThatThrownBy(() -> TextOutputLimits.write(action)).isInstanceOf(OutputLimitExceededException.class)
                .hasMessage(TextOutputLimits.ERROR_OUTPUT_TOO_LARGE.formatted(TextOutputLimits.MAX_OUTPUT_CHARS))
                .message().matches(ASCII_ONLY);
    }
}
