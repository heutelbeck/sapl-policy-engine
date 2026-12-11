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

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("EncodingFunctionLibrary")
class EncodingFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new EncodingFunctionLibrary())).doesNotThrowAnyException();
    }

    /* Security Tests: Resource Exhaustion Prevention */

    @Test
    void base64EncodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.base64Encode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void base64DecodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.base64Decode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void base64UrlEncodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.base64UrlEncode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void base64UrlDecodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.base64UrlDecode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void hexEncodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.hexEncode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void hexDecodeWhenInputExceedsMaxLengthReturnsError() {
        val largeInput = "4".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.hexDecode(Value.of(largeInput));
        assertThat(result).isEqualTo(Value.error(EncodingFunctionLibrary.ERROR_INPUT_EXCEEDS_MAX_LENGTH
                .formatted(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1, EncodingFunctionLibrary.MAX_INPUT_LENGTH)));
    }

    @Test
    void isValidBase64WhenInputExceedsMaxLengthReturnsFalse() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.isValidBase64(Value.of(largeInput));
        assertThat(result).isInstanceOf(BooleanValue.class)
                .satisfies(actual -> assertThat(((BooleanValue) actual).value()).isFalse());
    }

    @Test
    void isValidBase64UrlWhenInputExceedsMaxLengthReturnsFalse() {
        val largeInput = "A".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.isValidBase64Url(Value.of(largeInput));
        assertThat(result).isInstanceOf(BooleanValue.class)
                .satisfies(actual -> assertThat(((BooleanValue) actual).value()).isFalse());
    }

    @Test
    void isValidHexWhenInputExceedsMaxLengthReturnsFalse() {
        val largeInput = "4".repeat(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
        val result     = EncodingFunctionLibrary.isValidHex(Value.of(largeInput));
        assertThat(result).isInstanceOf(BooleanValue.class)
                .satisfies(actual -> assertThat(((BooleanValue) actual).value()).isFalse());
    }

}
