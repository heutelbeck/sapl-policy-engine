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
package io.sapl.node.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import lombok.val;
import picocli.CommandLine;

@DisplayName("SAPL Node CLI")
class SaplNodeCliTests {

    private StringWriter out;
    private CommandLine  cmd;

    @BeforeEach
    void setUp() {
        out = new StringWriter();
        cmd = new CommandLine(new SaplNodeCli());
        cmd.setOut(new PrintWriter(out));
    }

    @Nested
    @DisplayName("global options")
    class GlobalOptionsTests {

        @Test
        @DisplayName("--version outputs SAPL version, commit, Java, and OS details")
        void whenVersionFlagThenSucceedsWithVersionInfo() {
            val exitCode = cmd.execute("--version");

            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("SAPL Node").contains("Commit:").doesNotContain("Built:")
                    .contains("Java:").contains("OS:");
        }

        @Test
        @DisplayName("--help lists available subcommands")
        void whenHelpFlagThenSucceedsWithSubcommands() {
            val exitCode = cmd.execute("--help");

            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("bundle").contains("check").contains("decide ").contains("decide-once")
                    .contains("generate", "--quiet", "requested reports");
        }

    }

    @Nested
    @DisplayName("generate credentials")
    class GenerateCredentialsTests {

        @Test
        @DisplayName("generate basic outputs credentials with config and usage examples")
        void whenGenerateBasicThenSucceedsWithCredentials() {
            val exitCode = cmd.execute("generate", "basic");

            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("Basic Auth Credentials").contains("Username:").contains("Password:")
                    .contains("io.sapl.node:").contains("allowBasicAuth: true").contains("$argon2id$")
                    .contains("curl -u").contains("/api/pdp/decide-once");
        }

        @Test
        @DisplayName("generate apikey outputs API key with config and usage examples")
        void whenGenerateApiKeyThenSucceedsWithApiKey() {
            val exitCode = cmd.execute("generate", "apikey");

            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("API Key").contains("sapl_").contains("io.sapl.node:")
                    .contains("allowApiKeyAuth: true").contains("users:").contains("$argon2id$")
                    .contains("Authorization: Bearer").contains("/api/pdp/decide-once");
        }

    }

}
