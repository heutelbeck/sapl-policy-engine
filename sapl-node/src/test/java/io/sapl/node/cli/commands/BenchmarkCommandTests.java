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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.pdp.configuration.bundle.BundleBuilder;
import lombok.val;
import picocli.CommandLine;

@DisplayName("benchmark command")
class BenchmarkCommandTests {

    @Nested
    @DisplayName("argument parsing")
    class ArgumentParsingTests {

        @Test
        @DisplayName("--help produces help text and exits with code 0")
        void whenHelpThenExitZeroWithHelpText() {
            val out = new StringWriter();
            val cmd = new CommandLine(new BenchmarkCommand());
            cmd.setOut(new PrintWriter(out));
            val exitCode = cmd.execute("--help");
            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("benchmark", "--dir", "--warmup-iterations", "--measurement-iterations",
                    "--threads");
        }

        @Test
        @DisplayName("The RBAC examples in the help use supported options")
        void whenParsingRbacExamplesThenAllAreValid() {
            val command  = new CommandLine(new BenchmarkCommand());
            val prefix   = "sapl benchmark ";
            val examples = command.getUsageMessage(CommandLine.Help.Ansi.OFF).lines().map(String::strip)
                    .filter(line -> line.startsWith(prefix + "--rbac")).toList();
            assertThat(examples).isNotEmpty()
                    .allSatisfy(line -> command.parseArgs(line.substring(prefix.length()).split("\\s+")));
        }

        @ParameterizedTest(name = "{0} requests latency measurement: {1}")
        @CsvSource({ "--latency,true", "--latency=true,true", "--latency=false,false" })
        @DisplayName("The latency flag enables the latency pass unless explicitly disabled")
        void whenSelectingLatencyThenRunsRequestedPass(String option, boolean enabled) {
            val cmd = new BenchmarkCommand();
            new CommandLine(cmd).parseArgs("--rbac", option);
            assertThat(cmd.benchmarkOptions.latency).isEqualTo(enabled);
        }

        @Test
        @DisplayName("--dir sets policy source directory")
        void whenDirOptionThenPolicySourceDirIsSet() {
            val cmd    = new BenchmarkCommand();
            val parsed = new CommandLine(cmd).parseArgs("--dir", "/tmp/policies", "-s", "1", "-a", "2", "-r", "3");
            assertThat(parsed.<Path>matchedOptionValue("--dir", null)).isEqualTo(Path.of("/tmp/policies"));
        }

        @Test
        @DisplayName("benchmark options have sensible defaults")
        void whenNoOptionsThenDefaultsApplied() {
            val cmd = new BenchmarkCommand();
            new CommandLine(cmd).parseArgs("-s", "\"a\"", "-a", "\"b\"", "-r", "\"c\"");
            assertThat(cmd.benchmarkOptions).satisfies(opts -> {
                assertThat(opts.warmupIterations).isEqualTo(3);
                assertThat(opts.warmupTimeSeconds).isEqualTo(45);
                assertThat(opts.measurementIterations).isEqualTo(5);
                assertThat(opts.measurementTimeSeconds).isEqualTo(45);
                assertThat(opts.threads).isEqualTo(1);
                assertThat(opts.output).isNull();
            });
        }

        @Test
        @DisplayName("all benchmark options are configurable via CLI flags")
        void whenAllBenchmarkOptionsThenAllParsed() {
            val cmd = new BenchmarkCommand();
            new CommandLine(cmd).parseArgs("--warmup-iterations", "10", "--warmup-time", "5",
                    "--measurement-iterations", "20", "--measurement-time", "15", "-t", "8", "-o", "/tmp/results", "-s",
                    "\"a\"", "-a", "\"b\"", "-r", "\"c\"");
            assertThat(cmd.benchmarkOptions).satisfies(opts -> {
                assertThat(opts.warmupIterations).isEqualTo(10);
                assertThat(opts.warmupTimeSeconds).isEqualTo(5);
                assertThat(opts.measurementIterations).isEqualTo(20);
                assertThat(opts.measurementTimeSeconds).isEqualTo(15);
                assertThat(opts.threads).isEqualTo(8);
                assertThat(opts.output).isEqualTo(Path.of("/tmp/results"));
            });
        }

        @MethodSource
        @ParameterizedTest(name = "rejects {0}")
        @DisplayName("mutually exclusive options are rejected")
        void whenMutuallyExclusiveOptionsThenNonZeroExitCode(String description, String[] args) {
            val err = new StringWriter();
            val cmd = new CommandLine(new BenchmarkCommand());
            cmd.setErr(new PrintWriter(err));
            val exitCode = cmd.execute(args);
            assertThat(exitCode).isNotZero();
        }

