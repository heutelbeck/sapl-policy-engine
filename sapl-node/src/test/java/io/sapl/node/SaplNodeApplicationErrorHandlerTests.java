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

import java.io.PrintWriter;
import java.io.StringWriter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import io.sapl.node.cli.SaplNodeCli;
import lombok.val;
import picocli.CommandLine;

@DisplayName("CLI error reporting")
class SaplNodeApplicationErrorHandlerTests {

    @Test
    @DisplayName("Invalid attribute credentials produce a single error prefix")
    void whenBasicCredentialsAreMalformedThenReportsOneError() {
        val captured = new StringWriter();
        val cli      = new SaplNodeCli();
        val cmd      = new CommandLine(cli).setErr(new PrintWriter(captured))
                .setOut(new PrintWriter(new StringWriter()))
                .setExecutionExceptionHandler(SaplNodeApplication.cleanErrorHandler(cli));
        val exit     = cmd.execute("attributes", "read", "--name", "test.a", "--attribute-repository", "volatile",
                "--url", "https://localhost", "--basic-auth", "bad");
        assertThat(exit).isEqualTo(1);
        assertThat(captured.toString()).containsOnlyOnce(SaplNodeApplication.ERROR_PREFIX);
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "Verbose output enabled = {0}")
    @DisplayName("An uncaught exception includes its stack trace only in verbose mode")
    void whenReportingAnExceptionThenVerbosityControlsTheStackTrace(boolean verbose) throws Exception {
        val captured = new StringWriter();
        val cli      = new SaplNodeCli();
        val cmd      = new CommandLine(cli).setErr(new PrintWriter(captured));
        if (verbose) {
            cmd.parseArgs("-v");
        }
        val failure = new IllegalStateException("Something broke.");
        val exit    = SaplNodeApplication.cleanErrorHandler(cli).handleExecutionException(failure, cmd, null);

        assertThat(exit).isNotZero();
        assertThat(captured.toString()).startsWith(SaplNodeApplication.ERROR_PREFIX + failure.getMessage())
                .satisfies(output -> assertThat(output.contains("\tat ")).isEqualTo(verbose));
    }

}
