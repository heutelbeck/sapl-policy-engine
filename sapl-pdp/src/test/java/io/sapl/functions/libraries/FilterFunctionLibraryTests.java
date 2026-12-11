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
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for FilterFunctionLibrary using new Value model.
 */
@DisplayName("FilterFunctionLibrary")
class FilterFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new FilterFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void blackenTooManyArgumentsReturnsError() {
        val params = new Value[] { Value.of("test"), Value.of(2), Value.of(2), Value.of("*"), Value.of(2),
                Value.of(2) };
        assertThat(FilterFunctionLibrary.blacken(params))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETERS_COUNT));
    }

    @Test
    void blackenNegativeDiscloseLeftReturnsError() {
        val text               = Value.of("test");
        val negativeDisclosure = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, negativeDisclosure)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT.formatted(negativeDisclosure)));
    }

    @Test
    void blackenNegativeDiscloseRightReturnsError() {
        val text                  = Value.of("test");
        val discloseLeft          = Value.of(2);
        val negativeDiscloseRight = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, negativeDiscloseRight)).isEqualTo(Value
                .error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT.formatted(negativeDiscloseRight)));
    }

    @Test
    void blackenNonStringReplacementReturnsError() {
        val text                 = Value.of("test");
        val discloseLeft         = Value.of(2);
        val discloseRight        = Value.of(2);
        val nonStringReplacement = Value.of(13);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, nonStringReplacement)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_REPLACEMENT.formatted(nonStringReplacement)));
    }

    @Test
    void blackenNegativeLengthReturnsError() {
        val text           = Value.of("test");
        val discloseLeft   = Value.of(2);
        val discloseRight  = Value.of(2);
        val replacement    = Value.of("*");
        val negativeLength = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, negativeLength))
                .isEqualTo(Value
                        .error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(negativeLength)));
    }

    @Test
    void blackenNonNumericLengthReturnsError() {
        val text             = Value.of("test");
        val discloseLeft     = Value.of(2);
        val discloseRight    = Value.of(2);
        val replacement      = Value.of("*");
        val nonNumericLength = Value.of("bad");
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, nonNumericLength))
                .isEqualTo(Value.error(
                        FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(nonNumericLength)));
    }

    @Test
    void blackenFractionalDiscloseLeftReturnsError() {
        val text       = Value.of("test");
        val fractional = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT.formatted(fractional)));
    }

    @Test
    void blackenFractionalDiscloseRightReturnsError() {
        val text         = Value.of("test");
        val discloseLeft = Value.of(2);
        val fractional   = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT.formatted(fractional)));
    }

    @Test
    void blackenFractionalLengthReturnsError() {
        val text          = Value.of("test");
        val discloseLeft  = Value.of(2);
        val discloseRight = Value.of(2);
        val replacement   = Value.of("*");
        val fractional    = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(fractional)));
    }

    @Test
    void replaceErrorValuePreservesError() {
        val error  = Value.error("The ritual failed");
        val result = FilterFunctionLibrary.replace(error, Value.of("Safe"));

        assertThat(result).isEqualTo(error);
    }

    @Test
    void removeErrorValueReturnsUndefined() {
        val result = FilterFunctionLibrary.remove(Value.error("error"));

        assertThat(result).isInstanceOf(UndefinedValue.class);
    }

    @Test
    void blackenWhenLengthExceedsMaximumThenError() {
        val parameters = new Value[] { Value.of("secret"), Value.of(0), Value.of(0), Value.of("X"),
                Value.of(1_000_000) };

        assertThat(FilterFunctionLibrary.blacken(parameters))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM
                        .formatted(FilterFunctionLibrary.MAX_BLACKEN_LENGTH)));
    }

    @Test
    void blackenWhenLargeUntrustedInputWithoutOverrideThenBounded() {
        val hugeSecret = "s".repeat(2_000_000);
        val parameters = new Value[] { Value.of(hugeSecret), Value.of(0), Value.of(0), Value.of("X") };

        assertThat(FilterFunctionLibrary.blacken(parameters))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM
                        .formatted(FilterFunctionLibrary.MAX_BLACKEN_LENGTH)));
    }

    @Test
    void blackenWhenLongReplacementAmplifiesOutputThenBounded() {
        val longReplacement = "X".repeat(2_000);
        val parameters      = new Value[] { Value.of("secret"), Value.of(0), Value.of(0), Value.of(longReplacement),
                Value.of(FilterFunctionLibrary.MAX_BLACKEN_LENGTH) };

        assertThat(FilterFunctionLibrary.blacken(parameters)).isInstanceOf(ErrorValue.class);
    }

}
