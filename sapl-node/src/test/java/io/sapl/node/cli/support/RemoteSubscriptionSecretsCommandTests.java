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
package io.sapl.node.cli.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.sun.net.httpserver.HttpServer;

import io.sapl.node.cli.commands.CheckCommand;
import io.sapl.node.cli.commands.DecideCommand;
import io.sapl.node.cli.commands.DecideOnceCommand;
import lombok.val;
import picocli.CommandLine;

@DisplayName("Secrets of the subscription with --remote and without --seal-to")
class RemoteSubscriptionSecretsCommandTests {

    private final AtomicInteger requestsAtPdp = new AtomicInteger();
    private HttpServer          pdp;

    @BeforeEach
    void startPdp() throws IOException {
        pdp = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        pdp.createContext("/", exchange -> {
            requestsAtPdp.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        pdp.start();
    }

    @AfterEach
    void stopPdp() {
        pdp.stop(0);
    }

    static Stream<Arguments> commands() {
        return Stream.of(arguments("decide", (Supplier<Callable<Integer>>) DecideCommand::new),
                arguments("decide-once", (Supplier<Callable<Integer>>) DecideOnceCommand::new),
                arguments("check", (Supplier<Callable<Integer>>) CheckCommand::new));
    }

    @MethodSource("commands")
    @ParameterizedTest(name = "{0}")
    @DisplayName("the command fails before anything is sent and the error names --seal-to and --allow-unsealed-subscription-secrets")
    void whenSecretsWithoutSealToThenCommandFailsWithExplanationAndNothingIsSent(String name,
            Supplier<Callable<Integer>> command) {
        val err = new StringWriter();
        val url = "http://localhost:" + pdp.getAddress().getPort();

        val exitCode = new CommandLine(command.get()).setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(err)).execute("--remote", "--insecure", "--url", url, "-s", "\"a\"", "-a",
                        "\"b\"", "-r", "\"c\"", "--secrets", "{\"apiKey\":\"x\"}");

        assertThat(new Object[] { exitCode, err.toString().strip(), requestsAtPdp.get() }).containsExactly(1,
                PdpSetup.ERROR_SECRETS_WITHOUT_SEAL_TO, 0);
    }
}
