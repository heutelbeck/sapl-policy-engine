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

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("HTTP remote PDP")
class RemoteHttpReactivePolicyDecisionPointTests {

    private static final String ID = "id1";

    private static final String RESOURCE = "resource";

    private static final String ACTION = "action";

    private static final String SUBJECT = "subject";

    private static final JsonMapper      MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
    private static final JsonNodeFactory JSON   = JsonNodeFactory.instance;

    private MockWebServer server;

    private RemoteHttpReactivePolicyDecisionPoint pdp;

    @BeforeAll
    static void setupLog() {
        // Route MockWebServer logs to shared logs
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
    }

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
        pdp = RemotePolicyDecisionPoint.builder().http().baseUrl(this.server.url("/").toString())
                .withHttpClient(HttpClient.create()).basicAuth("secret", "key").allowInsecureTransport().build();
        pdp.setFirstBackoffMillis(100);
        pdp.setMaxBackOffMillis(200);
        pdp.setTimeoutMillis(30000);
    }

    @AfterEach
    void shutdownServer() throws IOException {
        server.shutdown();
    }

    @Test
    @DisplayName("streaming decisions reconnect after malformed events")
    void whenSubscribingIncludingErrorsThenAfterErrorsCloseConnectionsAndReconnection() throws JacksonException {
        // The first is propagated. The second results in an error. The third is dropped
        // due to the error
        prepareDecisions(
                new AuthorizationDecision[] { AuthorizationDecision.DENY, null, AuthorizationDecision.PERMIT });
        prepareDecisions(
                new AuthorizationDecision[] { AuthorizationDecision.PERMIT, null, AuthorizationDecision.PERMIT });
        prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.INDETERMINATE, null,
                AuthorizationDecision.PERMIT });
        prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.NOT_APPLICABLE, null,
                AuthorizationDecision.PERMIT });

        val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        StepVerifier.create(pdp.decide(subscription))
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE,
                        AuthorizationDecision.PERMIT, AuthorizationDecision.INDETERMINATE,
                        AuthorizationDecision.NOT_APPLICABLE, AuthorizationDecision.INDETERMINATE)
                .thenCancel().verify();
    }

    @Test
    @Timeout(30)
    @DisplayName("a healthy stream that reconnects more often than maxRetries survives: the retry budget resets on each genuine decision (run2-103)")
    void whenStreamRecoversBetweenFailuresThenRetryBudgetResetsAndStreamSurvives() throws JacksonException {
        pdp.setMaxRetries(3);
        // Each connection delivers one genuine DENY then an invalid event forcing a
        // reconnect. Five DENYs require surviving four reconnects. A cumulative budget
        // of
        // 3 would have terminated the stream before the fifth DENY.
        for (int i = 0; i < 6; i++) {
            prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.DENY, null });
        }

        val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        StepVerifier.create(pdp.decide(subscription))
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY).thenCancel().verify();
    }

    @Test
    @Timeout(10)
    @DisplayName("HTTP Basic sends a non-ASCII password in UTF-8")
    void whenPasswordContainsNonAsciiThenBasicUsesUtf8() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(HttpStatus.NO_CONTENT.value()));
        val client  = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                .basicAuth("user", "caf\u00e9").allowInsecureTransport().build();
        val request = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        StepVerifier.create(client.decideOnce(request)).expectNext(AuthorizationDecision.INDETERMINATE)
                .verifyComplete();
        assertUtf8Credentials(server);
    }

    private static void assertUtf8Credentials(MockWebServer node) throws InterruptedException {
        val expected = Base64.getEncoder().encodeToString("user:caf\u00e9".getBytes(StandardCharsets.UTF_8));
        assertThat(node.takeRequest(2, TimeUnit.SECONDS)).isNotNull()
                .extracting(request -> request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Basic " + expected);
    }

    @Test
    @DisplayName("a client built via a public constructor round-trips SAPL values in decisions")
    void whenBuiltViaPublicConstructorThenSaplValuesRoundTrip() throws Exception {
        // Without SaplJacksonModule the WebClient cannot deserialize SAPL Value types
        // and
        // falls back to INDETERMINATE, so the public constructors must register it too.
        val decision          = new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY,
                Value.of("transformed-resource"));
        val serverCertificate = new HeldCertificate.Builder().commonName("localhost")
                .addSubjectAlternativeName("localhost").build();
        val serverHandshake   = new HandshakeCertificates.Builder().heldCertificate(serverCertificate).build();
        val tlsServer         = new MockWebServer();
        tlsServer.useHttps(serverHandshake.sslSocketFactory(), false);
        tlsServer.enqueue(new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setResponseCode(HttpStatus.OK.value()).setBody(MAPPER.writeValueAsString(decision)));
        tlsServer.start();

        try {
            val sslContext   = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
            val constructed  = new RemoteHttpReactivePolicyDecisionPoint(tlsServer.url("/").toString(), "user",
                    "caf\u00e9", sslContext);
            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(constructed.decideOnce(subscription)).expectNext(decision).verifyComplete();
            assertUtf8Credentials(tlsServer);
        } finally {
            tlsServer.shutdown();
        }
    }

    @Test
    @DisplayName("multi-decision streams reconnect after malformed events")
    void whenSubscribingMultiDecideAllThenGetResults() throws JacksonException {
        val decision1 = new MultiAuthorizationDecision();
        decision1.setDecision(ID, AuthorizationDecision.PERMIT);
        val decision2 = new MultiAuthorizationDecision();
        decision2.setDecision(ID, AuthorizationDecision.DENY);
        val indeterminate = MultiAuthorizationDecision.indeterminate();

        prepareDecisions(new MultiAuthorizationDecision[] { decision1, decision2, null });
        prepareDecisions(new MultiAuthorizationDecision[] { decision1, decision2 });

        val subscription = new MultiAuthorizationSubscription().addAuthorizationSubscription(ID,
                JSON.stringNode(SUBJECT), JSON.stringNode(ACTION), JSON.stringNode(RESOURCE));

        StepVerifier.create(pdp.decideAll(subscription))
                .expectNext(decision1, decision2, indeterminate, decision1, decision2).thenCancel().verify();
    }

    @Test
    @DisplayName("identifiable multi-decision streams reconnect after malformed events")
    void whenSubscribingMultiDecideThenGetResults() throws JacksonException {
        val decision1     = new IdentifiableAuthorizationDecision(ID, AuthorizationDecision.PERMIT);
        val decision2     = new IdentifiableAuthorizationDecision(ID, AuthorizationDecision.DENY);
        val indeterminate = IdentifiableAuthorizationDecision.INDETERMINATE;

        prepareDecisions(new IdentifiableAuthorizationDecision[] { decision1, decision2, null });
        prepareDecisions(new IdentifiableAuthorizationDecision[] { decision1, decision2 });

        val subscription = new MultiAuthorizationSubscription().addAuthorizationSubscription(ID,
                JSON.stringNode(SUBJECT), JSON.stringNode(ACTION), JSON.stringNode(RESOURCE));

        StepVerifier.create(pdp.decide(subscription))
                .expectNext(decision1, decision2, indeterminate, decision1, decision2).thenCancel().verify();
    }

    private void prepareDecisions(Object[] decisions) throws JacksonException {
        val body = new StringBuilder();
        for (val decision : decisions) {
            if (decision == null) {
                body.append("data: INTENDED INVALID VALUE TO CAUSE AN ERROR\n\n");
            } else {
                body.append("data: ").append(MAPPER.writeValueAsString(decision)).append("\n\n");
            }
        }
        val response = new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_EVENT_STREAM_VALUE)
                .setResponseCode(HttpStatus.OK.value()).setBody(body.toString());
        server.enqueue(response);
    }

    @Test
    @DisplayName("builder constructs an HTTP remote PDP")
    void construct() {
        val pdpUnderTest = RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost")
                .basicAuth("secret", "key").allowInsecureTransport().build();
        assertThat(pdpUnderTest).isNotNull();
    }

    @Test
    @DisplayName("builder constructs an HTTP remote PDP with a custom SSL context")
    void constructWithSslContext() throws SSLException {
        val sslContext   = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        val pdpUnderTest = RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost")
                .basicAuth("secret", "key").secure(sslContext).allowInsecureTransport().build();
        assertThat(pdpUnderTest).isNotNull();
    }

    @Test
    @Timeout(30)
    @DisplayName("an untrusted self-signed server certificate fails closed: strict-trust client never accepts it")
    void whenServerCertificateUntrustedThenFailsClosedAndNeverAccepts() throws Exception {
        // Self-signed server certificate, deliberately not added to the client's trust.
        val serverCertificate = new HeldCertificate.Builder().commonName("localhost")
                .addSubjectAlternativeName("localhost").build();
        val serverHandshake   = new HandshakeCertificates.Builder().heldCertificate(serverCertificate).build();

        val tlsServer = new MockWebServer();
        tlsServer.useHttps(serverHandshake.sslSocketFactory(), false);
        // A real PERMIT is queued: had the strict client accepted the certificate it
        // would
        // surface PERMIT, so an INDETERMINATE result proves the handshake was rejected.
        tlsServer.enqueue(new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setResponseCode(HttpStatus.OK.value())
                .setBody(MAPPER.writeValueAsString(AuthorizationDecision.PERMIT)));
        tlsServer.start();
        try {
            // Default (strict) trust: the system trust store does not contain the
            // self-signed cert.
            val strictPdp = RemotePolicyDecisionPoint.builder().http().baseUrl(tlsServer.url("/").toString())
                    .withHttpClient(HttpClient.create().secure()).basicAuth("secret", "key").build();
            strictPdp.setFirstBackoffMillis(50);
            strictPdp.setMaxBackOffMillis(100);
            strictPdp.setTimeoutMillis(30000);

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            assertThat(strictPdp.decideOnce(subscription).block()).isEqualTo(AuthorizationDecision.INDETERMINATE);

            StepVerifier.create(strictPdp.decide(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                    .thenCancel().verify(Duration.ofSeconds(10));
        } finally {
            tlsServer.shutdown();
        }
    }

    @Test
    @DisplayName("timeouts and retry settings are mutable")
    void settersAndGetters() {
        val pdpUnderTest = RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost")
                .basicAuth("secret", "key").allowInsecureTransport().build();
        pdpUnderTest.setFirstBackoffMillis(998);
        pdpUnderTest.setMaxBackOffMillis(1001);
        pdpUnderTest.setTimeoutMillis(997);
        assertThat(pdpUnderTest).satisfies(p -> {
            assertThat(p.getFirstBackoffMillis()).isEqualTo(998);
            assertThatObject(p).satisfies(actual -> assertThat(actual.getMaxBackOffMillis()).isEqualTo(1001),
                    actual -> assertThat(actual.getTimeoutMillis()).isEqualTo(997));
        });
    }

    @Nested
    @DisplayName("Authentication validation")
    class AuthenticationValidation {

        @Test
        @DisplayName("Builder rejects both basic and API key authentication (REQ-AUTH-4)")
        void whenDualAuthConfiguredThenThrows() {
            val              builder         = RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost")
                    .basicAuth("secret", "key");
            ThrowingCallable configureApiKey = () -> builder.apiKey("my-api-key");

            assertThatThrownBy(configureApiKey).isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    @DisplayName("Request-response behavior")
    class RequestResponseBehavior {

        @Test
        @Timeout(5)
        @DisplayName("decideOnce does not retry on failure (REQ-RR-3)")
        void whenRequestResponseFailsThenNoRetry() {
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decideOnce(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                    .verifyComplete();

            assertThat(server.getRequestCount()).isEqualTo(1);
        }

        @Test
        @Timeout(5)
        @DisplayName("decideAllOnce maps an empty server response to an indeterminate decision (fail closed)")
        void whenDecideAllOnceReceivesEmptyResponseThenIndeterminate() {
            server.enqueue(new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .setResponseCode(HttpStatus.OK.value()));

            val subscription = new MultiAuthorizationSubscription().addAuthorizationSubscription(ID,
                    JSON.stringNode(SUBJECT), JSON.stringNode(ACTION), JSON.stringNode(RESOURCE));

            StepVerifier.create(pdp.decideAllOnce(subscription)).expectNext(MultiAuthorizationDecision.indeterminate())
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("SSE stream handling")
    class SseStreamHandling {

        @Test
        @Timeout(5)
        @DisplayName("Oversized SSE data line triggers INDETERMINATE (REQ-SSE-5)")
        void whenSseLineExceedsBufferLimitThenIndeterminate() {
            val largeAdvice   = "x".repeat(512 * 1024);
            val oversizedBody = "data: {\"decision\":\"PERMIT\",\"advice\":[\"" + largeAdvice + "\"]}\n\n";
            server.enqueue(new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_EVENT_STREAM_VALUE)
                    .setResponseCode(HttpStatus.OK.value()).setBody(oversizedBody));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decide(subscription))
                    .assertNext(decision -> assertThat(decision.decision()).isEqualTo(Decision.INDETERMINATE))
                    .thenCancel().verify();
        }
    }

    @Nested
    @DisplayName("Decision deduplication")
    class DecisionDeduplication {

        @Test
        @Timeout(5)
        @DisplayName("Deeply nested decisions with different leaf values are not deduplicated (REQ-DEDUP-2)")
        void whenDeeplyNestedDecisionsThenTreatedAsDifferent() throws JacksonException {
            val deepValue1 = createDeeplyNestedValue("value1", 20);
            val deepValue2 = createDeeplyNestedValue("value2", 20);

            val decision1 = new AuthorizationDecision(Decision.PERMIT, Value.ofArray(deepValue1), Value.EMPTY_ARRAY,
                    Value.UNDEFINED);
            val decision2 = new AuthorizationDecision(Decision.PERMIT, Value.ofArray(deepValue2), Value.EMPTY_ARRAY,
                    Value.UNDEFINED);

            prepareDecisions(new AuthorizationDecision[] { decision1, decision2 });

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decide(subscription)).expectNextCount(2).thenCancel().verify();
        }

        private Value createDeeplyNestedValue(String leafValue, int depth) {
            Value current = Value.of(leafValue);
            for (int i = 0; i < depth; i++) {
                current = Value.ofObject(Map.of("level" + i, current));
            }
            return current;
        }
    }

}
