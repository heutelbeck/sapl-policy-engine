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
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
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

/**
 * A node that accepts OAuth2 tokens and refuses a request without a valid
 * one. The challenges are those Spring Security sent before errors became
 * problem details, with the metadata of the protected resource of RFC 9728.
 */
@DirtiesContext
@DisplayName("A node with OAuth2 refusing a token")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class BearerTokenErrorsTests {

    private static final String INVALID_TOKEN     = "Bearer not.a.token";
    private static final String REASON            = "The token is not signed by the issuer.";
    private static final String METADATA          = "resource_metadata=\"http://localhost:%d/.well-known/oauth-protected-resource\"";
    private static final String CHALLENGE         = "Bearer " + METADATA;
    private static final String INVALID_CHALLENGE = "Bearer error=\"invalid_token\", error_description=\"" + REASON
            + "\", error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", " + METADATA;

    @TempDir
    static Path pdpDirectory;

    @LocalServerPort
    private int port;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-basic-auth", () -> "false");
        registry.add("io.sapl.node.allow-oauth2-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    @BeforeEach
    void refuseEveryToken() {
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException(REASON));
    }

    @MethodSource("refusals")
    @ParameterizedTest(name = "{0}")
    @DisplayName("outside the OpenID Authorization API the refusal is a problem detail with the challenge as before")
    void whenTokenRefusedThenProblemDetailWithChallenge(String request, @Nullable String authorization,
            String challengeOnPort) throws Exception {
        val response = send("/api/attributes/volatile/read", authorization);

        assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactly(challengeOnPort.formatted(port)));
    }

    @MethodSource("refusals")
    @ParameterizedTest(name = "{0}")
    @DisplayName("on the OpenID Authorization API the refusal is answered as before, with the challenge and without a body")
    void whenTokenRefusedOnOpenIdAuthorizationApiThenAsBefore(String request, @Nullable String authorization,
            String challengeOnPort) throws Exception {
        val response = send("/access/v1/evaluation", authorization);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                    .containsExactly(challengeOnPort.formatted(port));
            assertThat(actual.body()).isEmpty();
        });
    }

    static Stream<Arguments> refusals() {
        return Stream.of(arguments("no token", null, CHALLENGE),
                arguments("an invalid token", INVALID_TOKEN, INVALID_CHALLENGE));
    }

    private HttpResponse<String> send(String path, @Nullable String authorization)
            throws IOException, InterruptedException {
        val body = """
                {"name": "test.value"}""";
        if (authorization == null) {
            return NodeRequests.send(port, "POST", path, body);
        }
        return NodeRequests.send(port, "POST", path, body, HttpHeaders.AUTHORIZATION, authorization);
    }
}
