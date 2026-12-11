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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.sapl.documentation.LibraryDocumentationExtractor.extractFunctionLibrary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * What the conformance cases of the library array cannot state: that the
 * library loads, how long a large union takes, the message of an error and the
 * documented schema. The values of the functions are stated by the conformance
 * cases that {@link FunctionLibraryConformanceTests} runs.
 */
@DisplayName("ArrayFunctionLibrary")
class ArrayFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new ArrayFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void whenUnionWithLargeArraysThenPerformsEfficiently() {
        val array1 = ArrayValue.builder();
        val array2 = ArrayValue.builder();

        for (int i = 0; i < 10000; i++) {
            array1.add(Value.of(i));
        }
        for (int i = 5000; i < 15000; i++) {
            array2.add(Value.of(i));
        }

        val startTime = System.currentTimeMillis();
        val result    = ArrayFunctionLibrary.union(array1.build(), array2.build());
        val endTime   = System.currentTimeMillis();

        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(15000));
        assertThat(endTime - startTime).isLessThan(1000);
    }

    @Test
    void whenCrossProductWouldExceedMaximumPairsThenError() {
        val result = ArrayFunctionLibrary.crossProduct(arrayWithSize(256), arrayWithSize(256));

        assertThat(result)
                .isEqualTo(Value.error(ArrayFunctionLibrary.ERROR_CROSS_PRODUCT_EXCEEDS_MAXIMUM, 256 * 256, 65535));
    }

    private static ArrayValue arrayWithSize(int size) {
        val builder = ArrayValue.builder();
        for (int i = 0; i < size; i++) {
            builder.add(Value.of(i));
        }
        return builder.build();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "min", "max" })
    @DisplayName("min and max document that they return text for text arrays")
    void extremumSchemaWhenExtractedThenAllowsText(String function) {
        assertThat(extractFunctionLibrary(ArrayFunctionLibrary.class).findEntry(function).schema()).contains("string");
    }
}
