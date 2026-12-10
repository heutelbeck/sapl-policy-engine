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
package io.sapl.attributes.http;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.ScriptedServer.Script;
import lombok.val;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import okio.ByteString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import static io.sapl.attributes.http.BlockingWebClient.DEFAULT_MAX_RESPONSE_BYTES;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_CONNECT_FAILED;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_REQUEST_FAILED;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_REQUEST_TIMED_OUT;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_TLS_FAILED;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_WEB_SOCKET_BINARY_MESSAGE;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_WEB_SOCKET_FAILED;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_WEB_SOCKET_HANDSHAKE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(10)
@DisplayName("BlockingWebClient failures of the server")
class BlockingWebClientFailureTests {

    private static final JsonMapper MAPPER             = JsonMapper.builder().build();
    private static final Duration   TIMEOUT            = Duration.ofSeconds(5L);
    private static final Duration   SHORT_READ_TIMEOUT = Duration.ofMillis(200L);
    private static final String     EVENT_STREAM       = "text/event-stream";
    private static final String     JSON               = "application/json";

    private static final BiFunction<BlockingWebClient, ObjectValue, Stream<Value>> ONE_VALUE  = (client,
            settings) -> client.httpRequest("GET", settings);
    private static final BiFunction<BlockingWebClient, ObjectValue, Stream<Value>> EVENTS     = (client,
            settings) -> client.httpRequest("GET", withAccept(settings, EVENT_STREAM));
    private static final BiFunction<BlockingWebClient, ObjectValue, Stream<Value>> WEB_SOCKET = BlockingWebClient::consumeWebSocket;

    private HttpClient httpClient;

    @BeforeEach
    void setUp() {
        httpClient = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        httpClient.shutdownNow();
    }

    private BlockingWebClient clientWithReadTimeout(Duration readTimeout) {
        return new BlockingWebClient(MAPPER, httpClient, DEFAULT_MAX_RESPONSE_BYTES, readTimeout);
    }

    private static ObjectValue settings(String baseUrl) {
        return ObjectValue.builder().put(BlockingWebClient.BASE_URL, Value.of(baseUrl)).build();
    }

    private static ObjectValue withAccept(ObjectValue settings, String accept) {
        return ObjectValue.builder().putAll(settings).put(BlockingWebClient.ACCEPT_MEDIATYPE, Value.of(accept)).build();
    }

    private static Socket portWithoutListener() throws IOException {
        val socket = new Socket();
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        return socket;
    }

    @Nested
    @DisplayName("time limits")
    class TimeLimits {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a server that takes longer than the read timeout for the answer to a one-value request gives a timeout error value, and the client hangs up")
        void whenOneValueAnswerTakesLongerThanReadTimeoutThenErrorValueAndHangUp(String name, Script script)
                throws IOException {
            val client = clientWithReadTimeout(SHORT_READ_TIMEOUT);
            try (val server = ScriptedServer.answering(script)) {
                val stream = client.httpRequest("GET", settings(server.url("http")));

                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                        .awaitsNext(Value.error(ERROR_REQUEST_TIMED_OUT)).awaitsCompletion();
                assertThat(server.clientHungUp()).succeedsWithin(TIMEOUT);
            }
        }

        static java.util.stream.Stream<Arguments> whenOneValueAnswerTakesLongerThanReadTimeoutThenErrorValueAndHangUp() {
            final Script noAnswer      = connection -> {};
            final Script stalledBody   = connection -> connection.write("""
                    HTTP/1.1 200 OK\r
                    Content-Type: application/json\r
                    Content-Length: 7\r
                    \r
                    {"a\"""");
            final Script tricklingBody = connection -> {
                                           connection.write("""
                                                   HTTP/1.1 200 OK\r
                                                   Content-Type: application/json\r
                                                   Connection: close\r
                                                   \r
                                                   """);
                                           do {
                                               connection.write(" ");
                                           } while (connection.stayIdleFor(Duration.ofMillis(20L)));
                                       };
            return java.util.stream.Stream.of(arguments("no answer", noAnswer),
                    arguments("a body that stalls after the response headers", stalledBody),
                    arguments("a body that keeps arriving byte by byte", tricklingBody));
        }

