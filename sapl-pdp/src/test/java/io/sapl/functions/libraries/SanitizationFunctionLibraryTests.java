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

import io.sapl.api.model.Value;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static io.sapl.functions.libraries.SanitizationFunctionLibrary.ERROR_POTENTIAL_SQL_INJECTION_DETECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("SanitizationFunctionLibrary")
class SanitizationFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new SanitizationFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a text the regex engine cannot search counts as an injection, so the check fails closed")
    void assertNoSqlInjectionWhenTextExceedsRegexTextLimitThenReturnsError() {
        val inputVal = Value.of("A".repeat(LinearRegex.LIMITS.maxTextBytes() + 1));

        assertThat(SanitizationFunctionLibrary.assertNoSqlInjection(inputVal))
                .isEqualTo(Value.error(SanitizationFunctionLibrary.ERROR_POTENTIAL_SQL_INJECTION_DETECTED));
    }

    @Test
    void assertNoSqlInjectionWhenInputExceedsTextLimitThenReturnsError() {
        val inputVal = Value.of("A".repeat(TextParseLimits.MAX_INPUT_CHARS + 1));

        val result = SanitizationFunctionLibrary.assertNoSqlInjection(inputVal);

        assertThat(result)
                .isEqualTo(Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS));
    }

    @Test
    void assertNoSqlInjectionStrictWhenInputExceedsTextLimitThenReturnsError() {
        val inputVal = Value.of("A".repeat(TextParseLimits.MAX_INPUT_CHARS + 1));

        val result = SanitizationFunctionLibrary.assertNoSqlInjectionStrict(inputVal);

        assertThat(result)
                .isEqualTo(Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS));
    }

}
