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

import static io.sapl.node.cli.commands.TestCommand.ERROR_INVALID_THRESHOLD;
import static io.sapl.node.cli.commands.TestCommand.ERROR_NO_POLICIES_FOUND;
import static io.sapl.node.cli.commands.TestCommand.ERROR_NO_TESTS_FOUND;
import static io.sapl.node.cli.commands.TestCommand.ERROR_QUALITY_GATE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.test.coverage.CoverageMetric;
import lombok.val;
import picocli.CommandLine;

@DisplayName("test command")
class TestCommandTests {

    private static final String POLICY = """
            policy "greet"
            permit
                action == "greet";
            """;

    private static final String TEST_PASSING = """
            requirement "greeting permitted" {
                given
                    - document "greet"
                scenario "when greeting"
                    when "alice" attempts "greet" on "world"
                    expect permit;
            }
            """;

    /**
     * Each part of this set takes one of its branches only, and the
     * policy greet never applies to the scenario of TEST_READING, so that every
     * metric stays below 100%.
     */
    private static final String GUARD_SET = """
            subject enforced schema { "type": "string" }
            set "guard"
            first or abstain errors propagate
            for action == "read"
            policy "reader" permit
                subject == "alice";
            """;

    private static final String TEST_READING = """
            requirement "reading permitted" {
                scenario "when reading"
                    when "alice" attempts "read" on "world"
                    expect permit;
            }
            """;

    private static final String TEST_FAILING = """
            requirement "greeting denied" {
                given
                    - document "greet"
                scenario "when greeting"
                    when "alice" attempts "greet" on "world"
                    expect deny;
            }
            """;

    private static CommandLine newCommand(StringWriter out, StringWriter err) {
        val cmd = new CommandLine(new TestCommand());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd;
    }

    @Nested
    @DisplayName("argument parsing")
    class ArgumentParsingTests {

        @Test
        @DisplayName("--help produces help text and exits with code 0")
        void whenHelpThenExitZeroWithHelpText() {
            val out = new StringWriter();
            val cmd = new CommandLine(new TestCommand());
            cmd.setOut(new PrintWriter(out));
            val exitCode = cmd.execute("--help");

            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("test", "--dir", "--testdir", "--output", "--sonar").contains(
                    Arrays.stream(CoverageMetric.values()).map(metric -> "--" + metric.optionName()).toList());
        }

    }

    @Nested
    @DisplayName("error handling")
    class ErrorHandlingTests {

