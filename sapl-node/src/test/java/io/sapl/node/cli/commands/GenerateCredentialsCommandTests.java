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

import static io.sapl.node.cli.support.ShellQuoting.posix;
import static io.sapl.node.cli.support.ShellQuoting.powerShell;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ByteArrayResource;

import lombok.val;
import picocli.CommandLine;

@DisplayName("Credential generation")
class GenerateCredentialsCommandTests {

    private static final Pattern PASSWORD_LINE = Pattern.compile("Password: (.+)\\R");
    private static final Pattern USERNAME_LINE = Pattern.compile("Username: (.+)\\R");

    private static String group(Pattern pattern, String haystack) {
        val matcher = pattern.matcher(haystack);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static String generate(String... args) {
        val out = new StringWriter();
        val cmd = new CommandLine(new GenerateCredentialsCommand());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(new StringWriter()));
        val exitCode = cmd.execute(args);
        assertThat(exitCode).isZero();
        return out.toString();
    }

    @ValueSource(strings = { "basic", "apikey" })
    @ParameterizedTest(name = "{0} preserves both IDs")
    @DisplayName("The application.yml snippet preserves quotes, backslashes and line breaks in IDs")
    void whenIdsContainYamlSyntaxThenTheGeneratedConfigurationRoundTrips(String command) {
        val user   = "team\"blue";
        val pdp    = "west\\branch\nsecond";
        val output = generate(command, "-i", user, "-p", pdp);
        val start  = output.indexOf("io.sapl.node:");
        val yaml   = output.substring(start, output.indexOf(System.lineSeparator().repeat(2), start));
        val loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)));
        assertThat(loader.getObject()).containsEntry("io.sapl.node.users[0].id", user)
                .containsEntry("io.sapl.node.users[0].pdpId", pdp);
    }

    @Test
    @DisplayName("The API key instructions identify both required settings")
    void whenGeneratingAnApiKeyThenExplainsTheRequiredPair() {
        assertThat(generate("apikey")).contains("The server requires both 'apiKeyId' and 'apiKey'.")
                .doesNotContain("slow scan");
    }

    @RepeatedTest(50)
    @DisplayName("prints copy-paste-safe bash and PowerShell curl examples for the generated password")
    void whenGeneratingBasicCredentialsThenPerShellExamplesAreCopyPasteSafe() {
        val output     = generate("basic");
        val username   = group(USERNAME_LINE, output);
        val password   = group(PASSWORD_LINE, output);
        val credential = username + ":" + password;

        assertThat(output).contains("bash/POSIX", "PowerShell").contains("curl").contains(posix(credential))
                .contains(powerShell(credential));
    }
}
