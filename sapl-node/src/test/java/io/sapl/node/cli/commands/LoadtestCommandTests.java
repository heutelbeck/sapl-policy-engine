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
package io.sapl.node.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;

import io.sapl.node.cli.options.RemoteConnectionOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import lombok.val;
import picocli.CommandLine;
import picocli.CommandLine.MutuallyExclusiveArgsException;

@DisplayName("loadtest command")
class LoadtestCommandTests {

    @Nested
    @DisplayName("argument parsing")
    class ArgumentParsingTests {

        @Test
        @DisplayName("--help produces help text and exits with code 0")
        void whenHelpThenExitZeroWithHelpText() {
            val out = new StringWriter();
            val cmd = new CommandLine(new LoadtestCommand());
            cmd.setOut(new PrintWriter(out));
            val exitCode = cmd.execute("--help");
            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("loadtest", "--rsocket", "--concurrency", "--rate", "-s", "-r");
        }

        @Test
        @DisplayName("parses HTTP options with defaults")
        void whenDefaultsThenHttpOptionsPopulated() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd).satisfies(c -> {
                assertThat(c.transport).isNull();
                assertThat(c.url).isNull();
                assertThat(c.concurrency).isEqualTo(64);
                assertThat(c.warmupSeconds()).isEqualTo(5);
            });
        }

        @Test
        @DisplayName("parses RSocket options")
        void whenRsocketThenRsocketOptionsPopulated() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("--rsocket", "--host", "pdp.example.com", "--port", "9000", "--connections",
                    "4", "--vt-per-connection", "256", "-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd).satisfies(c -> {
                assertThat(c.transport.rsocket).isTrue();
                assertThat(c.host).isEqualTo("pdp.example.com");
                assertThat(c.port).isEqualTo(9000);
                assertThat(c.connections).isEqualTo(4);
                assertThat(c.vtPerConnection).isEqualTo(256);
            });
        }

        @Test
        @DisplayName("Warmup until convergence can be selected separately from a duration")
        void whenConvergenceIsSelectedThenASeparateDurationIsRefused() {
            val cmd         = new LoadtestCommand();
            val commandLine = new CommandLine(cmd);
            commandLine.parseArgs("--warmup-until-converged");
            assertThat(cmd.warmupSeconds()).isNull();
            assertThatThrownBy(() -> commandLine.parseArgs("--warmup-until-converged", "--warmup-seconds", "1"))
                    .isInstanceOf(MutuallyExclusiveArgsException.class);
        }

        @Test
        @DisplayName("refuses two transport options together")
        void whenTwoTransportOptionsThenParsingFails() {
            val commandLine = new CommandLine(new LoadtestCommand());
            assertThatThrownBy(() -> commandLine.parseArgs("--protobuf", "--binary", "-s", "\"alice\""))
                    .isInstanceOf(MutuallyExclusiveArgsException.class);
        }

        @ParameterizedTest(name = "{0} {1} {2}")
        @DisplayName("refuses an address of the other transport")
        @CsvSource({ "--url, http://localhost:8080, --binary", "--host, pdp.example.com, --json" })
        void whenAddressOfTheOtherTransportThenExitsWithError(String option, String value, String transport) {
            val err = new StringWriter();
            val cmd = new CommandLine(new LoadtestCommand());
            cmd.setErr(new PrintWriter(err, true));
            val exitCode = cmd.execute(option, value, transport, "-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString().strip())
                    .isEqualTo("--binary".equals(transport) ? RemoteConnectionOptions.ERROR_URL_WITH_RSOCKET
                            : LoadtestCommand.ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET);
        }

        @Test
        @DisplayName("parses label option")
        void whenLabelThenLabelPopulated() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("--label", "Server pinned to CPUs 0-7", "-s", "\"alice\"", "-a", "\"read\"",
                    "-r", "\"doc\"");
            assertThat(cmd.label).isEqualTo("Server pinned to CPUs 0-7");
        }

        @Test
        @DisplayName("parses measurement options")
        void whenMeasurementOptionsThenPopulated() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("--warmup-seconds", "10", "--measurement-seconds", "30", "-s", "\"alice\"",
                    "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd).satisfies(actual -> {
                assertThat(actual.warmupSeconds()).isEqualTo(10);
                assertThat(actual.measureSeconds).isEqualTo(30);
            });
        }

        @Test
        @DisplayName("machine-readable defaults to false")
        void whenDefaultThenMachineReadableFalse() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd.machineReadable).isFalse();
        }

        @Test
        @DisplayName("parses machine-readable flag")
        void whenMachineReadableThenTrue() {
            val cmd = new LoadtestCommand();
            new CommandLine(cmd).parseArgs("--machine-readable", "-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd.machineReadable).isTrue();
        }
    }

    @Nested
    @DisplayName("RSocket report target")
    class RsocketReportTargetTests {

        @Test
        @DisplayName("uses host:port when no socket path is given")
        void whenNoSocketPathThenTargetIsHostPort() {
            val ctx = LoadtestCommand.rsocketContext("pdp.example.com", 9000, null, 4, 256, 5, 10, "20260618-120000",
                    null);
            assertThat(ctx).satisfies(c -> {
                assertThat(c.protocol()).isEqualTo("RSocket");
                assertThat(c.target()).isEqualTo("pdp.example.com:9000");
            });
        }

        @Test
        @DisplayName("uses the socket path when a Unix domain socket is given")
        void whenSocketPathThenTargetIsSocketPath() {
            val ctx = LoadtestCommand.rsocketContext("localhost", 7000, "/tmp/sapl.sock", 8, 512, 5, 10,
                    "20260618-120000", null);
            assertThat(ctx).satisfies(c -> {
                assertThat(c.protocol()).isEqualTo("RSocket");
                assertThat(c.target()).isEqualTo("unix:///tmp/sapl.sock");
            });
        }
    }

    @Nested
    @DisplayName("execution validation")
    class ExecutionValidationTests {

        private StringWriter err;
        private CommandLine  cmd;

        @BeforeEach
        void setUp() {
            err = new StringWriter();
            cmd = new CommandLine(new LoadtestCommand());
            cmd.setErr(new PrintWriter(err));
        }

        @Test
        @DisplayName("missing subscription returns exit code 1")
        void whenNoSubscriptionThenExitCode1() {
            assertThat(cmd.execute()).isEqualTo(1);
            assertThat(err.toString()).contains(LoadtestCommand.ERROR_SUBSCRIPTION_MISSING);
        }
    }
}
