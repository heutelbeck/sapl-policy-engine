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
package io.sapl.pdp.remote;

import static io.sapl.api.pdp.AuthorizationDecision.INDETERMINATE;
import static io.sapl.api.pdp.AuthorizationDecision.PERMIT;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

@Isolated
@Timeout(10)
@DisplayName("HTTP decision responses")
class HttpResponseTests {
    private static final AuthorizationSubscription REQUEST     = AuthorizationSubscription.of("alice", "read",
            "record");
    private static final Duration                  WAIT        = Duration.ofSeconds(3);
    private static final String                    JSON_MEDIA  = "application/json";
    private static final String                    EVENT_MEDIA = "text/event-stream";
    private static final String                    JSON        = """
            {"decision":"PERMIT"}""";
    private static final String                    EVENT       = "data: " + JSON + "\n\n";
    private final MockWebServer                    server      = new MockWebServer();
    private RemoteHttpReactivePolicyDecisionPoint  client;

    @BeforeEach
    void start() throws IOException {
        server.start();
        client = RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(server.url("/").toString())
                .withHttpClient(HttpClient.create()).allowInsecureTransport().build();
        client.setMaxRetries(0);
        client.setTimeoutMillis(6000);
    }

    @AfterEach
    void stop() throws IOException {
        try {
            if (client != null)
                client.close();
        } finally {
            server.shutdown();
        }
    }

    private static MockResponse response(String media, String body) {
        return new MockResponse().setHeader("Content-Type", media).setBody(body);
    }

    @Nested
    @DisplayName("HTTP status codes and retries")
    class StatusCodes {

        @ParameterizedTest(name = "HTTP {0}")
        @DisplayName("Redirects cannot supply decisions")
        @ValueSource(ints = { 300, 301, 302, 307, 308, 399 })
        void whenRedirectContainsPermitThenFailClosed(int status) {
            server.enqueue(response(JSON_MEDIA, JSON).setResponseCode(status));
            server.enqueue(response(EVENT_MEDIA, EVENT).setResponseCode(status));
            val once   = client.decideOnce(REQUEST);
            val stream = client.decide(REQUEST);
            StepVerifier.create(once).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
            StepVerifier.create(stream).expectNext(INDETERMINATE).expectError().verify(WAIT);
        }

        @Test
        @DisplayName("Every subscriber has its own retry budget")
        void whenTwoSubscribersExhaustRetriesThenBothRetry() {
            for (var i = 0; i < 4; i++) {
                server.enqueue(new MockResponse().setResponseCode(503));
            }
            client.setBackoffMillis(5, client.getMaxBackOffMillis());
            client.setMaxRetries(1);
            val decisions = client.decide(REQUEST);
            client.setMaxRetries(0);
            for (var i = 0; i < 2; i++) {
                StepVerifier.create(decisions).expectNext(INDETERMINATE).expectError().verify(WAIT);
            }
            assertThat(server.getRequestCount()).isEqualTo(4);
        }

        @ValueSource(ints = { 401, 403 })
        @ParameterizedTest(name = "HTTP {0}")
        @DisplayName("Authentication failure is reported without waiting for the response body")
        void whenErrorBodyStallsThenStatusIsReportedImmediately(int status) {
            server.enqueue(response(JSON_MEDIA, JSON).setResponseCode(status).setBodyDelay(5, SECONDS));
            try (val log = new CapturedLog(RemoteHttpReactivePolicyDecisionPoint.class)) {
                val decision = client.decideOnce(REQUEST);
                StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
                assertThat(log.messages()).contains(RemoteHttpReactivePolicyDecisionPoint.ERROR_AUTH_FAILED
                        .replace("{}", Integer.toString(status)));
            }
        }
    }

    @Nested
    @DisplayName("Request headers and credentials")
    class RequestSecurity {

        @Test
        @DisplayName("A caller's User-Agent replaces the default on decision streams")
        void whenCallerSetsUserAgentThenStreamUsesOnlyThatHeader() throws InterruptedException {
            server.enqueue(response(EVENT_MEDIA, EVENT));
            val transport = HttpClient.create().headers(headers -> headers.set("uSeR-aGeNt", "gateway/2"));
            try (val custom = RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(server.url("/").toString())
                    .withHttpClient(transport).allowInsecureTransport().build()) {
                val decisions = custom.decide(REQUEST);
                StepVerifier.create(decisions).expectNext(PERMIT).thenCancel().verify(WAIT);
                assertThat(server.takeRequest(2, SECONDS)).isNotNull().satisfies(
                        request -> assertThat(request.getHeaders().values("User-Agent")).containsExactly("gateway/2"));
            }
        }

        @Test
        @DisplayName("Trace diagnostics omit subscription contents")
        void whenTracingRequestsThenNoSubscriptionDataIsLogged() {
            server.enqueue(response(JSON_MEDIA, JSON));
            try (val log = new CapturedLog(getClass().getPackageName())) {
                val decision = client.decideOnce(REQUEST);
                StepVerifier.create(decision).expectNext(PERMIT).expectComplete().verify(WAIT);
                assertThat(log.messages()).noneMatch(message -> message.contains("alice"));
            }
        }

        @Test
        @DisplayName("Unencodable requests skip authentication")
        void whenEncodingFailsThenTokenSupplierIsNotInvoked() {
            val calls = new AtomicInteger();
            try (val secured = RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(server.url("/").toString())
                    .allowInsecureTransport().tokenRelay(() -> {
                        calls.incrementAndGet();
                        return "token";
                    }).build()) {
                val decision = secured.decideOnce(UnsendableSubscriptions.subscription());
                StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
                assertThat(calls).hasValue(0);
            }
        }

