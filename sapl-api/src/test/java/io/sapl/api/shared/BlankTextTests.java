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
package io.sapl.api.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("Blank names and ids")
class BlankTextTests {

    @Test
    @DisplayName("a character is white space in a name if Unicode or Java counts it as white space")
    void whenCharacterIsWhiteSpaceByUnicodeOrByJavaThenItIsWhiteSpaceInAName() {
        val expected = IntStream.of(0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x001C, 0x001D, 0x001E, 0x001F, 0x0020,
                0x0085, 0x00A0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009,
                0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000).boxed().toList();
        val found    = IntStream.rangeClosed(Character.MIN_CODE_POINT, Character.MAX_CODE_POINT)
                .filter(BlankText::isWhiteSpace).boxed().toList();
        assertThat(found).isEqualTo(expected);
    }

    @ValueSource(strings = { "", " ", " \t\r\n", " ", "  ", "\u0085", "\u001c\u001d\u001e\u001f", " \u001c" })
    @ParameterizedTest(name = "[{0}]")
    @DisplayName("a name of nothing but white space is blank")
    void whenNameHoldsNothingButWhiteSpaceThenItIsBlank(String name) {
        assertThat(BlankText.isBlank(name)).isTrue();
    }

    @ValueSource(strings = { "a", " a ", " a\u001c", "​", "﻿", "\u0000" })
    @ParameterizedTest(name = "[{0}]")
    @DisplayName("a name with a character that is no white space is not blank")
    void whenNameHoldsAnotherCharacterThenItIsNotBlank(String name) {
        assertThat(BlankText.isBlank(name)).isFalse();
    }
}
