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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("decide-once integration")
class DecideOnceIntegrationTests extends AbstractCliIntegrationTests {

    static Stream<Arguments> reports() {
        return Stream.of("", "-q", "-v")
                .flatMap(flag -> Stream.of(arguments(flag, "--trace", "New Decision (trace)"),
                        arguments(flag, "--text-report", "=== PDP Decision ==="),
                        arguments(flag, "--json-report", "New Decision (report)")));
    }

    @MethodSource("reports")
    @ParameterizedTest(name = "sapl {0} decide-once {1}")
    @DisplayName("Requested reports go to standard error at every verbosity")
    void whenReportRequestedThenDecisionStaysOnStandardOutput(String flag, String option, String heading,
            @TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("test.sapl"), "policy \"test\" permit");
        val args = new ArrayList<String>();
        if (!flag.isEmpty()) {
            args.add(flag);
        }
        args.addAll(List.of("decide-once", "--dir", directory.toString(), "-s", "1", "-a", "2", "-r", "3", option));
        assertThat(SaplNodeApplication.run(args.toArray(String[]::new))).isZero();
        assertThat(capturedOutput()).isEqualTo("{\"decision\":\"PERMIT\"}");
        assertThat(capturedError()).contains(heading);
    }

    @Nested
    @DisplayName("directory mode with named flags")
    class DirectoryWithNamedFlagsTests {

        @TempDir
        Path policyDir;

        @Test
        @DisplayName("permit-all policy outputs PERMIT JSON")
        void whenPermitPolicyThenPermitJson() throws IOException {
            Files.writeString(policyDir.resolve("test.sapl"), "policy \"test\" permit");

            val exitCode = SaplNodeApplication.run(new String[] { "decide-once", "--dir", policyDir.toString(), "-s",
                    "\"alice\"", "-a", "\"read\"", "-r", "\"document\"" });

            assertThat(exitCode).isZero();
            assertThat(capturedOutput()).isEqualTo("{\"decision\":\"PERMIT\"}");
        }

        @Test
        @DisplayName("non-matching policy produces decision output")
        void whenNoPolicyMatchesThenOutputContainsDecision() throws IOException {
            Files.writeString(policyDir.resolve("test.sapl"), "policy \"restricted\" permit subject == \"admin\";");

            val exitCode = SaplNodeApplication.run(new String[] { "decide-once", "--dir", policyDir.toString(), "-s",
                    "\"alice\"", "-a", "\"read\"", "-r", "\"document\"" });

            assertThat(exitCode).isZero();
            assertThat(capturedOutput()).contains("\"decision\":");
        }

        @Test
        @DisplayName("JSON object subject is accessible in policy conditions")
        void whenJsonObjectSubjectThenPolicyMatchesFields() throws IOException {
            Files.writeString(policyDir.resolve("test.sapl"), "policy \"by-name\" permit subject.name == \"alice\";");

            val exitCode = SaplNodeApplication.run(new String[] { "decide-once", "--dir", policyDir.toString(), "-s",
                    "{\"name\":\"alice\"}", "-a", "\"read\"", "-r", "\"document\"" });

            assertThat(exitCode).isZero();
            assertThat(capturedOutput()).isEqualTo("{\"decision\":\"PERMIT\"}");
        }
    }

    @Nested
    @DisplayName("directory mode with file input")
    class DirectoryWithFileInputTests {

        @TempDir
        Path policyDir;

        @Test
        @DisplayName("subscription from JSON file produces correct decision")
        void whenSubscriptionFileThenCorrectDecision() throws IOException {
            Files.writeString(policyDir.resolve("test.sapl"), "policy \"test\" permit");
            val subscriptionFile = policyDir.resolve("request.json");
            Files.writeString(subscriptionFile, SUBSCRIPTION_JSON);

            val exitCode = SaplNodeApplication.run(
                    new String[] { "decide-once", "--dir", policyDir.toString(), "-f", subscriptionFile.toString() });

            assertThat(exitCode).isZero();
            assertThat(capturedOutput()).isEqualTo("{\"decision\":\"PERMIT\"}");
        }
    }

    @Nested
    @DisplayName("directory mode with stdin input")
    class DirectoryWithStdinInputTests {

        @TempDir
        Path policyDir;

        private InputStream originalIn;

        @BeforeEach
        void captureStdin() {
            originalIn = System.in;
        }

        @AfterEach
        void restoreStdin() {
            System.setIn(originalIn);
        }

        @Test
        @DisplayName("-f - reads subscription from stdin")
        void whenStdinInputThenCorrectDecision() throws IOException {
            Files.writeString(policyDir.resolve("test.sapl"), "policy \"test\" permit");
            System.setIn(new ByteArrayInputStream(SUBSCRIPTION_JSON.getBytes(StandardCharsets.UTF_8)));

            val exitCode = SaplNodeApplication
                    .run(new String[] { "decide-once", "--dir", policyDir.toString(), "-f", "-" });

            assertThat(exitCode).isZero();
            assertThat(capturedOutput()).isEqualTo("{\"decision\":\"PERMIT\"}");
        }
    }

}
