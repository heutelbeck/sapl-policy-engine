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
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.NodeRequests;
import lombok.val;

@DirtiesContext
@DisplayName("A node with HTTP Basic and OAuth2 refusing a request without valid credentials")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class BasicAndOauth2ErrorsTests extends RefusedCredentialsTestSupport {

    private static final String BODY              = """
            {"name": "test.value"}""";
    private static final String INVALID_TOKEN     = "Bearer not.a.token";
    private static final String REASON            = "The token is not signed by the issuer.";
    private static final String METADATA          = "resource_metadata=\"http://localhost:%d/.well-known/oauth-protected-resource\"";
    private static final String BEARER_CHALLENGE  = "Bearer " + METADATA;
    private static final String INVALID_CHALLENGE = "Bearer error=\"invalid_token\", error_description=\"" + REASON
            + "\", error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", " + METADATA;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @DynamicPropertySource
    static void basicAndOauth2(DynamicPropertyRegistry registry) {
        node(registry);
        registry.add("io.sapl.node.allow-api-key-auth", () -> "false");
        registry.add("io.sapl.node.allow-basic-auth", () -> "true");
        registry.add("io.sapl.node.allow-oauth2-auth", () -> "true");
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

    @Test
    @DisplayName("an invalid bearer token gets a problem detail of 401 that names HTTP Basic and why OAuth2 refused the token")
    void whenBearerTokenInvalidThenProblemDetailWithBasicAndInvalidTokenChallenge() throws Exception {
        val response = NodeRequests.send(port, "POST", "/api/attributes/read", BODY, HttpHeaders.AUTHORIZATION,
                INVALID_TOKEN);

        assertProblemDetail(response, HttpStatus.UNAUTHORIZED, HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
        assertThat(response.headers().allValues(HttpHeaders.WWW_AUTHENTICATE)).containsExactly(BASIC_CHALLENGE,
                INVALID_CHALLENGE.formatted(port));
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
}
