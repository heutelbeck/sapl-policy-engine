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
package io.sapl.test.plain;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("TestValidationException tests")
class TestValidationExceptionTests {

    private static final String MESSAGE = "validation failed";

    @Test
    @DisplayName("creates exception with message")
    void whenCreatingWithMessageThenMessageIsSet() {
        val exception = new TestValidationException(MESSAGE);

        assertThat(exception).hasMessage(MESSAGE);
    }

    @Test
    @DisplayName("creates exception with message and cause")
    void whenCreatingWithMessageAndCauseThenBothAreSet() {
        val cause     = new IllegalArgumentException("root cause");
        val exception = new TestValidationException(MESSAGE, cause);

        assertThat(exception).hasMessage(MESSAGE).hasCause(cause);
    }

    @Test
    @DisplayName("exception is a RuntimeException")
    void whenCreatingExceptionThenIsRuntimeException() {
        val exception = new TestValidationException("test");

        assertThat(exception).isInstanceOf(RuntimeException.class);
    }
}