        @Test
        @DisplayName("empty directory returns exit code 1 with error message")
        void whenEmptyDirThenExitCode1(@TempDir Path tempDir) {
            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString());

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).contains(ERROR_NO_POLICIES_FOUND.formatted(tempDir));
        }

        @Test
        @DisplayName("directory with policies but no tests returns exit code 1")
        void whenPoliciesButNoTestsThenExitCode1(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("test.sapl"), "policy \"p\" permit");

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString());

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).contains(ERROR_NO_TESTS_FOUND.formatted(tempDir));
        }

        @Test
        @DisplayName("nonexistent directory returns exit code 1")
        void whenNonexistentDirThenExitCode1(@TempDir Path tempDir) {
            val nonexistent = tempDir.resolve("does-not-exist");
            val out         = new StringWriter();
            val err         = new StringWriter();
            val cmd         = newCommand(out, err);
            val exitCode    = cmd.execute("--dir", nonexistent.toString());

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).isNotBlank();
        }

        @Test
        @DisplayName("an unreadable discovered file returns exit code 1 with the read-error message")
        void whenDiscoveredFileUnreadableThenExitCode1(@TempDir Path tempDir) throws Exception {
            // Invalid UTF-8 makes Files.readString throw after discovery has found the
            // file.
            Files.write(tempDir.resolve("broken.sapl"), new byte[] { (byte) 0xFF, (byte) 0xFE });
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);
            val out = new StringWriter();
            val err = new StringWriter();
            val cmd = newCommand(out, err);

            val exitCode = cmd.execute("--dir", tempDir.toString());

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).isNotBlank();
        }

    }

    @Nested
    @DisplayName("test execution")
    class ExecutionTests {

        @Test
        @DisplayName("passing tests return exit code 0")
        void whenAllTestsPassThenExitCode0(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html");

            assertThat(exitCode).as("stdout: %s, stderr: %s", out, err).isZero();
            assertThat(out.toString()).contains("PASS", "1 passed");
        }

        @Test
        @DisplayName("failing tests return exit code 3")
        void whenTestsFailThenExitCode3(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_FAILING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html");

            assertThat(exitCode).isEqualTo(3);
            assertThat(out.toString()).contains("FAIL", "1 failed");
        }

    }

    @Nested
    @DisplayName("--testdir option")
    class TestdirTests {

        @Test
        @DisplayName("discovers policies from --dir and tests from --testdir")
        void whenTestdirSetThenDiscoversSeparately(@TempDir Path tempDir) throws Exception {
            val policyDir = tempDir.resolve("policies");
            val testDir   = tempDir.resolve("tests");
            Files.createDirectories(policyDir);
            Files.createDirectories(testDir);
            Files.writeString(policyDir.resolve("greet.sapl"), POLICY);
            Files.writeString(testDir.resolve("greet.sapltest"), TEST_PASSING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", policyDir.toString(), "--testdir", testDir.toString(), "--output",
                    tempDir.resolve("coverage").toString(), "--no-html");

            assertThat(exitCode).as("stdout: %s, stderr: %s", out, err).isZero();
            assertThat(out.toString()).contains("PASS", "1 passed");
        }

        @Test
        @DisplayName("missing test files in --testdir returns exit code 1")
        void whenTestdirEmptyThenExitCode1(@TempDir Path tempDir) throws Exception {
            val policyDir = tempDir.resolve("policies");
            val testDir   = tempDir.resolve("tests");
            Files.createDirectories(policyDir);
            Files.createDirectories(testDir);
            Files.writeString(policyDir.resolve("greet.sapl"), POLICY);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", policyDir.toString(), "--testdir", testDir.toString());

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).contains(ERROR_NO_TESTS_FOUND.formatted(testDir));
        }

    }

    @Nested
    @DisplayName("quality gate")
    class QualityGateTests {

        @Test
        @DisplayName("quality gate met returns exit code 0")
        void whenQualityGateMetThenExitCode0(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html", "--document-hit-ratio", "1");

            assertThat(exitCode).as("stdout: %s, stderr: %s", out, err).isZero();
            assertThat(out.toString()).as("stdout: %s, stderr: %s", out, err).contains("Coverage:",
                    "Document Hit Ratio", "PASS");
        }

        @Test
        @DisplayName("quality gate not met returns exit code 4")
        void whenQualityGateNotMetThenExitCode4(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html", "--branch-coverage-ratio", "100");

            assertThat(exitCode).isEqualTo(4);
            assertThat(err.toString()).contains(ERROR_QUALITY_GATE_FAILED);
        }

        @Test
        @DisplayName("test failures take precedence over quality gate")
        void whenTestsFailAndQualityGateNotMetThenExitCode3(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_FAILING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html", "--branch-coverage-ratio", "100");

            assertThat(exitCode).isEqualTo(3);
        }

        @Test
        @DisplayName("an invalid command line returns exit code 2, which no test result uses")
        void whenOptionUnknownThenExitCode2(@TempDir Path tempDir) {
            val cmd = newCommand(new StringWriter(), new StringWriter());

            assertThat(cmd.execute("--dir", tempDir.toString(), "--no-such-option")).isEqualTo(2);
        }

        @EnumSource(CoverageMetric.class)
        @ParameterizedTest(name = "{0}")
        @DisplayName("every metric has a threshold that fails the gate when it is not met")
        void whenAMetricIsBelowItsThresholdThenExitCode4(CoverageMetric metric, @TempDir Path tempDir)
                throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("guard.sapl"), GUARD_SET);
            Files.writeString(tempDir.resolve("guard.sapltest"), TEST_READING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html", "--" + metric.optionName(), "100");

            assertThat(exitCode).as("stdout: %s, stderr: %s", out, err).isEqualTo(4);
            assertThat(out.toString()).contains(metric.getLabel(), "FAIL");
        }

        static Stream<Arguments> invalidThresholds() {
            return Arrays.stream(CoverageMetric.values())
                    .flatMap(metric -> Stream
                            .of(101.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
                            .map(value -> arguments(metric, value)));
        }

        @MethodSource("invalidThresholds")
        @ParameterizedTest(name = "{0} at {1}")
        @DisplayName("invalid threshold returns exit code 1")
        void whenInvalidThresholdThenExitCode1(CoverageMetric metric, float threshold, @TempDir Path tempDir) {
            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val option   = "--" + metric.optionName();
            val exitCode = cmd.execute("--dir", tempDir.toString(), option, Float.toString(threshold));

            assertThat(exitCode).isEqualTo(1);
            assertThat(err.toString()).contains(ERROR_INVALID_THRESHOLD.formatted(option, threshold));
        }

        @ValueSource(strings = { "--condition-hit-ratio" })
        @ParameterizedTest(name = "{0}")
        @DisplayName("the replaced ratio options are unknown")
        void whenAReplacedRatioOptionIsGivenThenExitCode2(String option, @TempDir Path tempDir) {
            val cmd = newCommand(new StringWriter(), new StringWriter());

            assertThat(cmd.execute("--dir", tempDir.toString(), option, "50")).isEqualTo(2);
        }

    }

    @Nested
    @DisplayName("report generation")
    class ReportGenerationTests {

        @Test
        @DisplayName("writes the coverage only to the output directory and none to the working directory")
        void whenTestsRunThenNoCoverageFileIsWrittenToTheWorkingDirectory(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);
            val workingDirectoryFile = Path.of("target", "sapl-coverage", "coverage.ndjson");
            val sizeBefore           = Files.exists(workingDirectoryFile) ? Files.size(workingDirectoryFile) : 0L;

            val exitCode = newCommand(new StringWriter(), new StringWriter()).execute("--dir", tempDir.toString(),
                    "--output", tempDir.resolve("coverage").toString(), "--no-html");

            val sizeAfter = Files.exists(workingDirectoryFile) ? Files.size(workingDirectoryFile) : 0L;
            assertThat(exitCode).isZero();
            assertThat(tempDir.resolve("coverage").resolve("coverage.ndjson")).exists();
            assertThat(sizeAfter).isEqualTo(sizeBefore);
        }

        @Test
        @DisplayName("--sonar generates SonarQube report")
        void whenSonarEnabledThenGeneratesReport(@TempDir Path tempDir) throws Exception {
            Files.writeString(tempDir.resolve("greet.sapl"), POLICY);
            Files.writeString(tempDir.resolve("greet.sapltest"), TEST_PASSING);

            val out      = new StringWriter();
            val err      = new StringWriter();
            val cmd      = newCommand(out, err);
            val exitCode = cmd.execute("--dir", tempDir.toString(), "--output", tempDir.resolve("coverage").toString(),
                    "--no-html", "--sonar");

            assertThat(exitCode).as("stdout: %s, stderr: %s", out, err).isZero();
            assertThat(out.toString()).contains("SonarQube coverage report:");
            assertThat(tempDir.resolve("coverage/sonar/sonar-generic-coverage.xml")).exists();
        }

    }

}