        @ValueSource(strings = { "bad\nkey", "cl\u00e9" })
        @ParameterizedTest(name = "Invalid bearer {index}")
        @DisplayName("Bearer credentials must be HTTP header text")
        void whenBearerIsInvalidThenRejectBeforeConnecting(String token) {
            val builder = RemoteHttpReactivePolicyDecisionPoint.builder().apiKey(token);
            assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INVALID_BEARER);
        }

        @Test
        @DisplayName("Invalid relayed credentials cannot reach the server")
        void whenRelayedTokenIsNotAsciiThenNoRequestIsSent() {
            server.enqueue(response(JSON_MEDIA, JSON));
            try (val secured = RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(server.url("/").toString())
                    .allowInsecureTransport().tokenRelay(() -> "cl\u00e9").build()) {
                val decision = secured.decideOnce(REQUEST);
                StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
                assertThat(server.getRequestCount()).isZero();
            }
        }
    }

    @Nested
    @DisplayName("Decision content and event framing")
    class DecisionContent {

        @Test
        @DisplayName("Duplicate names are rejected even in unknown fields")
        void whenAnUnknownObjectHasDuplicateKeysThenFailClosed() {
            server.enqueue(response(JSON_MEDIA, """
                    {"decision":"PERMIT","extra":{"x":1,"x":2}}"""));
            val decision = client.decideOnce(REQUEST);
            StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
        }

        @Test
        @DisplayName("A leading UTF-8 byte order mark can span chunks of the first event")
        void whenStreamStartsWithByteOrderMarkThenReadFirstDecision() {
            server.enqueue(response(EVENT_MEDIA, "").setChunkedBody("\uFEFF" + EVENT, 1));
            val decisions = client.decide(REQUEST);
            StepVerifier.create(decisions).expectNext(PERMIT).thenCancel().verify(WAIT);
        }

        @Test
        @DisplayName("A null update revokes a permit and ends the failed connection")
        void whenDecisionIsJsonNullThenFailClosedBeforeAnyLaterDecision() {
            val deny = """
                    data: {"decision":"DENY"}

                    """;
            server.enqueue(response(EVENT_MEDIA, EVENT + "data: null\n\n" + deny));
            val decisions = client.decide(REQUEST);
            StepVerifier.create(decisions).expectNext(PERMIT, INDETERMINATE).expectError().verify(WAIT);
        }

        static Stream<Arguments> invalidStreams() {
            val malformed = new Buffer().writeUtf8("""
                    data: {"decision":"PERMIT","resource":"\s""").writeByte(255).writeUtf8("\"}\n\n");
            return Stream.of(arguments("truncated line", response(EVENT_MEDIA, EVENT.stripTrailing())),
                    arguments("second byte order mark", response(EVENT_MEDIA, "\uFEFF\uFEFF" + EVENT)),
                    arguments("byte order mark after a comment", response(EVENT_MEDIA, ": alive\n\n\uFEFF" + EVENT)),
                    arguments("truncated event", response(EVENT_MEDIA, EVENT.stripTrailing() + "\n")),
                    arguments("plain", response("text/plain", EVENT)),
                    arguments("missing type", new MockResponse().setBody(EVENT)),
                    arguments("CBOR", response("application/cbor", EVENT)),
                    arguments("invalid UTF-8", response(EVENT_MEDIA, "").setBody(malformed)));
        }

        @MethodSource("invalidStreams")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Only complete UTF-8 events with the event stream media type can grant access")
        void whenStreamIsInvalidThenFailClosed(String reason, MockResponse response) {
            server.enqueue(response);
            val decisions = client.decide(REQUEST);
            StepVerifier.create(decisions).expectNext(INDETERMINATE).expectError().verify(WAIT);
        }
    }

    @Nested
    @DisplayName("Group membership")
    class GroupDecisions {

        private static MultiAuthorizationSubscription group() {
            return new MultiAuthorizationSubscription().addSubscription("1", REQUEST).addSubscription("two", REQUEST);
        }

        @ParameterizedTest(name = "First member {0}")
        @ValueSource(strings = { "1", "\" \"", "\"foreign\"", "\"1\"" })
        @DisplayName("An incomplete or invalid initial group cannot authorize a member")
        void whenFirstRoundIsInvalidThenOnlyTheGlobalFailureIsDelivered(String id) {
            val first  = """
                    data: {"subscriptionId":%s,"decision":{"decision":"PERMIT"}}""".formatted(id) + "\n\n";
            val second = """
                    data: {"subscriptionId":"two","decision":{"decision":"DENY"}}

                    """;
            server.enqueue(response(EVENT_MEDIA, "\"1\"".equals(id) ? first : first + second));
            val decisions = client.decide(group());
            StepVerifier.create(decisions).expectNext(IdentifiableAuthorizationDecision.INDETERMINATE).expectError()
                    .verify(WAIT);
        }

        @ParameterizedTest(name = "Bundle {0}")
        @DisplayName("Every bundle must match exactly the requested IDs")
        @ValueSource(strings = { "{}", """
                {"1":{"decision":"PERMIT"}}""", """
                {"1":{"decision":"PERMIT"},"other":{"decision":"DENY"}}""" })
        void whenBundleDoesNotMatchThenFailClosed(String body) {
            server.enqueue(response(JSON_MEDIA, body));
            server.enqueue(response(EVENT_MEDIA, "data: " + body + "\n\n"));
            val once    = client.decideAllOnce(group());
            val stream  = client.decideAll(group());
            val failure = MultiAuthorizationDecision.indeterminate();
            StepVerifier.create(once).expectNext(failure).expectComplete().verify(WAIT);
            StepVerifier.create(stream).expectNext(failure).expectError().verify(WAIT);
        }
    }
}
