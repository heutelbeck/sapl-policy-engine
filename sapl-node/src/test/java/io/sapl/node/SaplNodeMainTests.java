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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.env.SimpleCommandLinePropertySource;

import ch.qos.logback.core.joran.spi.JoranException;

import lombok.val;

@DisplayName("SAPL Node entry point")
@ResourceLock(value = SYSTEM_OUT, mode = ResourceAccessMode.READ_WRITE)
class SaplNodeMainTests {

    private PrintStream originalOut;

    @BeforeEach
    void suppressOutput() {
        originalOut = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreOutput() throws JoranException {
        System.setOut(originalOut);
        AbstractCliIntegrationTests.restoreTestLogging();
    }

    @ValueSource(strings = { "apikey", "basic" })
    @DisplayName("generating credentials exits with zero")
    @ParameterizedTest(name = "generate {0} exits with zero")
    void whenGenerateCommandThenReturnsZero(String credentialType) {
        val exitCode = SaplNodeApplication.run(new String[] { "generate", credentialType });
        assertThat(exitCode).isZero();
    }

    static Stream<Arguments> serverModeCases() {
        return Stream.of(arguments("no arguments", new String[] {}, true),
                arguments("quiet group", new String[] { "--quiet", "bundle" }, false),
                arguments("verbose group", new String[] { "--verbose", "bundle" }, false),
                arguments("verbose server", new String[] { "-v", "server", "--no-auth" }, true),
                arguments("quiet server", new String[] { "-q", "server" }, true),
                arguments("server help", new String[] { "--verbose", "server", "--help" }, false),
                arguments("conflicting flags", new String[] { "--quiet", "-v", "server" }, false),
                arguments("server", new String[] { "server" }, true),
                arguments("property override", new String[] { "--server.port=9000" }, true),
                arguments("mistyped subcommand", new String[] { "bundel", "create" }, false),
                arguments("subcommand", new String[] { "generate" }, false),
                arguments("help flag", new String[] { "--help" }, false));
    }

    @MethodSource("serverModeCases")
    @ParameterizedTest(name = "{0} gives server mode {2}")
    @DisplayName("the arguments decide whether the node runs as a server")
    void whenArgumentsGivenThenServerModeIsDecided(String description, String[] arguments, boolean serverMode) {
        assertThat(SaplNodeApplication.isServerMode(arguments)).isEqualTo(serverMode);
    }

    @ParameterizedTest(name = "{0} sets {1} to {2}")
    @CsvSource({ "--no-auth, io.sapl.node.allowNoAuth, true", "--no-pdp-api, io.sapl.node.pdpApi.enabled, false",
            "--no-attribute-api, io.sapl.node.attributeApi.enabled, false" })
    @DisplayName("a shortcut flag sets its property for the server")
    void whenShortcutGivenThenServerGetsItsProperty(String flag, String property, String value) {
        val arguments = SaplNodeApplication.expandShortcuts(new String[] { "--server.port=9000", flag });

        assertThat(new SimpleCommandLinePropertySource(arguments)).satisfies(source -> {
            assertThat(source.getProperty(property)).isEqualTo(value);
            assertThat(source.getProperty("server.port")).isEqualTo("9000");
        });
    }

}
