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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("csv library")
class CsvFunctionLibraryTests {

    @Test
    @DisplayName("Input beyond the limit is an error")
    void whenInputExceedsTheLimitThenError() {
        val csv = Value.of("a\n" + "x".repeat(TextParseLimits.MAX_INPUT_CHARS));

        assertThat(CsvFunctionLibrary.csvToVal(csv)).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("Output beyond the limit is an error")
    void whenOutputExceedsTheLimitThenError() {
        val row = Value.ofObject(Map.of("a", Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS))));

        assertThat(CsvFunctionLibrary.valToCsv(ArrayValue.builder().add(row).build())).isInstanceOf(ErrorValue.class);
    }

}
