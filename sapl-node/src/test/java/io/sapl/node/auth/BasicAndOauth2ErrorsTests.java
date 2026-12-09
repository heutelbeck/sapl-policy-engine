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
package io.sapl.node.auth;

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.NodeRequests;
import io.sapl.node.http.PdpHttpPaths;
import lombok.val;

@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("A node with HTTP Basic and OAuth2 refusing a request without valid credentials")
class BasicAndOauth2ErrorsTests extends RefusedCredentialsTestSupport {

    private static final String ATTRIBUTE_API     = "/api/attributes/read";
    private static final String BODY              = """
            {"name": "test.value"}""";
    private static final String INVALID_TOKEN     = "Bearer not.a.token";
    private static final String REASON            = "The token is not signed by the issuer.";
    private static final String METADATA          = "resource_metadata=\"http://localhost:%d/.well-known/oauth-protected-resource\"";
    private static final String BEARER_CHALLENGE  = "Bearer " + METADATA;
    private static final String INVALID_CHALLENGE = "Bearer error=\"invalid_token\", error_description=\"" + REASON
            + "\", error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", " + METADATA;
    private static final String PDP_ID_CLAIM      = "sapl_pdp_id";
    private static final String NO_PDP_ID_TOKEN   = "valid.token.without-pdp-id";
    private static final String NO_EXPIRY_TOKEN   = "valid.token.without-expiry";
    private static final String REASONED_REFUSAL  = "Bearer error=\"invalid_token\", error_description=\"%s\", error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", "
            + METADATA;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @DynamicPropertySource
    static void basicAndOauth2(DynamicPropertyRegistry registry) {
        node(registry);
        registry.add("io.sapl.node.allow-api-key-auth", () -> "false");
        registry.add("io.sapl.node.allow-basic-auth", () -> "true");
        registry.add("io.sapl.node.allow-oauth2-auth", () -> "true");
        registry.add("io.sapl.node.reject-on-missing-pdp-id", () -> "true");
        registry.add("io.sapl.node.oauth.pdp-id-claim", () -> PDP_ID_CLAIM);
    }

    @BeforeEach
    void refuseEveryToken() {
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException(REASON));
    }

    @Override
    List<String> challenges() {
        return List.of(BASIC_CHALLENGE, BEARER_CHALLENGE.formatted(port));
    }

    @Override
    List<String> challengesOfScript() {
        return List.of(BEARER_CHALLENGE.formatted(port));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { ATTRIBUTE_API, PdpHttpPaths.DECIDE_ONCE, PdpHttpPaths.MULTI_DECIDE_ALL_ONCE,
            PdpHttpPaths.DECIDE })
    @DisplayName("an invalid bearer token gets a problem detail of 401 that names HTTP Basic and why OAuth2 refused the token")
    void whenBearerTokenInvalidThenProblemDetailWithBasicAndInvalidTokenChallenge(String path) throws Exception {
        val response = NodeRequests.send(port, "POST", path, BODY, HttpHeaders.AUTHORIZATION, INVALID_TOKEN);

        assertInvalidTokenRefused(response);
    }

    @Test
    @DisplayName("an invalid bearer token sent again to the SAPL HTTP API is still told why OAuth2 refused it")
    void whenBearerTokenInvalidAgainThenStillInvalidTokenChallenge() throws Exception {
        NodeRequests.send(port, "POST", PdpHttpPaths.DECIDE_ONCE, BODY, HttpHeaders.AUTHORIZATION, INVALID_TOKEN);
        val again = NodeRequests.send(port, "POST", PdpHttpPaths.DECIDE_ONCE, BODY, HttpHeaders.AUTHORIZATION,
                INVALID_TOKEN);

        assertInvalidTokenRefused(again);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { ATTRIBUTE_API, PdpHttpPaths.DECIDE_ONCE, PdpHttpPaths.MULTI_DECIDE_ALL_ONCE,
            PdpHttpPaths.DECIDE })
    @DisplayName("a validly signed token without the PDP id claim is told why it is refused, also when sent again")
    void whenTokenWithoutPdpIdClaimThenInvalidTokenChallengeAlsoWhenSentAgain(String path) throws Exception {
        doReturn(Jwt.withTokenValue(NO_PDP_ID_TOKEN).header("alg", "RS256").subject("alice").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(600)).build()).when(jwtDecoder).decode(NO_PDP_ID_TOKEN);
        val first = NodeRequests.send(port, "POST", path, BODY, HttpHeaders.AUTHORIZATION, "Bearer " + NO_PDP_ID_TOKEN);
        val again = NodeRequests.send(port, "POST", path, BODY, HttpHeaders.AUTHORIZATION, "Bearer " + NO_PDP_ID_TOKEN);

        val challenge = REASONED_REFUSAL
                .formatted(SaplJwtAuthenticationConverter.ERROR_MISSING_PDP_ID_CLAIM.formatted(PDP_ID_CLAIM), port);
        assertThat(List.of(first, again)).allSatisfy(response -> assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactly(BASIC_CHALLENGE, challenge)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { PdpHttpPaths.DECIDE_ONCE, PdpHttpPaths.MULTI_DECIDE_ALL_ONCE, PdpHttpPaths.DECIDE })
    @DisplayName("a token without an expiry that the decoder let through is told why the SAPL HTTP API refuses it")
    void whenTokenWithoutExpiryThenInvalidTokenChallenge(String path) throws Exception {
        doReturn(Jwt.withTokenValue(NO_EXPIRY_TOKEN).header("alg", "RS256").subject("alice")
                .claim(PDP_ID_CLAIM, "default").issuedAt(Instant.now()).build()).when(jwtDecoder)
                .decode(NO_EXPIRY_TOKEN);

        val response = NodeRequests.send(port, "POST", path, BODY, HttpHeaders.AUTHORIZATION,
                "Bearer " + NO_EXPIRY_TOKEN);

        val challenge = REASONED_REFUSAL.formatted(SaplJwtAuthenticationConverter.ERROR_MISSING_EXPIRY, port);
        assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactly(BASIC_CHALLENGE, challenge));
    }

    @Test
    @DisplayName("an invalid bearer token on the OpenID Authorization API is answered by OAuth2 as before, without a body")
    void whenBearerTokenInvalidOnOpenIdAuthorizationApiThenAnsweredByOauth2() throws Exception {
        val response = NodeRequests.send(port, "POST", "/access/v1/evaluation", BODY, HttpHeaders.AUTHORIZATION,
                INVALID_TOKEN);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE)).containsExactly(BASIC_CHALLENGE,
                    INVALID_CHALLENGE.formatted(port));
            assertThat(actual.body()).isEmpty();
        });
    }

    private void assertInvalidTokenRefused(HttpResponse<String> response) {
        assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactly(BASIC_CHALLENGE, INVALID_CHALLENGE.formatted(port)));
    }
}
