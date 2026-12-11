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
package io.sapl.node.it.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.sapl.node.SaplNodeBuildInfo;
import lombok.val;

/**
 * Runs the test command from the executable jar of the node, the way an
 * operator starts it with {@code java -jar}. The jar keeps its libraries as
 * nested jars, which a test on the class path of the build does not see.
 */
@DisplayName("test command run from the executable jar of the node")
class TestCommandExecutableJarIT {

    private static final Path EXECUTABLE_JAR = Path.of("target", "sapl-node-" + SaplNodeBuildInfo.version() + ".jar")
            .toAbsolutePath();
    private static final Path JAVA           = Path.of(System.getProperty("java.home"), "bin", "java");

    private static final long NODE_TIMEOUT_SECONDS = 120;

    private static final String POLICY = """
            policy "greet"
            permit
                action == "greet";
            """;

    private static final String POLICY_TEST = """
            requirement "greeting permitted" {
                given
                    - document "greet"
                scenario "when greeting"
                    when "alice" attempts "greet" on "world"
                    expect permit;
            }
            """;

    @Test
    @DisplayName("the HTML coverage report is written together with the assets its pages load")
    void whenTestsRunWithOutputDirectoryThenHtmlReportIsWrittenWithItsAssets(@TempDir Path workDirectory)
            throws Exception {
        val policies = Files.createDirectory(workDirectory.resolve("policies"));
        Files.writeString(policies.resolve("greet.sapl"), POLICY);
        Files.writeString(policies.resolve("greet.sapltest"), POLICY_TEST);
        val report     = workDirectory.resolve("report");
        val nodeOutput = workDirectory.resolve("node-output.log");

        val node = new ProcessBuilder(JAVA.toString(), "-jar", EXECUTABLE_JAR.toString(), "test", "--dir",
                policies.toString(), "--output", report.toString()).redirectErrorStream(true)
                .redirectOutput(nodeOutput.toFile()).start();
        if (!node.waitFor(NODE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            node.destroyForcibly().waitFor();
        }

        val printed = Files.readString(nodeOutput);
        val assets  = report.resolve("html").resolve("assets").resolve("lib");
        assertThat(node.exitValue()).as("exit code of the node, which printed: %s", printed).isZero();
        assertThat(List.of(report.resolve("html").resolve("report.html"), assets.resolve("js/codemirror.js"),
                assets.resolve("js/addon/mode/simple.js"), assets.resolve("css/codemirror.css")))
                .allSatisfy(file -> assertThat(file).isNotEmptyFile());
    }

}
