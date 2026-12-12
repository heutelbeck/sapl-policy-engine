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
import io.sapl.api.shared.ValueKindNames;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.StreamAssertions;
import lombok.val;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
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
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static io.sapl.attributes.http.BlockingWebClient.ERROR_FIELD_MUST_BE_TEXT;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_HEADER_NAME_INVALID;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_HEADER_NAME_RESTRICTED;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_HEADER_VALUE_INVALID;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_MALFORMED_URI;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_NO_BASE_URL_SPECIFIED_FOR_WEB_REQUEST;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_SCHEME_NOT_HTTP;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_SCHEME_NOT_WEB_SOCKET;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_URL_PARAMETERS_INVALID;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_WEB_SOCKET_BODY_INVALID;
import static io.sapl.attributes.http.BlockingWebClient.ERROR_WEB_SOCKET_FRAGMENT;
import static io.sapl.attributes.http.BlockingWebClient.USER_AGENT_PRODUCT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(10)
@DisplayName("BlockingWebClient requests")
class BlockingWebClientRequestTests {

    private static final JsonMapper MAPPER  = JsonMapper.builder().build();
    private static final Duration   TIMEOUT = Duration.ofSeconds(5L);

    private MockWebServer     server;
    private HttpClient        httpClient;
    private BlockingWebClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        httpClient = HttpClient.newHttpClient();
        client     = new BlockingWebClient(MAPPER, httpClient);
    }

    @AfterEach
    void tearDown() throws IOException {
        httpClient.shutdownNow();
        server.shutdown();
    }

    private ObjectValue settings(String scheme, String template) {
        val base = "%s://localhost:%d".formatted(scheme, server.getPort());
        return (ObjectValue) ValueJsonMarshaller.json(template.replace("BASE", base));
    }

    private void assertRefusedBeforeAnyRequest(Stream<Value> stream, Value expected) {
        StreamAssertions.assertThat(stream).withinTimeout(TIMEOUT).awaitsNext(expected).awaitsCompletion();
        assertThat(server.getRequestCount()).isZero();
    }

    @Nested
    @DisplayName("request settings the client refuses")
    class RefusedSettings {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("an HTTP request with settings that cannot be sent safely is an error value that names no header value and no URL beyond scheme, host and port, and nothing is sent")
        void whenHttpSettingsAreRefusedThenErrorValueAndNoRequest(String name, String method, String template,
                Value expected) {
            server.enqueue(new MockResponse().setBody("{}"));

            try (val stream = client.httpRequest(method, settings("http", template))) {
                assertRefusedBeforeAnyRequest(stream, expected);
            }
        }

        static java.util.stream.Stream<Arguments> whenHttpSettingsAreRefusedThenErrorValueAndNoRequest() {
            return java.util.stream.Stream.of(
                    arguments("header Transfer-Encoding", "POST", """
                            {"baseUrl":"BASE","body":"x","headers":{"Transfer-Encoding":"chunked"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Transfer-Encoding")),
                    arguments("header transfer-encoding in another case", "POST", """
                            {"baseUrl":"BASE","body":"x","headers":{"transfer-ENCODING":"chunked"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "transfer-ENCODING")),
                    arguments("header Host", "GET", """
                            {"baseUrl":"BASE","headers":{"Host":"other.example"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Host")),
                    arguments("header Content-Length", "POST", """
                            {"baseUrl":"BASE","body":"x","headers":{"Content-Length":"99"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Content-Length")),
                    arguments("header connection", "GET", """
                            {"baseUrl":"BASE","headers":{"connection":"close"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "connection")),
                    arguments("header Expect", "GET", """
                            {"baseUrl":"BASE","headers":{"Expect":"100-continue"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Expect")),
                    arguments("header Upgrade", "GET", """
                            {"baseUrl":"BASE","headers":{"Upgrade":"h2c"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Upgrade")),
                    arguments("header name with a space", "GET", """
                            {"baseUrl":"BASE","headers":{"a b":"v"}}""", Value.error(ERROR_HEADER_NAME_INVALID, "a b")),
                    arguments("empty header name", "GET", """
                            {"baseUrl":"BASE","headers":{"":"v"}}""", Value.error(ERROR_HEADER_NAME_INVALID, "")),
                    arguments("header name outside ASCII", "GET", """
                            {"baseUrl":"BASE","headers":{"X\\u00e9":"v"}}""",
                            Value.error(ERROR_HEADER_NAME_INVALID, "X\u00e9")),
                    arguments("header value with a line feed", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOPSECRET\\nInjected: 1"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value with a carriage return", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOPSECRET\\rInjected: 1"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value with a NUL character", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOP\\u0000SECRET"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value with a DEL character", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOP\\u007fSECRET"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value with a character above U+00FF", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOPSECRET\\u20ac"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("one of several header values with a line feed", "GET", """
                            {"baseUrl":"BASE","headers":{"X-S":["fine","TOPSECRET\\n"]}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value that is an object in an array", "GET", """
                            {"baseUrl":"BASE","headers":{"X-A":[{"a":1}]}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-A")),
                    arguments("header value that is an array in an array", "GET", """
                            {"baseUrl":"BASE","headers":{"X-A":[[1]]}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-A")),
                    arguments("accept with a line feed", "GET", """
                            {"baseUrl":"BASE","accept":"text/plain\\nInjected: 1"}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "Accept")),
                    arguments("contentType with a line feed", "POST", """
                            {"baseUrl":"BASE","body":"x","contentType":"text/plain\\nInjected: 1"}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "Content-Type")),
                    arguments("accept that is an object", "GET", """
                            {"baseUrl":"BASE","accept":{"a":1}}""",
                            Value.error(ERROR_FIELD_MUST_BE_TEXT, BlockingWebClient.ACCEPT_MEDIATYPE,
                                    ValueKindNames.of(Value.EMPTY_OBJECT))),
                    arguments("contentType that is an array", "POST", """
                            {"baseUrl":"BASE","body":"x","contentType":[1]}""",
                            Value.error(ERROR_FIELD_MUST_BE_TEXT, BlockingWebClient.CONTENT_MEDIATYPE,
                                    ValueKindNames.of(Value.EMPTY_ARRAY))),
                    arguments("URL without a host", "GET", """
                            {"baseUrl":"http:///x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "http:///<redacted>")),
                    arguments("URL with a port and no host", "GET", """
                            {"baseUrl":"http://:80/x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "http://:80/<redacted>")),
                    arguments("URL with a port out of range", "GET", """
                            {"baseUrl":"http://localhost:99999/x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "http://localhost:99999/<redacted>")),
                    arguments("URL with an underscore in the host", "GET", """
                            {"baseUrl":"http://api_corp.example/x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "http://api_corp.example/<redacted>")),
                    arguments("URL of a file", "GET", """
                            {"baseUrl":"file:///etc/hostname"}""",
                            Value.error(ERROR_MALFORMED_URI, "file:///<redacted>")),
                    arguments("mail address", "GET", """
                            {"baseUrl":"mailto:a@b.c"}""", Value.error(ERROR_MALFORMED_URI, "mailto:<redacted>")),
                    arguments("host and port without a scheme", "GET", """
                            {"baseUrl":"localhost:8080"}""", Value.error(ERROR_MALFORMED_URI, "localhost:<redacted>")),
                    arguments("path without scheme and host", "GET", """
                            {"baseUrl":"/just/a/path"}""", Value.error(ERROR_MALFORMED_URI, "<redacted>")),
                    arguments("empty URL", "GET", """
                            {"baseUrl":""}""", Value.error(ERROR_MALFORMED_URI, "<redacted>")),
                    arguments("scheme ftp", "GET", """
                            {"baseUrl":"ftp://localhost/x"}""", Value.error(ERROR_SCHEME_NOT_HTTP)),
                    arguments("scheme ws", "GET", """
                            {"baseUrl":"ws://localhost/x"}""", Value.error(ERROR_SCHEME_NOT_HTTP)),
                    arguments("urlParameters with a null", "GET", """
                            {"baseUrl":"BASE","urlParameters":{"x":null}}""",
                            Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters with an object", "GET", """
                            {"baseUrl":"BASE","urlParameters":{"x":{"a":1}}}""",
                            Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters with an array", "GET", """
                            {"baseUrl":"BASE","urlParameters":{"x":[1,2]}}""",
                            Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters that are a number", "GET", """
                            {"baseUrl":"BASE","urlParameters":5}""", Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters that are a text", "GET", """
                            {"baseUrl":"BASE","urlParameters":"a=b"}""", Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters that are an array", "GET", """
                            {"baseUrl":"BASE","urlParameters":[1]}""", Value.error(ERROR_URL_PARAMETERS_INVALID)),
                    arguments("urlParameters that are null", "GET", """
                            {"baseUrl":"BASE","urlParameters":null}""", Value.error(ERROR_URL_PARAMETERS_INVALID)));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a WebSocket with settings that cannot be sent safely is an error value before any connection is opened")
        void whenWebSocketSettingsAreRefusedThenErrorValueAndNoConnection(String name, String scheme, String template,
                Value expected) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener()));

            try (val stream = client.consumeWebSocket(settings(scheme, template))) {
                assertRefusedBeforeAnyRequest(stream, expected);
            }
        }

        static java.util.stream.Stream<Arguments> whenWebSocketSettingsAreRefusedThenErrorValueAndNoConnection() {
            return java.util.stream.Stream.of(arguments("body that is an object", "ws", """
                    {"baseUrl":"BASE","body":{"subscribe":"x"}}""", Value.error(ERROR_WEB_SOCKET_BODY_INVALID)),
                    arguments("body that is an array", "ws", """
                            {"baseUrl":"BASE","body":[1]}""", Value.error(ERROR_WEB_SOCKET_BODY_INVALID)),
                    arguments("scheme http", "http", """
                            {"baseUrl":"BASE"}""", Value.error(ERROR_SCHEME_NOT_WEB_SOCKET)),
                    arguments("fragment", "ws", """
                            {"baseUrl":"BASE/x?token=TOPSECRET#fragment"}""", Value.error(ERROR_WEB_SOCKET_FRAGMENT)),
                    arguments("URL without a host", "ws", """
                            {"baseUrl":"ws:///x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "ws:///<redacted>")),
                    arguments("URL with a port out of range", "ws", """
                            {"baseUrl":"ws://localhost:99999/x?token=TOPSECRET"}""",
                            Value.error(ERROR_MALFORMED_URI, "ws://localhost:99999/<redacted>")),
                    arguments("no base URL", "ws", """
                            {"path":"/x"}""", Value.error(ERROR_NO_BASE_URL_SPECIFIED_FOR_WEB_REQUEST)),
                    arguments("header Host", "ws", """
                            {"baseUrl":"BASE","headers":{"Host":"other.example"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Host")),
                    arguments("header Connection", "ws", """
                            {"baseUrl":"BASE","headers":{"Connection":"close"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Connection")),
                    arguments("header Upgrade", "ws", """
                            {"baseUrl":"BASE","headers":{"Upgrade":"h2c"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Upgrade")),
                    arguments("header Transfer-Encoding", "ws", """
                            {"baseUrl":"BASE","headers":{"Transfer-Encoding":"chunked"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Transfer-Encoding")),
                    arguments("header Sec-WebSocket-Key", "ws", """
                            {"baseUrl":"BASE","headers":{"Sec-WebSocket-Key":"v"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Sec-WebSocket-Key")),
                    arguments("header sec-websocket-protocol", "ws", """
                            {"baseUrl":"BASE","headers":{"sec-websocket-protocol":["v"]}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "sec-websocket-protocol")),
                    arguments("header Sec-WebSocket-Version", "ws", """
                            {"baseUrl":"BASE","headers":{"Sec-WebSocket-Version":"v"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Sec-WebSocket-Version")),
                    arguments("header Sec-WebSocket-Extensions", "ws", """
                            {"baseUrl":"BASE","headers":{"Sec-WebSocket-Extensions":"v"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Sec-WebSocket-Extensions")),
                    arguments("header Sec-WebSocket-Accept", "ws", """
                            {"baseUrl":"BASE","headers":{"Sec-WebSocket-Accept":"v"}}""",
                            Value.error(ERROR_HEADER_NAME_RESTRICTED, "Sec-WebSocket-Accept")),
                    arguments("header name with a space", "ws", """
                            {"baseUrl":"BASE","headers":{"a b":"v"}}""", Value.error(ERROR_HEADER_NAME_INVALID, "a b")),
                    arguments("header value with a line feed", "ws", """
                            {"baseUrl":"BASE","headers":{"X-S":"TOPSECRET\\nInjected: 1"}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-S")),
                    arguments("header value that is an object in an array", "ws", """
                            {"baseUrl":"BASE","headers":{"X-A":[{"a":1}]}}""",
                            Value.error(ERROR_HEADER_VALUE_INVALID, "X-A")));
        }
    }

    @Nested
    @DisplayName("request settings the client sends")
    class SentSettings {

        @Test
        @DisplayName("texts, numbers and booleans of urlParameters are sent as the query of the request")
        void whenUrlParametersAreScalarsThenTheyAreTheQuery() throws InterruptedException {
            server.enqueue(new MockResponse().setBody("{}"));
            val request = settings("http", """
                    {"baseUrl":"BASE","urlParameters":{"n":5,"b":true,"d":2.50,"e":1E+30,"s":"a b"}}""");

            StreamAssertions.assertThat(client.httpRequest("GET", request)).withinTimeout(TIMEOUT)
                    .awaitsNext(Value.EMPTY_OBJECT);

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull().satisfies(
                    recorded -> assertThat(recorded.getPath()).isEqualTo("/?n=5&b=true&d=2.50&e=1E%2B30&s=a+b"));
        }

        @Test
        @DisplayName("headers that do not frame or route the request are sent as the settings state them")
        void whenHeadersAreHarmlessThenTheyAreSent() throws InterruptedException {
            server.enqueue(new MockResponse().setBody("{}"));
            val request = settings("http", """
                    {"baseUrl":"BASE","body":"x","headers":{"TE":"trailers","Cookie":"a=b","Origin":"https://o.example",
                     "X-Empty":"","X-Tab":"a\\tb","X-Latin":"caf\\u00e9","X-Number":5,"X-Many":["a",true,2.50]}}""");

            StreamAssertions.assertThat(client.httpRequest("POST", request)).withinTimeout(TIMEOUT)
                    .awaitsNext(Value.EMPTY_OBJECT);

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull()
                    .satisfies(recorded -> assertThat(recorded.getHeaders().toMultimap())
                            .containsEntry("te", List.of("trailers")).containsEntry("cookie", List.of("a=b"))
                            .containsEntry("origin", List.of("https://o.example")).containsEntry("x-empty", List.of(""))
                            .containsEntry("x-tab", List.of("a\tb")).containsEntry("x-number", List.of("5"))
                            .containsEntry("x-many", List.of("a", "true", "2.50")).containsKey("x-latin"));
        }

        @ParameterizedTest(name = "body {0}")
        @ValueSource(strings = { "\"hello\"", "5", "true" })
        @DisplayName("a text, a number or a boolean as the body of a WebSocket is its first message")
        void whenWebSocketBodyIsScalarThenItIsTheFirstMessage(String body) throws InterruptedException {
            val received = new LinkedBlockingQueue<String>();
            server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener() {
                @Override
                public void onMessage(WebSocket webSocket, String text) {
                    received.add(text);
                }
            }));
            val request = settings("ws", """
                    {"baseUrl":"BASE","body":%s,"headers":{"Origin":"https://o.example"}}""".formatted(body));

            try (val stream = client.consumeWebSocket(request)) {
                assertThat(received.poll(5L, TimeUnit.SECONDS)).isEqualTo(body.replace("\"", ""));
                assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull().satisfies(
                        handshake -> assertThat(handshake.getHeader("Origin")).isEqualTo("https://o.example"));
            }
        }

        @Test
        @DisplayName("a WebSocket without a body sends no first message")
        void whenWebSocketHasNoBodyThenNoFirstMessage() {
            val received = new LinkedBlockingQueue<String>();
            val closing  = new CompletableFuture<Void>();
            server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener() {
                @Override
                public void onMessage(WebSocket webSocket, String text) {
                    received.add(text);
                }

                @Override
                public void onClosing(WebSocket webSocket, int code, String reason) {
                    super.onClosing(webSocket, code, reason);
                    closing.complete(null);
                }
            }));

            client.consumeWebSocket(settings("ws", """
                    {"baseUrl":"BASE"}""")).close();

            // A first message would have reached the server before the close of the client.
            assertThat(closing).succeedsWithin(TIMEOUT);
            assertThat(received).isEmpty();
        }
    }

    @Nested
    @DisplayName("User-Agent")
    class UserAgent {

        @ParameterizedTest(name = "accept {0}")
        @ValueSource(strings = { "application/json", "text/event-stream" })
        @DisplayName("a request names SAPL as its user agent, and no version when the version of the engine is not known")
        void whenRequestIsSentThenUserAgentIsSapl(String accept) throws InterruptedException {
            server.enqueue(new MockResponse().setBody(""));
            val request = settings("http", """
                    {"baseUrl":"BASE","accept":"%s"}""".formatted(accept));

            StreamAssertions.assertThat(client.httpRequest("GET", request)).withinTimeout(TIMEOUT).drain();

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull()
                    .satisfies(recorded -> assertThat(recorded.getHeaders().values("User-Agent"))
                            .containsExactly(USER_AGENT_PRODUCT));
        }

        @Test
        @DisplayName("a WebSocket handshake names SAPL as its user agent")
        void whenWebSocketIsOpenedThenUserAgentIsSapl() throws InterruptedException {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    webSocket.close(1000, null);
                }
            }));

            StreamAssertions.assertThat(client.consumeWebSocket(settings("ws", """
                    {"baseUrl":"BASE"}"""))).withinTimeout(TIMEOUT).drain();

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull()
                    .satisfies(handshake -> assertThat(handshake.getHeaders().values("User-Agent"))
                            .containsExactly(USER_AGENT_PRODUCT));
        }

        @Test
        @DisplayName("a User-Agent header of the request settings replaces the user agent of the client")
        void whenSettingsNameUserAgentThenOnlyThatOneIsSent() throws InterruptedException {
            server.enqueue(new MockResponse().setBody("{}"));
            val request = settings("http", """
                    {"baseUrl":"BASE","headers":{"user-agent":"probe/1"}}""");

            StreamAssertions.assertThat(client.httpRequest("GET", request)).withinTimeout(TIMEOUT)
                    .awaitsNext(Value.EMPTY_OBJECT);

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull().satisfies(
                    recorded -> assertThat(recorded.getHeaders().values("User-Agent")).containsExactly("probe/1"));
        }

        @Test
        @DisplayName("a User-Agent header of the request settings replaces the user agent of the client on a WebSocket")
        void whenWebSocketSettingsNameUserAgentThenOnlyThatOneIsSent() throws InterruptedException {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new ClosingWebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    webSocket.close(1000, null);
                }
            }));

            StreamAssertions.assertThat(client.consumeWebSocket(settings("ws", """
                    {"baseUrl":"BASE","headers":{"User-Agent":"probe/1"}}"""))).withinTimeout(TIMEOUT).drain();

            assertThat(server.takeRequest(5L, TimeUnit.SECONDS)).isNotNull().satisfies(
                    handshake -> assertThat(handshake.getHeaders().values("User-Agent")).containsExactly("probe/1"));
        }
    }
}
