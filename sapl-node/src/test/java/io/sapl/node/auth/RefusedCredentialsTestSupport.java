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

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;

import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.NodeRequests;
import io.sapl.node.http.PdpHttpPaths;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A node refusing a request without valid credentials. The answer names every
 * kind of credentials the node accepts in {@code WWW-Authenticate}, HTTP Basic
 * first. A script that sends {@code X-Requested-With: XMLHttpRequest} is not
 * asked for HTTP Basic, so a browser shows no login dialog.
 */
abstract class RefusedCredentialsTestSupport {

    static final String BASIC_CHALLENGE = "Basic realm=\"Realm\", charset=\"UTF-8\"";

    private static final String ATTRIBUTE_API   = "/api/attributes/volatile/read";
    private static final String BODY            = """
            {"name": "test.value"}""";
    private static final String TIMESTAMP       = "timestamp";
    private static final String UNKNOWN_API_KEY = "Bearer sapl_unknown";
    private static final String UNKNOWN_USER    = "Basic "
            + Base64.getEncoder().encodeToString("nobody:wrong".getBytes(StandardCharsets.UTF_8));

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    static Path pdpDirectory;

    @LocalServerPort
    int port;

    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "false");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    /**
     * @return the challenges of a request without credentials, in their order
     */
    abstract List<String> challenges();

    /**
     * @return the challenges of a request of a script without credentials, in
     * their order
     */
    abstract List<String> challengesOfScript();

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { ATTRIBUTE_API, "/does-not-exist", PdpHttpPaths.DECIDE_ONCE,
            PdpHttpPaths.MULTI_DECIDE_ALL_ONCE, PdpHttpPaths.DECIDE })
    @DisplayName("a request without credentials gets a problem detail of 401 that names every kind of credentials")
    void whenNoCredentialsThenProblemDetailWithEveryChallenge(String path) throws IOException, InterruptedException {
        val response = NodeRequests.send(port, "POST", path, BODY);

        assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactlyElementsOf(challenges()));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { ATTRIBUTE_API, PdpHttpPaths.DECIDE_ONCE })
    @DisplayName("a script without credentials gets the same problem detail and is not asked for HTTP Basic")
    void whenScriptWithoutCredentialsThenProblemDetailWithoutBasicChallenge(String path)
            throws IOException, InterruptedException {
        val response = NodeRequests.send(port, "POST", path, BODY, "X-Requested-With", "XMLHttpRequest");

        assertThat(response).satisfies(
                actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                        .containsExactlyElementsOf(challengesOfScript()));
    }

    @MethodSource("refusedCredentials")
    @ParameterizedTest(name = "{0} on {1}")
    @DisplayName("refused credentials get the status, challenges and body of a request without credentials")
    void whenCredentialsRefusedThenAnsweredAsWithoutCredentials(String credentials, String path, String authorization)
            throws IOException, InterruptedException {
        val withoutCredentials = NodeRequests.send(port, "POST", path, BODY);
        val refused            = NodeRequests.send(port, "POST", path, BODY, HttpHeaders.AUTHORIZATION, authorization);

        assertThat(refused).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                    .containsExactlyElementsOf(challenges());
            assertThat(actual.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                    .isEqualTo(withoutCredentials.headers().firstValue(HttpHeaders.CONTENT_TYPE));
            assertThat(bodyWithoutTimestamp(actual)).isEqualTo(bodyWithoutTimestamp(withoutCredentials));
        });
        assertThat(withoutCredentials.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                .containsExactlyElementsOf(challenges());
    }

    static Stream<Arguments> refusedCredentials() {
        return Stream.of(ATTRIBUTE_API, "/access/v1/evaluation", PdpHttpPaths.DECIDE_ONCE)
                .flatMap(path -> Stream.of(arguments("an unknown API key", path, UNKNOWN_API_KEY),
                        arguments("an unknown user of HTTP Basic", path, UNKNOWN_USER)));
    }

    private static Object bodyWithoutTimestamp(HttpResponse<String> response) {
        if (response.body().isEmpty()) {
            return response.body();
        }
        val body = JSON.readTree(response.body());
        if (body instanceof ObjectNode object) {
            object.remove(TIMESTAMP);
        }
        return body;
    }
}
