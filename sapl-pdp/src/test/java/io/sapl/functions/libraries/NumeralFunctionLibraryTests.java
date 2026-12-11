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

import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("NumeralFunctionLibrary")
class NumeralFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new NumeralFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = { 0, -1, -10 })
    void whenToPaddedFormatWithInvalidWidthThenReturnsError(int invalidWidth) {
        val actualHex = NumeralFunctionLibrary.toHexPadded(Value.of(255L), Value.of(invalidWidth));
        assertThat(actualHex).isEqualTo(Value.error(NumeralFunctionLibrary.ERROR_WIDTH_MUST_BE_POSITIVE));

        val actualBinary = NumeralFunctionLibrary.toBinaryPadded(Value.of(10L), Value.of(invalidWidth));
        assertThat(actualBinary).isEqualTo(Value.error(NumeralFunctionLibrary.ERROR_WIDTH_MUST_BE_POSITIVE));

        val actualOctal = NumeralFunctionLibrary.toOctalPadded(Value.of(63L), Value.of(invalidWidth));
        assertThat(actualOctal).isEqualTo(Value.error(NumeralFunctionLibrary.ERROR_WIDTH_MUST_BE_POSITIVE));
    }

}
