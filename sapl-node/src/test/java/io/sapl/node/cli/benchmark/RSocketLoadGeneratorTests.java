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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketServer;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.binary.SaplBinaryCodec;
import lombok.val;
import reactor.core.publisher.Mono;
import reactor.netty.tcp.TcpServer;

@DisplayName("RSocketLoadGenerator")
class RSocketLoadGeneratorTests {

    private CloseableChannel server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.dispose();
            server.onClose().block(Duration.ofSeconds(5));
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("returns null with a clean error and no stack trace when the server is unreachable")
    void whenServerUnreachableThenReturnsNullWithCleanError() throws Exception {
        val sw  = new StringWriter();
        val out = new PrintWriter(sw);
        try (val reserved = portWithoutListener()) {
            val port = reserved.getLocalPort();

            val outcome = RSocketLoadGenerator.run("127.0.0.1", port, null, null, new byte[] { 1 }, 1, 1, 0, 1, 0, out);
            out.flush();

            assertThat(outcome).satisfies(actual -> {
                assertThat(actual.result()).isNull();
                assertThat(actual.failures()).isZero();
            });
            assertThat(sw.toString())
                    .contains(RSocketLoadGenerator.ERROR_CONNECT_FAILED.formatted("rsocket://127.0.0.1:" + port))
                    .doesNotContain("Exception");
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("One second of RSocket warmup precedes the one-second measurement")
    void whenWarmupDurationIsOneSecondThenDoesNotWaitForConvergence() {
        startServer();
        val start   = System.nanoTime();
        val outcome = RSocketLoadGenerator.run("127.0.0.1", server.address().getPort(), null, null, new byte[] { 1 }, 1,
                1, 1, 1, 0, new PrintWriter(new StringWriter()));
        val elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(outcome.result()).isNotNull();
        assertThat(elapsed).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(8));
    }

    @Test
    @Timeout(30)
    @DisplayName("completes a load test over multiple live RSocket connections")
    void whenServerRespondsThenCompletesLoadTestWithoutFailures() {
        startServer();

        val output  = new StringWriter();
        val outcome = RSocketLoadGenerator.run("127.0.0.1", server.address().getPort(), null, null, new byte[] { 1 }, 8,
                2, 0, 1, 0, new PrintWriter(output));

        assertThat(outcome).satisfies(actual -> {
            assertThat(actual.result()).isNotNull().satisfies(result -> assertThat(result.mean()).isPositive());
            assertThat(actual.failures()).isZero();
        });
    }

    @Test
    @Timeout(30)
    @DisplayName("ends the threads that pace a run at a target rate when the run is over")
    void whenPacedRunIsOverThenItsPacerThreadsHaveEnded() {
        startServer();
        val before = PacerThreads.alive();

        RSocketLoadGenerator.run("127.0.0.1", server.address().getPort(), null, null, new byte[] { 1 }, 2, 1, 0, 1, 10,
                new PrintWriter(new StringWriter()));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(PacerThreads.alive()).isSubsetOf(before));
    }

    static Stream<Arguments> refusedFormats() {
        return Stream.of(arguments(SaplBinaryCodec.MIME_TYPE, "SAPL binary", "--protobuf"),
                arguments(null, "protobuf", "--binary"));
    }

    @Timeout(30)
    @MethodSource("refusedFormats")
    @ParameterizedTest(name = "{1}")
    @DisplayName("ends with an error naming the other format when the server refuses the payload format")
    void whenServerRefusesThePayloadFormatThenTheLoadTestEndsWithAnError(String dataMimeType, String format,
            String otherOption) {
        server = RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
            @Override
            public Mono<Payload> requestResponse(Payload payload) {
                payload.release();
                return Mono.error(new InvalidException("The server of the test does not read the payload."));
            }
        })).bind(TcpServerTransport.create(TcpServer.create().host("127.0.0.1").port(0))).block(Duration.ofSeconds(5));
        assertThat(server).isNotNull();
        val port = server.address().getPort();
        val out  = new PrintWriter(new StringWriter());

        assertThatThrownBy(() -> RSocketLoadGenerator.run("127.0.0.1", port, null, dataMimeType, new byte[] { 1 }, 1, 1,
                0, 1, 0, out)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(RSocketLoadGenerator.ERROR_FORMAT_REFUSED.formatted(format, otherOption));
    }

    /**
     * A socket bound to a port of the loopback interface that never listens.
     * While it is open, no other process gets the port and a connection to it
     * is refused.
     */
    private static Socket portWithoutListener() throws IOException {
        val socket = new Socket();
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        return socket;
    }

    private void startServer() {
        server = RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
            @Override
            public Mono<Payload> requestResponse(Payload payload) {
                payload.release();
                return Mono.just(DefaultPayload.create("permit"));
            }
        })).bind(TcpServerTransport.create(TcpServer.create().host("127.0.0.1").port(0))).block(Duration.ofSeconds(5));
        assertThat(server).isNotNull();
    }
}
