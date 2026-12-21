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
package io.sapl.node.cli.benchmark;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

import lombok.val;

@DisplayName("HttpLoadGenerator")
class HttpLoadGeneratorTests {

    @Test
    @Timeout(60)
    @DisplayName("One second of HTTP warmup precedes the one-second measurement")
    void whenWarmupDurationIsOneSecondThenDoesNotWaitForConvergence() throws IOException {
        val server = serverAnswering(200);
        try (val out = new PrintWriter(new StringWriter())) {
            val url     = "http://127.0.0.1:" + server.getAddress().getPort();
            val start   = System.nanoTime();
            val outcome = HttpLoadGenerator.run(url, "{}".getBytes(UTF_8), 1, 1, 1, 0, false, out);
            val elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertThat(outcome.result()).isNotNull();
            assertThat(elapsed).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(8));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("counts non-2xx responses as failures so the run reports failure")
    void whenServerReturnsErrorStatusThenFailuresCounted() throws Exception {
        val server = serverAnswering(403);
        try {
            val baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            val sw      = new StringWriter();
            val out     = new PrintWriter(sw);

            val outcome = HttpLoadGenerator.run(baseUrl, "{}".getBytes(UTF_8), 1, 0, 1, 0, false, out);
            out.flush();

            assertThat(outcome).satisfies(actual -> {
                assertThat(actual.result()).isNotNull();
                assertThat(actual.failures()).isPositive();
            });
            assertThat(sw.toString()).contains("failed");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("ends the threads that pace a run at a target rate when the run is over")
    void whenPacedRunIsOverThenItsPacerThreadsHaveEnded() throws Exception {
        val server = serverAnswering(200);
        try (val out = new PrintWriter(new StringWriter())) {
            val baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            val before  = PacerThreads.alive();

            HttpLoadGenerator.run(baseUrl, "{}".getBytes(UTF_8), 2, 0, 1, 10, false, out);

            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(PacerThreads.alive()).isSubsetOf(before));
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer serverAnswering(int status) throws IOException {
        val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return server;
    }
}
