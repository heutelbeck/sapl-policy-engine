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
package io.sapl.test.lang;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.val;

@DisplayName("SaplTestErrorListener")
class SaplTestErrorListenerTests {

    @Test
    @DisplayName("a syntax error names its column counted from 1, like its line")
    void whenSyntaxErrorIsReportedThenItsColumnCountsFromOne() {
        val listener = new SaplTestErrorListener();
        val message  = "mismatched input 'expect'";

        // ANTLR counts the characters of a line from 0.
        listener.syntaxError(null, null, 3, 4, message, null);

        assertThat(listener.getErrors()).containsExactly(SaplTestErrorListener.ERROR_SYNTAX.formatted(message, 3, 5));
    }
}