        static Stream<Arguments> whenMutuallyExclusiveOptionsThenNonZeroExitCode() {
            return Stream.of(arguments("--dir and --bundle", new String[] { "--dir", "/a", "--bundle", "/b" }),
                    arguments("named flags and --file",
                            new String[] { "-s", "\"x\"", "-a", "\"y\"", "-r", "\"z\"", "-f", "input.json" }));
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
            cmd = new CommandLine(new BenchmarkCommand());
            cmd.setOut(new PrintWriter(new StringWriter()));
            cmd.setErr(new PrintWriter(err));
        }

        @Timeout(30)
        @ValueSource(strings = { "noOp", "invalid" })
        @ParameterizedTest(name = "Unknown method {0}")
        @DisplayName("An unknown method is a usage error and produces no results")
        void whenUnknownMethodThenRejectsBeforeBenchmarking(String method, @TempDir Path directory) {
            val output = directory.resolve("results");
            val exit   = cmd.execute("--rbac", "-b", method, "--warmup-iterations", "0", "--measurement-iterations",
                    "1", "--measurement-time", "1", "--latency=false", "-o", output.toString());
            assertThat(exit).isEqualTo(CommandLine.ExitCode.USAGE);
            assertThat(output).doesNotExist();
        }

        @Timeout(30)
        @ParameterizedTest(name = "{0} bundle exits with {1}")
        @CsvSource({ "trusted,0", "untrusted,1", "unsigned,1", "opt-out,0" })
        @DisplayName("The benchmark applies the selected bundle verification policy")
        void whenBenchmarkingABundleThenChecksItsSignature(String scenario, int expected, @TempDir Path directory)
                throws IOException, NoSuchAlgorithmException {
            val generator = KeyPairGenerator.getInstance("Ed25519");
            val key       = generator.generateKeyPair();
            val bundle    = directory.resolve("policies.saplbundle");
            val builder   = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
                    .withPolicy("test.sapl", """
                            policy "test" permit""");
            if ("trusted".equals(scenario) || "untrusted".equals(scenario)) {
                builder.signWith(key.getPrivate(), "test");
            }
            builder.writeTo(bundle);
            val publicKey    = "untrusted".equals(scenario) ? generator.generateKeyPair().getPublic() : key.getPublic();
            val pem          = Files.write(directory.resolve("key.pem"), List.of("-----BEGIN PUBLIC KEY-----",
                    Base64.getEncoder().encodeToString(publicKey.getEncoded()), "-----END PUBLIC KEY-----"));
            val verification = "opt-out".equals(scenario) ? "--no-verify" : "--public-key=" + pem;
            val exit         = cmd.execute("--bundle", bundle.toString(), verification, "-s", "1", "-a", "2", "-r", "3",
                    "--warmup-iterations", "0", "--measurement-iterations", "1", "--measurement-time", "1",
                    "--latency=false");
            assertThat(exit).as("stderr: %s", err).isEqualTo(expected);
        }

        @Test
        @DisplayName("missing subscription returns exit code 1 with error message")
        void whenNoSubscriptionThenExitCode1WithError() {
            assertThat(cmd.execute("--dir", "/tmp/policies")).isEqualTo(1);
            assertThat(err.toString()).contains(BenchmarkCommand.ERROR_SUBSCRIPTION_MISSING);
        }

        @Test
        @DisplayName("non-existent policy directory returns exit code 1")
        void whenInvalidPolicyDirThenExitCode1() {
            assertThat(cmd.execute("--dir", "/nonexistent/path", "-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\""))
                    .isEqualTo(1);
            assertThat(err.toString()).isNotBlank();
        }

        @Test
        @DisplayName("unreadable subscriptions are reported on the error output of the command")
        void whenSubscriptionsUnreadableThenWarningOnErrorOutput(@TempDir Path dir) throws IOException {
            val policies   = Files.createDirectory(dir.resolve("policies"));
            val unreadable = Files.createDirectory(policies.resolve("subscriptions.json"));
            val noFolder   = Files.createFile(dir.resolve("occupied")).resolve("results");
            val cause      = catchThrowableOfType(IOException.class, () -> Files.readString(unreadable));

            assertThat(cmd.execute("--dir", policies.toString(), "-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"",
                    "-o", noFolder.toString())).isEqualTo(1);
            assertThat(err.toString())
                    .contains(BenchmarkCommand.WARN_SUBSCRIPTIONS_UNREADABLE.formatted(unreadable, cause.getMessage()));
        }

    }

}