        @Test
        @DisplayName("a server that never answers a request for server-sent events gives a timeout error value, and the client hangs up")
        void whenEventStreamIsNeverAnsweredThenErrorValueAndHangUp() throws IOException {
            val client = clientWithReadTimeout(SHORT_READ_TIMEOUT);
            try (val server = ScriptedServer.answering(connection -> {})) {
                val stream = EVENTS.apply(client, settings(server.url("http")));

                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                        .awaitsNext(Value.error(ERROR_REQUEST_TIMED_OUT)).awaitsCompletion();
                assertThat(server.clientHungUp()).succeedsWithin(TIMEOUT);
            }
        }

        @Test
        @DisplayName("server-sent events that keep arriving for longer than the read timeout are all delivered, the stream stays open until the server ends it")
        void whenEventsArriveForLongerThanReadTimeoutThenStreamStaysOpen() throws IOException {
            val readTimeout = Duration.ofMillis(500L);
            val client      = clientWithReadTimeout(readTimeout);
            try (val server = ScriptedServer.answering(connection -> {
                connection.write("""
                        HTTP/1.1 200 OK\r
                        Content-Type: text/event-stream\r
                        Connection: close\r
                        \r
                        data:1

                        """);
                if (connection.stayIdleFor(readTimeout.multipliedBy(3L))) {
                    connection.write("""
                            data:2

                            """);
                }
                connection.hangUp();
            })) {
                val stream = EVENTS.apply(client, settings(server.url("http")));

                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT).awaitsNext(Value.of(1))
                        .awaitsNext(Value.of(2)).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("a WebSocket that stays silent for longer than the read timeout stays open and delivers the message that comes then")
        void whenWebSocketIsSilentForLongerThanReadTimeoutThenItStaysOpen() throws IOException {
            val readTimeout = Duration.ofMillis(500L);
            val client      = clientWithReadTimeout(readTimeout);
            try (val server = ScriptedServer.answering(connection -> {
                connection.acceptWebSocket();
                if (connection.stayIdleFor(readTimeout.multipliedBy(3L))) {
                    connection.sendWebSocketText("1");
                }
            }); val stream = client.consumeWebSocket(settings(server.url("ws")))) {
                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT).awaitsNext(Value.of(1));
            }
        }

        @Test
        @DisplayName("a server that never answers the WebSocket handshake gives a timeout error value, the call returns, and the client hangs up")
        void whenWebSocketHandshakeIsNeverAnsweredThenErrorValueAndHangUp() throws IOException {
            val client = clientWithReadTimeout(SHORT_READ_TIMEOUT);
            try (val server = ScriptedServer.answering(connection -> {})) {
                val request = settings(server.url("ws"));
                val opening = CompletableFuture.supplyAsync(() -> client.consumeWebSocket(request));

                assertThat(opening).succeedsWithin(TIMEOUT).satisfies(stream -> StreamAssertions.assertThat(stream)
                        .withinTimeout(TIMEOUT).awaitsNext(Value.error(ERROR_REQUEST_TIMED_OUT)).awaitsCompletion());
                assertThat(server.clientHungUp()).succeedsWithin(TIMEOUT);
            }
        }
    }

    @Nested
    @DisplayName("failures of the transport")
    class TransportFailures {

        private MockWebServer     server;
        private BlockingWebClient client;

        @BeforeEach
        void setUp() throws IOException {
            server = new MockWebServer();
            server.start();
            client = new BlockingWebClient(MAPPER, httpClient);
        }

        @AfterEach
        void tearDown() throws IOException {
            server.shutdown();
        }

        private String url(String scheme) {
            return "%s://localhost:%d".formatted(scheme, server.getPort());
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a connection that is refused is an error value that tells so")
        void whenConnectionIsRefusedThenConnectFailed(String name, String scheme,
                BiFunction<BlockingWebClient, ObjectValue, Stream<Value>> request) throws IOException {
            try (val reserved = portWithoutListener()) {
                val stream = request.apply(client,
                        settings("%s://127.0.0.1:%d".formatted(scheme, reserved.getLocalPort())));

                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT).awaitsNext(Value.error(ERROR_CONNECT_FAILED))
                        .awaitsCompletion();
            }
        }

