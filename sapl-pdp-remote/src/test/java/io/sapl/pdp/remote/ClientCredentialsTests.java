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
import static java.util.Objects.requireNonNull;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.USER_AGENT;
import static org.springframework.security.oauth2.core.AuthorizationGrantType.CLIENT_CREDENTIALS;

import java.io.IOException;
import java.time.Duration;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryReactiveClientRegistrationRepository;

import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@Isolated
@Timeout(10)
@DisplayName("Client credential grants")
class ClientCredentialsTests {
    private static final String                          ID      = "pdp";
    private static final AuthorizationSubscription       REQUEST = AuthorizationSubscription.of("alice", "read",
            "file");
    private static final Duration                        WAIT    = Duration.ofSeconds(5);
    private final MockWebServer                          grants  = new MockWebServer();
    private final MockWebServer                          node    = new MockWebServer();
    private InMemoryReactiveClientRegistrationRepository registrations;

    @BeforeEach
    void start() throws IOException {
        grants.start();
        node.start();
        val registration = ClientRegistration.withRegistrationId(ID).clientId("client").clientSecret("secret")
                .authorizationGrantType(CLIENT_CREDENTIALS).tokenUri(grants.url("/token").toString()).build();
        registrations = new InMemoryReactiveClientRegistrationRepository(registration);
        for (var i = 0; i < 2; i++) {
            node.enqueue(json("""
                    {"decision":"PERMIT"}"""));
        }
    }

    @AfterEach
    void stop() throws IOException {
        try {
            node.shutdown();
        } finally {
            grants.shutdown();
        }
    }

    private RemoteHttpReactivePolicyDecisionPoint client() {
        return RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(node.url("/").toString())
                .allowInsecureTransport().oauth2(registrations, ID).build();
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }

    private static MockResponse grant(int seconds) {
        return json("""
                {"access_token":"sample","token_type":"Bearer","expires_in":%d}""".formatted(seconds));
    }

    @Test
    @DisplayName("The token endpoint and the PDP receive the same client name and version")
    void whenObtainingTokenAndDecisionThenBothRequestsIdentifyTheClient() throws InterruptedException {
        grants.enqueue(grant(3600));
        try (val http = client()) {
            val decision = http.decideOnce(REQUEST);
            StepVerifier.create(decision).expectNext(PERMIT).expectComplete().verify(WAIT);
            val tokenAgent    = requireNonNull(grants.takeRequest(2, SECONDS)).getHeaders().values(USER_AGENT);
            val decisionAgent = requireNonNull(node.takeRequest(2, SECONDS)).getHeaders().values(USER_AGENT);
            assertThat(tokenAgent).isEqualTo(decisionAgent).singleElement().asString()
                    .matches("sapl-pdp-client-java/[0-9][0-9A-Za-z.+-]*");
        }
    }

    @Nested
    @DisplayName("Token endpoint security")
    class EndpointSecurity {

        @Test
        @DisplayName("A dynamic token endpoint is checked before sending credentials")
        void whenDynamicTokenEndpointUsesPlaintextThenNoGrantIsSent() {
            try (val http = RemoteHttpReactivePolicyDecisionPoint.builder()
                    .oauth2(registrations::findByRegistrationId, ID).build()) {
                val decision = http.decideOnce(REQUEST);
                StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
                assertThat(grants.getRequestCount()).isZero();
            }
        }

        @Test
        @DisplayName("An allowed plaintext token endpoint has its own warning")
        void whenPlaintextIsAllowedThenWarnSeparatelyForEachClient() {
            try (val log = new CapturedLog(ClientCredentials.class);
                    val http = client();
                    val rsocket = RSocketRemotePolicyDecisionPoint.builder().secure().allowInsecureTransport()
                            .oauth2(registrations, ID).build()) {
                assertThat(log.warnings()).containsExactly(ClientCredentials.WARN_INSECURE_ENDPOINT,
                        ClientCredentials.WARN_INSECURE_ENDPOINT);
            }
        }

        @EnumSource(Transport.class)
        @ParameterizedTest(name = "{0}")
        @DisplayName("TLS to the PDP does not authorize a plaintext token endpoint")
        void whenTokenEndpointIsPlaintextThenRefuseIt(Transport transport) {
            final ThrowingCallable build = switch (transport) {
            case HTTP    -> RemoteHttpReactivePolicyDecisionPoint.builder().oauth2(registrations, ID)::build;
            case RSOCKET -> RSocketRemotePolicyDecisionPoint.builder().secure().oauth2(registrations, ID)::build;
            };
            assertThatThrownBy(build).isInstanceOf(InsecureTransportException.class)
                    .hasMessage(ClientCredentials.ERROR_INSECURE_ENDPOINT);
        }
    }

    @Nested
    @DisplayName("Grant failures and token reuse")
    class TokenGrants {

        @ParameterizedTest(name = "HTTP {0}")
        @ValueSource(ints = { 302, 400, 401, 403, 500 })
        @DisplayName("Tokens from failed grants never reach the PDP")
        void whenGrantFailsThenIgnoreTheToken(int status) {
            grants.enqueue(grant(3600).setResponseCode(status));
            try (val client = client(); val log = new CapturedLog(RemoteHttpReactivePolicyDecisionPoint.class)) {
                val decision = client.decideOnce(REQUEST);
                StepVerifier.create(decision).expectNext(INDETERMINATE).expectComplete().verify(WAIT);
                assertThat(node.getRequestCount()).isZero();
                assertThat(log.messages()).containsExactly(RemoteHttpReactivePolicyDecisionPoint.ERROR_REQUEST_FAILED
                        .replace("{}", IllegalStateException.class.getSimpleName()));
            }
        }

        @ValueSource(ints = { 0, 35 })
        @ParameterizedTest(name = "Lifetime of {0} seconds")
        @DisplayName("Short-lived credentials are fetched once per decision")
        void whenTokenExpiresSoonThenOnlyOneGrantPerRequest(int seconds) {
            for (var i = 0; i < 4; i++) {
                grants.enqueue(grant(seconds));
            }
            try (val client = client()) {
                val decisions = client.decideOnce(REQUEST).repeat(1);
                StepVerifier.create(decisions).expectNext(PERMIT, PERMIT).expectComplete().verify(WAIT);
                assertThat(grants.getRequestCount()).isEqualTo(2);
            }
        }

        @Test
        @DisplayName("Concurrent requests share a token refresh")
        void whenAuthorizationsOverlapThenOnlyOneGrantIsSent() {
            grants.enqueue(grant(3600).setBodyDelay(200, MILLISECONDS));
            grants.enqueue(grant(3600));
            try (val client = client()) {
                val decisions = Flux.merge(client.decideOnce(REQUEST), client.decideOnce(REQUEST));
                StepVerifier.create(decisions).expectNext(PERMIT, PERMIT).expectComplete().verify(WAIT);
                assertThat(grants.getRequestCount()).isOne();
            }
        }
    }

    private enum Transport {
        HTTP,
        RSOCKET
    }
}
