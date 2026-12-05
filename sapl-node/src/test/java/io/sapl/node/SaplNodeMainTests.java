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
package io.sapl.node;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.parallel.Resources.SYSTEM_OUT;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import lombok.val;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.env.SimpleCommandLinePropertySource;

@ResourceLock(value = SYSTEM_OUT, mode = ResourceAccessMode.READ_WRITE)
class SaplNodeMainTests {

    private PrintStream originalOut;

    @BeforeEach
    void suppressOutput() {
        originalOut = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, java.nio.charset.StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreOutput() {
        System.setOut(originalOut);
    }

    @Test
    void whenExecutingRunWithGenerateApiKeyCommandThenReturnsZero() {
        int exitCode = SaplNodeApplication.run(new String[] { "generate", "apikey" });
        assertThat(exitCode).isZero();
    }

    @Test
    void whenExecutingRunWithGenerateBasicCommandThenReturnsZero() {
        int exitCode = SaplNodeApplication.run(new String[] { "generate", "basic" });
        assertThat(exitCode).isZero();
    }

    @Test
    void whenMistypedSubcommandThenNotServerMode() {
        assertThat(SaplNodeApplication.isServerMode(new String[] { "bundel", "create" })).isFalse();
    }

    @Test
    void whenEmptyOrServerOrPropertyOverrideThenServerMode() {
        assertThat(SaplNodeApplication.isServerMode(new String[] {})).isTrue();
        assertThat(SaplNodeApplication.isServerMode(new String[] { "server" })).isTrue();
        assertThat(SaplNodeApplication.isServerMode(new String[] { "--server.port=9000" })).isTrue();
    }

    @ParameterizedTest(name = "{0} sets {1} to {2}")
    @CsvSource({ "--no-auth, io.sapl.node.allow-no-auth, true", "--no-pdp-api, io.sapl.node.pdp-api.enabled, false",
            "--no-attribute-api, io.sapl.attribute-api.enabled, false" })
    void whenShortcutGivenThenServerGetsItsProperty(String flag, String property, String value) {
        val arguments = SaplNodeApplication.expandShortcuts(new String[] { "--server.port=9000", flag });

        assertThat(new SimpleCommandLinePropertySource(arguments)).satisfies(source -> {
            assertThat(source.getProperty(property)).isEqualTo(value);
            assertThat(source.getProperty("server.port")).isEqualTo("9000");
        });
    }

    @Test
    void whenSubcommandOrHelpFlagThenNotServerMode() {
        assertThat(SaplNodeApplication.isServerMode(new String[] { "generate" })).isFalse();
        assertThat(SaplNodeApplication.isServerMode(new String[] { "--help" })).isFalse();
    }

}