        static java.util.stream.Stream<Arguments> whenConnectionIsRefusedThenConnectFailed() {
            return java.util.stream.Stream.of(arguments("one-value request", "http", ONE_VALUE),
                    arguments("server-sent events", "http", EVENTS), arguments("WebSocket", "ws", WEB_SOCKET));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a server without TLS that is asked with TLS is an error value that tells so")
        void whenServerDoesNotSpeakTlsThenTlsFailed(String name, String scheme,
                BiFunction<BlockingWebClient, ObjectValue, Stream<Value>> request) throws IOException {
            try (val plainServer = ScriptedServer
                    .answeringFirstByte(connection -> connection.write("HTTP/1.1 400 Bad Request\r\n\r\n"))) {
                val stream = request.apply(client, settings(plainServer.url(scheme)));

                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT).awaitsNext(Value.error(ERROR_TLS_FAILED))
                        .awaitsCompletion();
            }
        }

        static java.util.stream.Stream<Arguments> whenServerDoesNotSpeakTlsThenTlsFailed() {
            return java.util.stream.Stream.of(arguments("one-value request", "https", ONE_VALUE),
                    arguments("server-sent events", "https", EVENTS), arguments("WebSocket", "wss", WEB_SOCKET));
        }

        @ParameterizedTest(name = "accept {0}")
        @ValueSource(strings = { JSON, EVENT_STREAM })
        @DisplayName("an answer that is cut off is an error value that tells that the request failed")
        void whenAnswerIsCutOffThenRequestFailed(String accept) {
            server.enqueue(new MockResponse().setBody("data:1").setHeader("Content-Length", "100")
                    .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END));

            val drained = StreamAssertions
                    .assertThat(client.httpRequest("GET", withAccept(settings(url("http")), accept)))
                    .withinTimeout(TIMEOUT).drain();

            assertThat(drained).last().isEqualTo(Value.error(ERROR_REQUEST_FAILED));
        }

        @ParameterizedTest(name = "status {0}")
        @ValueSource(ints = { 200, 404 })
        @DisplayName("a server that answers the WebSocket handshake with no upgrade is an error value that tells so")
        void whenHandshakeIsNotAcceptedThenHandshakeFailed(int status) {
            server.enqueue(new MockResponse().setResponseCode(status).setBody("{}"));

            val stream = client.consumeWebSocket(settings(url("ws")));

            StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                    .awaitsNext(Value.error(ERROR_WEB_SOCKET_HANDSHAKE_FAILED)).awaitsCompletion();
        }
    }

    @Nested
    @DisplayName("WebSocket messages")
    class WebSocketMessages {

        @Test
        @DisplayName("a frame that breaks the WebSocket protocol is an error value that tells that the connection failed, and the stream ends")
        void whenServerBreaksWebSocketProtocolThenErrorValueAndCompletion() throws IOException {
            val client = new BlockingWebClient(MAPPER, httpClient);
            try (val server = ScriptedServer.answering(connection -> {
                connection.acceptWebSocket();
                connection.sendWebSocketFrameWithReservedBit();
            }); val stream = client.consumeWebSocket(settings(server.url("ws")))) {
                StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                        .awaitsNext(Value.error(ERROR_WEB_SOCKET_FAILED)).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("a binary message is an error value, and the messages after it still arrive")
        void whenBinaryMessageArrivesThenErrorValueAndStreamGoesOn() throws IOException, InterruptedException {
            val opened = new LinkedBlockingQueue<WebSocket>();
            try (val server = new MockWebServer()) {
                server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener() {
                    @Override
                    public void onOpen(WebSocket webSocket, Response response) {
                        opened.add(webSocket);
                    }
                }));
                server.start();
                val client = new BlockingWebClient(MAPPER, httpClient);

                try (val stream = client.consumeWebSocket(settings("ws://localhost:" + server.getPort()))) {
                    val serverSide = opened.poll(5L, TimeUnit.SECONDS);
                    assertThat(serverSide).isNotNull();

                    serverSide.send(ByteString.encodeUtf8("{\"binary\":true}"));
                    StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                            .awaitsNext(Value.error(ERROR_WEB_SOCKET_BINARY_MESSAGE));

                    serverSide.send("{\"n\":2}");
                    StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT)
                            .awaitsNext(ValueJsonMarshaller.json("{\"n\":2}"));
                }
            }
        }
    }
}
