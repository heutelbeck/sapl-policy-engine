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

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Caret ranges below major version one")
class SemVerCaretRangeTests {

    @ParameterizedTest(name = "{0} in {1} is {2}")
    @CsvSource({ "0.0.5, ^0.0.x, true", "0.1.0, ^0.0.x, false", "0.0.4, ^0.0, true", "0.1.0, ^0.0, false",
            "0.5.0, ^0.x, true", "1.0.0, ^0.x, false", "0.9.9, ^0, true", "1.0.0, ^0, false", "0.1.9, ^0.1.x, true",
            "0.2.0, ^0.1.x, false", "0.1.0, ^0.1, true", "0.2.0, ^0.1, false", "0.0.9, ^0.1, false",
            "0.0.5, ^0.0.*, true", "0.5.0, ^0.X.X, true", "0.0.3, ^0.0.3, true", "0.0.4, ^0.0.3, false",
            "0.2.9, ^0.2.3, true", "0.3.0, ^0.2.3, false", "1.5.0, ^1.x, true", "2.0.0, ^1.x, false",
            "0.0.5, ^0.0.x || 2.0.0, true", "2.0.0, ^0.0.x || 2.0.0, true", "0.1.0, ^0.0.x || 2.0.0, false" })
    @DisplayName("A caret range with omitted or wildcard parts follows the leftmost nonzero part")
    void whenCaretRangeOmitsPartsThenItFollowsTheLeftmostNonzeroPart(String version, String range, boolean expected) {
        assertThat(SemVerFunctionLibrary.satisfies((TextValue) Value.of(version), (TextValue) Value.of(range)))
                .isEqualTo(Value.of(expected));
    }

    @Test
    @DisplayName("Selecting the highest version honours a caret range below major version one")
    void whenSelectingHighestVersionThenCaretRangeBelowOneApplies() {
        val versions = Value.ofArray(Value.of("0.0.5"), Value.of("0.1.0"), Value.of("0.0.9"));
        assertThat(SemVerFunctionLibrary.maxSatisfying(versions, (TextValue) Value.of("^0.0.x")))
                .isEqualTo(Value.of("0.0.9"));
    }
}
