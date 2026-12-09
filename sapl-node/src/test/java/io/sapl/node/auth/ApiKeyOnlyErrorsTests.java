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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.sapl.node.http.NodeRequests;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * A node that accepts API keys and nothing else. A client sends its API key as
 * a bearer token, so a request without a valid one is asked for one.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("A node with API keys only refusing a request without valid credentials")
class ApiKeyOnlyErrorsTests extends RefusedCredentialsTestSupport {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void apiKeysOnly(DynamicPropertyRegistry registry) {
        node(registry);
        registry.add("io.sapl.node.allow-api-key-auth", () -> "true");
        registry.add("io.sapl.node.allow-basic-auth", () -> "false");
    }

    @Override
    List<String> challenges() {
        return List.of(BearerChallengeEntryPoint.BEARER_CHALLENGE);
    }

    @Override
    List<String> challengesOfScript() {
        return challenges();
    }

    @Test
    @DisplayName("on the OpenID Authorization API with 401 as its specification demands, with the error body of Spring Boot")
    void whenNoCredentialsOnOpenIdAuthorizationApiThenUnauthorizedAsSpecified() throws Exception {
        val response = NodeRequests.send(port, "POST", "/access/v1/evaluation", """
                {"name": "test.value"}""");
        val body     = JSON.readTree(response.body());

        assertThat(response).satisfies(actual -> {
            assertThat(actual.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE))
                    .containsExactlyElementsOf(challenges());
            assertThat(actual.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValueSatisfying(
                    type -> assertThat(MediaType.parseMediaType(type)).isEqualTo(MediaType.APPLICATION_JSON));
            assertThat(body.propertyNames()).containsExactlyInAnyOrder("timestamp", "status", "error", "path");
        });
    }
}
