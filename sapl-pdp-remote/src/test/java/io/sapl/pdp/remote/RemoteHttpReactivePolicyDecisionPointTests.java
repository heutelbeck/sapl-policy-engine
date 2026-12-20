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

import static io.netty.handler.ssl.SslContextBuilder.forClient;
import static io.sapl.api.model.Value.ofArray;
import static io.sapl.api.model.Value.ofObject;
import static io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.ERROR_AUTHENTICATION_ALREADY_DEFINED;
import static io.sapl.pdp.remote.RemotePolicyDecisionPoint.builder;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.time.Duration.ofSeconds;
import static okhttp3.Credentials.basic;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import javax.net.ssl.SSLException;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import reactor.core.publisher.Flux;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@Timeout(30)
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

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
        pdp = builder().http().baseUrl(this.server.url("/").toString()).withHttpClient(HttpClient.create())
                .basicAuth("secret", "key").allowInsecureTransport().build();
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
    void whenStreamContainsMalformedEventsThenClientReconnects() throws JacksonException {
        // A malformed event discards the rest of that response.
        prepareDecisions(
                new AuthorizationDecision[] { AuthorizationDecision.DENY, null, AuthorizationDecision.PERMIT });
        prepareDecisions(
                new AuthorizationDecision[] { AuthorizationDecision.PERMIT, null, AuthorizationDecision.PERMIT });
        prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.INDETERMINATE, null,
                AuthorizationDecision.PERMIT });
        prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.NOT_APPLICABLE, null,
                AuthorizationDecision.PERMIT });

        val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        val decisions = pdp.decide(subscription);
        StepVerifier.create(decisions)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE,
                        AuthorizationDecision.PERMIT, AuthorizationDecision.INDETERMINATE,
                        AuthorizationDecision.NOT_APPLICABLE, AuthorizationDecision.INDETERMINATE)
                .thenCancel().verify();
    }

    @Test
    @DisplayName("A decision resets the retry budget between disconnects")
    void whenStreamRecoversBetweenFailuresThenRetryBudgetResetsAndStreamSurvives() throws JacksonException {
        pdp.setMaxRetries(3);
        // Five decisions require more reconnects than a cumulative budget would allow.
        for (int i = 0; i < 6; i++) {
            prepareDecisions(new AuthorizationDecision[] { AuthorizationDecision.DENY, null });
        }

        val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        val decisions = pdp.decide(subscription);
        StepVerifier.create(decisions).expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.INDETERMINATE)
                .expectNext(AuthorizationDecision.DENY).thenCancel().verify();
    }

    @Timeout(10)
    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "use builder = {0}")
    @DisplayName("HTTPS clients send UTF-8 Basic credentials and round-trip SAPL values")
    void whenUsingBasicAuthThenCredentialsAreUtf8AndSaplValuesRoundTrip(boolean useBuilder)
            throws IOException, InterruptedException {
        val decision = new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY,
                Value.of("transformed-resource"));
        try (val tlsServer = startTlsServer(decision)) {
            val                                         sslContext = forClient()
                    .trustManager(InsecureTrustManagerFactory.INSTANCE).build();
            val                                         url        = tlsServer.url("/").toString();
            val                                         username   = "J\u00f6rg";
            val                                         password   = "p\u00e4ss";
            final RemoteHttpReactivePolicyDecisionPoint constructed;
            if (useBuilder) {
                constructed = builder().http().baseUrl(url).secure(sslContext).basicAuth(username, password).build();
            } else {
                constructed = new RemoteHttpReactivePolicyDecisionPoint(url, username, password, sslContext);
            }
            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val result = constructed.decideOnce(subscription);
            StepVerifier.create(result).expectNext(decision).verifyComplete();
            assertThat(tlsServer.takeRequest().getHeader(HttpHeaders.AUTHORIZATION))
                    .isEqualTo(basic(username, password, UTF_8));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("multiDecisionStreams")
    @DisplayName("A malformed event fails closed and the multi-decision stream reconnects")
    <T> void whenMultiDecisionStreamIsMalformedThenReconnect(String scenario,
            BiFunction<RemoteHttpReactivePolicyDecisionPoint, MultiAuthorizationSubscription, Flux<T>> decide, T permit,
            T deny, T indeterminate) {
        prepareDecisions(new Object[] { permit, deny, null });
        prepareDecisions(new Object[] { permit, deny });
        val subscription = new MultiAuthorizationSubscription().addAuthorizationSubscription(ID,
                JSON.stringNode(SUBJECT), JSON.stringNode(ACTION), JSON.stringNode(RESOURCE));
        val decisions    = decide.apply(pdp, subscription);

        StepVerifier.create(decisions).expectNext(permit, deny, indeterminate, permit, deny).thenCancel().verify();
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "Custom TLS context = {0}")
    @DisplayName("An HTTP client accepts an explicit plaintext opt-in")
    void whenPlaintextIsAllowedThenBuilderCreatesClient(boolean customTls) throws SSLException {
        val builder = builder().http().baseUrl("http://localhost").basicAuth("secret", "key").allowInsecureTransport();
        if (customTls) {
            builder.secure(forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build());
        }

        assertThat(builder.build()).isNotNull();
    }

    @Test
    @DisplayName("an untrusted self-signed server certificate fails closed: strict-trust client never accepts it")
    void whenServerCertificateUntrustedThenFailsClosedAndNeverAccepts() throws IOException {
        // A trusted connection would expose the queued permit.
        try (val tlsServer = startTlsServer(AuthorizationDecision.PERMIT)) {
            val strictPdp = builder().http().baseUrl(tlsServer.url("/").toString())
                    .withHttpClient(HttpClient.create().secure()).basicAuth("secret", "key").build();
            strictPdp.setFirstBackoffMillis(50);
            strictPdp.setMaxBackOffMillis(100);
            strictPdp.setTimeoutMillis(30000);

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val single = strictPdp.decideOnce(subscription);
            val stream = strictPdp.decide(subscription);
            StepVerifier.create(single).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();
            StepVerifier.create(stream).expectNext(AuthorizationDecision.INDETERMINATE).thenCancel()
                    .verify(ofSeconds(10));
        }
    }

    @Test
    @DisplayName("timeouts and retry settings are mutable")
    void whenRetryAndTimeoutSettingsChangeThenClientUsesConfiguredValues() {
        val pdpUnderTest = builder().http().baseUrl("http://localhost").basicAuth("secret", "key")
                .allowInsecureTransport().build();
        pdpUnderTest.setFirstBackoffMillis(998);
        pdpUnderTest.setMaxBackOffMillis(1001);
        pdpUnderTest.setTimeoutMillis(997);
        assertThat(pdpUnderTest).returns(998, RemoteHttpReactivePolicyDecisionPoint::getFirstBackoffMillis)
                .returns(1001, RemoteHttpReactivePolicyDecisionPoint::getMaxBackOffMillis)
                .returns(997, RemoteHttpReactivePolicyDecisionPoint::getTimeoutMillis);
    }

    @Nested
    @DisplayName("Authentication validation")
    class AuthenticationValidation {

        @Test
        @DisplayName("Builder rejects both basic and API key authentication")
        void whenDualAuthConfiguredThenThrows() {
            val              builder         = builder().http().baseUrl("http://localhost").basicAuth("secret", "key");
            ThrowingCallable configureApiKey = () -> builder.apiKey("my-api-key");

            assertThatThrownBy(configureApiKey).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ERROR_AUTHENTICATION_ALREADY_DEFINED.formatted(builder.getClass().getName()));
        }
    }

    @Nested
    @DisplayName("Request-response behavior")
    class RequestResponseBehavior {

        @Test
        @Timeout(5)
        @DisplayName("decideOnce does not retry on failure")
        void whenRequestResponseFailsThenNoRetry() {
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val decisions = pdp.decideOnce(subscription);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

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

            val decisions = pdp.decideAllOnce(subscription);
            val expected  = MultiAuthorizationDecision.indeterminate();
            StepVerifier.create(decisions).expectNext(expected).verifyComplete();
        }
    }

    @Nested
    @DisplayName("SSE stream handling")
    class SseStreamHandling {

        @Test
        @Timeout(5)
        @DisplayName("Oversized SSE data line triggers INDETERMINATE")
        void whenSseLineExceedsBufferLimitThenIndeterminate() {
            val largeAdvice = ofArray(Value.of("x".repeat(512 * 1024)));
            val permit      = new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, largeAdvice,
                    Value.UNDEFINED);
            prepareDecisions(new AuthorizationDecision[] { permit });

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val decisions = pdp.decide(subscription);
            StepVerifier.create(decisions)
                    .assertNext(decision -> assertThat(decision.decision()).isEqualTo(Decision.INDETERMINATE))
                    .thenCancel().verify();
        }
    }

    @Nested
    @DisplayName("Decision deduplication")
    class DecisionDeduplication {

        @Test
        @Timeout(5)
        @DisplayName("Deeply nested decisions with different leaf values are not deduplicated")
        void whenDeeplyNestedDecisionsThenTreatedAsDifferent() throws JacksonException {
            val deepValue1 = createDeeplyNestedValue("value1", 20);
            val deepValue2 = createDeeplyNestedValue("value2", 20);

            val decision1 = new AuthorizationDecision(Decision.PERMIT, ofArray(deepValue1), Value.EMPTY_ARRAY,
                    Value.UNDEFINED);
            val decision2 = new AuthorizationDecision(Decision.PERMIT, ofArray(deepValue2), Value.EMPTY_ARRAY,
                    Value.UNDEFINED);

            prepareDecisions(new AuthorizationDecision[] { decision1, decision2 });

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val decisions = pdp.decide(subscription);
            StepVerifier.create(decisions).expectNextCount(2).thenCancel().verify();
        }

        private Value createDeeplyNestedValue(String leafValue, int depth) {
            Value current = Value.of(leafValue);
            for (int i = 0; i < depth; i++) {
                current = ofObject(Map.of("level" + i, current));
            }
            return current;
        }
    }

    private static MockWebServer startTlsServer(AuthorizationDecision decision) throws IOException {
        val certificate = new HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost")
                .build();
        val handshake   = new HandshakeCertificates.Builder().heldCertificate(certificate).build();
        val tlsServer   = new MockWebServer();
        tlsServer.useHttps(handshake.sslSocketFactory(), false);
        tlsServer.enqueue(new MockResponse().setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setResponseCode(HttpStatus.OK.value()).setBody(MAPPER.writeValueAsString(decision)));
        tlsServer.start();
        return tlsServer;
    }

    private static Stream<Arguments> multiDecisionStreams() {
        val permit = new MultiAuthorizationDecision();
        permit.setDecision(ID, AuthorizationDecision.PERMIT);
        val deny = new MultiAuthorizationDecision();
        deny.setDecision(ID, AuthorizationDecision.DENY);
        return Stream.of(
                multiDecisionCase("Bundled", RemoteHttpReactivePolicyDecisionPoint::decideAll, permit, deny,
                        MultiAuthorizationDecision.indeterminate()),
                multiDecisionCase("Identified", RemoteHttpReactivePolicyDecisionPoint::decide,
                        new IdentifiableAuthorizationDecision(ID, AuthorizationDecision.PERMIT),
                        new IdentifiableAuthorizationDecision(ID, AuthorizationDecision.DENY),
                        IdentifiableAuthorizationDecision.INDETERMINATE));
    }

    private static <T> Arguments multiDecisionCase(String scenario,
            BiFunction<RemoteHttpReactivePolicyDecisionPoint, MultiAuthorizationSubscription, Flux<T>> decide, T permit,
            T deny, T indeterminate) {
        return arguments(scenario, decide, permit, deny, indeterminate);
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
}
