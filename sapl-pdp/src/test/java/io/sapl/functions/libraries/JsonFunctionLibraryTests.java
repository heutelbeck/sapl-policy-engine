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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("JsonFunctionLibrary")
class JsonFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new JsonFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void whenJsonExceedsMaxInputThenError() {
        val result = JsonFunctionLibrary.jsonToVal(Value.of("a".repeat(1024 * 1024 + 1)));

        assertThat(result)
                .isEqualTo(Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS));
    }

    @Nested
    @DisplayName("valToJson serialization failures fail closed")
    class ValToJsonFailures {

        @Test
        void whenUndefinedValueThenReturnsSerializeErrorAndDoesNotThrow() {
            val result = JsonFunctionLibrary.valToJson(Value.UNDEFINED);

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        void whenErrorValueThenReturnsSerializeErrorAndDoesNotThrow() {
            val result = JsonFunctionLibrary.valToJson(Value.error("ritual already underway"));

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        void whenObjectContainsUndefinedThenReturnsSerializeErrorAndDoesNotThrow() {
            val object = ObjectValue.builder().put("artifact", Value.of("Necronomicon"))
                    .put("custodian", Value.UNDEFINED).build();

            val result = JsonFunctionLibrary.valToJson(object);

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        void whenSerializedOutputExceedsMaximumThenReturnsError() {
            val object = ObjectValue.builder().put("payload", oversizedOutputText()).build();

            val result = JsonFunctionLibrary.valToJson(object);

            assertThat(result).isInstanceOfSatisfying(ErrorValue.class, error -> assertThat(error.message())

                    .contains(TextOutputLimits.ERROR_OUTPUT_TOO_LARGE.formatted(TextOutputLimits.MAX_OUTPUT_CHARS)));
        }
    }

    private static Value oversizedOutputText() {
        return Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS));
    }

}
