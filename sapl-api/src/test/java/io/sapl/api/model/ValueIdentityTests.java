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

import static io.sapl.api.model.ValueIdentity.areIdentical;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("Values are identical when nothing can tell them apart")
class ValueIdentityTests {

    /**
     * Whether the values are equal, identical in both directions, and the same key
     * of a map.
     */
    private static List<Boolean> compared(Value first, Value second) {
        val keys  = new HashSet<ValueIdentity.Key>(List.of(new ValueIdentity.Key(first)));
        val isNew = keys.add(new ValueIdentity.Key(second));
        return List.of(first.equals(second), areIdentical(first, second), areIdentical(second, first), !isNew);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "null", "true", "1", "1.50", "1e30", "\"a\"", "[]", "[1.50,[\"a\"]]", "{}",
            "{\"a\":1,\"b\":{\"c\":[1.50]}}" })
    @DisplayName("values that are written the same are identical")
    void whenValuesAreWrittenTheSameThenTheyAreIdentical(String json) {
        assertThat(compared(Value.ofJson(json), Value.ofJson(json))).containsExactly(true, true, true, true);
    }

    @ParameterizedTest(name = "{0} ; {1}")
    @CsvSource(delimiter = ';', textBlock = """
            100 ; 1e2
            100 ; 100.0
            0 ; 0.0
            9223372036854775807 ; 9223372036854775807.0
            -9223372036854775808 ; -9223372036854775808.0
            [100] ; [1e2]
            """)
    @DisplayName("a whole number within 64 bits is identical however it is written")
    void whenWholeNumberIsWrittenDifferentlyThenIdentical(String first, String second) {
        assertThat(compared(Value.ofJson(first), Value.ofJson(second))).containsExactly(true, true, true, true);
    }

    @Test
    @DisplayName("undefined is identical to itself, and equal errors are identical wherever they come from")
    void whenValuesHaveNoJsonFormThenEqualOnesAreIdentical() {
        val first  = Value.error("Broken.", new SourceLocation("first.sapl", null, 1, 10, 5, 5));
        val second = Value.error("Broken.", new SourceLocation("second.sapl", null, 40, 44, 7, 7));
        assertThat(List.of(compared(Value.UNDEFINED, Value.UNDEFINED), compared(first, second),
                compared(first, Value.error("Broken."))))
                .allSatisfy(comparison -> assertThat(comparison).containsExactly(true, true, true, true));
    }

    @ParameterizedTest(name = "{0} ; {1}")
    @CsvSource(delimiter = ';', textBlock = """
            1.5 ; 1.50
            1e30 ; 10e29
            9223372036854775808 ; 9223372036854775808.0
            [1.5] ; [1.50]
            {"a":1,"b":2} ; {"b":2,"a":1}
            {"a":1.5} ; {"a":1.50}
            [{"a":1,"b":2}] ; [{"b":2,"a":1}]
            {"x":{"a":1,"b":2}} ; {"x":{"b":2,"a":1}}
            """)
    @DisplayName("equal values that are written differently are not identical")
    void whenEqualValuesAreWrittenDifferentlyThenTheyAreNotIdentical(String first, String second) {
        assertThat(compared(Value.ofJson(first), Value.ofJson(second))).containsExactly(true, false, false, false);
    }

    @ParameterizedTest(name = "{0} ; {1}")
    @CsvSource(delimiter = ';', textBlock = """
            null ; false
            1 ; "1"
            1 ; 1.5
            1 ; 1e30
            [] ; {}
            [1] ; [1,2]
            [1,2] ; [2,1]
            {"a":1} ; {"b":1}
            {"a":1} ; {"a":2}
            {"a":1} ; {"a":1,"b":2}
            """)
    @DisplayName("values that are not equal are not identical")
    void whenValuesAreNotEqualThenTheyAreNotIdentical(String first, String second) {
        assertThat(compared(Value.ofJson(first), Value.ofJson(second))).containsExactly(false, false, false, false);
    }

    @Test
    @DisplayName("no value is identical to an absent one, and two absent ones are identical")
    void whenAValueIsAbsentThenOnlyTwoAbsentOnesAreIdentical() {
        assertThat(List.of(areIdentical(null, null), areIdentical(Value.NULL, null), areIdentical(null, Value.NULL)))
                .containsExactly(true, false, false);
    }
}
