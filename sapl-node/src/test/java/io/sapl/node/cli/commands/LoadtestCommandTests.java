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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.node.cli.benchmark.LoadtestContext;
import io.sapl.node.cli.options.RemoteConnectionOptions;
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
        @DisplayName("HTTP is the default transport with 64 concurrent requests")
        void whenNoTransportIsRequestedThenUseHttpDefaults() {
            val command = new CommandLine(new LoadtestCommand());
            val parsed  = command.parseArgs("-s", "1", "-a", "2", "-r", "3");
            assertThat(parsed.matchedOptions()).extracting(option -> option.longestName()).doesNotContain("--rsocket",
                    "--binary", "--protobuf", "--url");
            assertThat(optionValue(command, "--concurrency")).isEqualTo(64);
        }

        @Test
        @DisplayName("RSocket options select the endpoint and connection concurrency")
        void whenRsocketThenRsocketOptionsPopulated() {
            val parsed = new CommandLine(new LoadtestCommand()).parseArgs("--rsocket", "--host", "pdp.example.com",
                    "--port", "9000", "--connections", "4", "--vt-per-connection", "256", "-s", "1", "-a", "2", "-r",
                    "3");
            assertThat(parsed).satisfies(options -> {
                assertThat(options.<Boolean>matchedOptionValue("--rsocket", null)).isTrue();
                assertThat(options.<String>matchedOptionValue("--host", null)).isEqualTo("pdp.example.com");
                assertThat(options.<Integer>matchedOptionValue("--port", null)).isEqualTo(9000);
                assertThat(options.<Integer>matchedOptionValue("--connections", null)).isEqualTo(4);
                assertThat(options.<Integer>matchedOptionValue("--vt-per-connection", null)).isEqualTo(256);
            });
        }

        @ParameterizedTest(name = "Warmup options [{0}] select {1} seconds")
        @DisplayName("Warmup lasts five seconds by default and has no fixed duration in convergence mode")
        @CsvSource({ "'', 5", "'--warmup-seconds 10', 10", "'--warmup-seconds 0', 0", "--warmup-until-converged," })
        void whenSelectingWarmupThenUseRequestedSchedule(String options, Integer seconds) {
            val command = new LoadtestCommand();
            new CommandLine(command).parseArgs(options.isEmpty() ? new String[0] : options.split(" "));
            assertThat(command.warmupSeconds()).isEqualTo(seconds);
        }

        @ParameterizedTest(name = "Reject {0}")
        @DisplayName("Each run accepts only one transport and one warmup schedule")
        @ValueSource(strings = { "--warmup-until-converged --warmup-seconds 1", "--protobuf --binary" })
        void whenOptionsConflictThenParsingFails(String options) {
            val commandLine = new CommandLine(new LoadtestCommand());
            val arguments   = options.split(" ");
            assertThatThrownBy(() -> commandLine.parseArgs(arguments))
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
        @DisplayName("The report label can contain spaces")
        void whenLabelThenLabelPopulated() {
            val label  = "Server pinned to CPUs 0-7";
            val parsed = new CommandLine(new LoadtestCommand()).parseArgs("--label", label);
            assertThat(parsed.<String>matchedOptionValue("--label", null)).isEqualTo(label);
        }

        @Test
        @DisplayName("Warmup and measurement durations can be set independently")
        void whenMeasurementOptionsThenPopulated() {
            val command = new LoadtestCommand();
            val parsed  = new CommandLine(command).parseArgs("--warmup-seconds", "10", "--measurement-seconds", "30");
            assertThat(command.warmupSeconds()).isEqualTo(10);
            assertThat(parsed.<Integer>matchedOptionValue("--measurement-seconds", null)).isEqualTo(30);
        }

        @ValueSource(booleans = { false, true })
        @DisplayName("Machine-readable output requires an explicit flag")
        @ParameterizedTest(name = "Machine-readable output requested = {0}")
        void whenMachineReadableSelectedThenUseRequestedFormat(boolean enabled) {
            val command = new CommandLine(new LoadtestCommand());
            command.parseArgs(enabled ? new String[] { "--machine-readable" } : new String[0]);
            assertThat(optionValue(command, "--machine-readable")).isEqualTo(enabled);
        }

        private static Object optionValue(CommandLine command, String name) {
            return command.getCommandSpec().findOption(name).getValue();
        }
    }

    @Nested
    @DisplayName("RSocket report target")
    class RsocketReportTargetTests {

        @ParameterizedTest(name = "Report target {3}")
        @DisplayName("The report identifies the RSocket listener by TCP address or Unix socket")
        @CsvSource({ "pdp.example.com,9000,,pdp.example.com:9000",
                "localhost,7000,/tmp/sapl.sock,unix:///tmp/sapl.sock" })
        void whenReportingRsocketThenIdentifyListener(String host, int port, String socketPath, String expected) {
            val context = LoadtestCommand.rsocketContext(host, port, socketPath, 4, 256, 5, 10, "20260618-120000",
                    null);
            assertThat(context).returns("RSocket", LoadtestContext::protocol).returns(expected,
                    LoadtestContext::target);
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
