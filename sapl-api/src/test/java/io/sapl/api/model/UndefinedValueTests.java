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
package io.sapl.api.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("UndefinedValue Tests")
class UndefinedValueTests {

    @Test
    @DisplayName("All UndefinedValues are equal and equal to the constant")
    void whenComparedThenAllUndefinedValuesAreEqualToTheConstant() {
        val first  = new UndefinedValue();
        val second = new UndefinedValue();

        assertThat(first).isEqualTo(second).hasSameHashCodeAs(second).isEqualTo(Value.UNDEFINED)
                .hasSameHashCodeAs(Value.UNDEFINED);
    }

    @Test
    @DisplayName("UndefinedValue is not equal to other value types")
    void when_comparedToOtherValueTypes_then_notEqual() {
        var undefinedValue = new UndefinedValue();

        assertThat(undefinedValue).isNotEqualTo(Value.NULL).isNotEqualTo(Value.of(0))
                .isNotEqualTo(Value.of("undefined"));
    }
}
