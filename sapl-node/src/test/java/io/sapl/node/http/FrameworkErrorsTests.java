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
package io.sapl.node.http;

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.sapl.node.auth.http.HttpAuthenticationException;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * The errors of a node that Spring answers, not the node code itself: an
 * unknown path, a method a path does not take and a failed authentication of
 * HTTP Basic. The node runs with the users of the test configuration.
 */
@DirtiesContext
@DisplayName("Errors Spring answers for the node")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FrameworkErrorsTests {

    // The challenge Spring Security sends for HTTP Basic, the same as before
    // errors became problem details.
    private static final String           BASIC_CHALLENGE = "Basic realm=\"Realm\", charset=\"UTF-8\"";
    private static final String           CREDENTIALS     = basic("xwuUaRD65G", "3j_PK71bjy!hN3*xq.xZqveU)t5hKLR_");
    private static final @Nullable String NO_CREDENTIALS  = null;
    private static final String           WRONG           = basic("xwuUaRD65G", "wrong");
    private static final String           EVALUATION      = """
            { "subject": { "type": "user", "id": "alice" }, "action": { "name": "read" },
              "resource": { "type": "file", "id": "1" } }""";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    static Path pdpDirectory;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("an error outside the OpenID Authorization API is a problem detail with the status and the headers as before")
    void whenSpringAnswersAnErrorThenProblemDetail(String request, String method, String path,
            @Nullable String authorization, @Nullable String accept, HttpStatus status, @Nullable String detail,
            @Nullable String header, @Nullable String headerValue) throws Exception {
        val response = send(method, path, authorization, accept);

        assertProblemDetail(response, status, detail);
        if (header != null) {
            assertThat(response.headers().allValues(header)).containsExactly(headerValue);
        }
    }

    static Stream<Arguments> whenSpringAnswersAnErrorThenProblemDetail() {
        val notFound = HttpStatus.NOT_FOUND;
        val failed   = HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED;
        return Stream.of(
                arguments("an unknown path", "GET", "/does-not-exist", CREDENTIALS, null, notFound,
                        ProblemDetailErrorController.ERROR_NOT_FOUND, null, null),
                arguments("an unknown path for a browser", "GET", "/does-not-exist", CREDENTIALS,
                        MediaType.TEXT_HTML_VALUE, notFound, ProblemDetailErrorController.ERROR_NOT_FOUND, null, null),
                arguments("an unknown path of the SAPL HTTP API", "POST", "/api/pdp/nothing", CREDENTIALS, null,
                        notFound, ProblemDetailErrorController.ERROR_NOT_FOUND, null, null),
                arguments("an unknown operation of the Attribute API", "POST", "/api/attributes/volatile/nothing",
                        CREDENTIALS, null, notFound, ProblemDetailErrorController.ERROR_NOT_FOUND, null, null),
                arguments("an actuator endpoint that is not offered", "GET", "/actuator/info", CREDENTIALS, null,
                        notFound, ProblemDetailErrorController.ERROR_NOT_FOUND, null, null),
                arguments("GET on the Attribute API", "GET", "/api/attributes/volatile/read", CREDENTIALS, null,
                        HttpStatus.METHOD_NOT_ALLOWED, null, HttpHeaders.ALLOW, "POST"),
                arguments("no credentials", "POST", "/api/attributes/volatile/read", NO_CREDENTIALS, null,
                        HttpStatus.UNAUTHORIZED, failed, HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE),
                arguments("no credentials on an unknown path", "GET", "/does-not-exist", NO_CREDENTIALS, null,
                        HttpStatus.UNAUTHORIZED, failed, HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE),
                arguments("wrong credentials", "POST", "/api/attributes/volatile/read", WRONG, null,
                        HttpStatus.UNAUTHORIZED, failed, HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("the OpenID Authorization API answers its errors as before, without a problem detail")
    void whenSpringAnswersAnErrorOfTheOpenIdAuthorizationApiThenAsBefore(String request, String method, String path,
            @Nullable String authorization, HttpStatus status, @Nullable String header, @Nullable String headerValue)
            throws Exception {
        val response = send(method, path, authorization, null);
        val body     = JSON.readTree(response.body());

        assertThat(response).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(status.value());
            assertThat(actual.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValueSatisfying(
                    type -> assertThat(MediaType.parseMediaType(type)).isEqualTo(MediaType.APPLICATION_JSON));
            assertThat(body.propertyNames()).containsExactlyInAnyOrder("timestamp", "status", "error", "path");
            if (header != null) {
                assertThat(actual.headers().allValues(header)).containsExactly(headerValue);
            }
        });
    }

    static Stream<Arguments> whenSpringAnswersAnErrorOfTheOpenIdAuthorizationApiThenAsBefore() {
        return Stream.of(
                arguments("an unknown path", "POST", "/access/v1/nothing", CREDENTIALS, HttpStatus.NOT_FOUND, null,
                        null),
                arguments("GET on the evaluation", "GET", "/access/v1/evaluation", CREDENTIALS,
                        HttpStatus.METHOD_NOT_ALLOWED, HttpHeaders.ALLOW, "POST"),
                arguments("no credentials", "POST", "/access/v1/evaluation", NO_CREDENTIALS, HttpStatus.UNAUTHORIZED,
                        HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE));
    }

    @Test
    @DisplayName("a 405 of the SAPL HTTP API names the methods its path takes")
    void whenSaplHttpApiRefusesMethodThenAllowNamesPost() throws Exception {
        val response = send("GET", PdpHttpPaths.DECIDE_ONCE, NO_CREDENTIALS, null);

        assertThat(response).satisfies(actual -> assertProblemDetail(actual, HttpStatus.METHOD_NOT_ALLOWED, null),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.ALLOW)).containsExactly("POST"));
    }

    @Test
    @DisplayName("the health of the node answers as before, without credentials")
    void whenHealthIsAskedThenItsOwnAnswer() throws Exception {
        val response = send("GET", "/actuator/health", NO_CREDENTIALS, null);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(HttpStatus.OK.value());
            assertThat(JSON.readTree(actual.body()).path("status").asString()).isEqualTo("UP");
        });
    }

    private HttpResponse<String> send(String method, String path, @Nullable String authorization,
            @Nullable String accept) throws IOException, InterruptedException {
        val headers = new ArrayList<String>();
        if (authorization != null) {
            headers.addAll(List.of(HttpHeaders.AUTHORIZATION, authorization));
        }
        if (accept != null) {
            headers.addAll(List.of(HttpHeaders.ACCEPT, accept));
        }
        val body = "POST".equals(method) ? EVALUATION : null;
        return NodeRequests.send(port, method, path, body, headers.toArray(String[]::new));
    }

    private static String basic(String username, String password) {
        return "Basic "
                + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
