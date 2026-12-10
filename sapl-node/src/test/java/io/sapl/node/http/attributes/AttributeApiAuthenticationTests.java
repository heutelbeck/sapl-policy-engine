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
package io.sapl.node.http.attributes;

import static io.sapl.node.http.ProblemDetailAssertions.problemDetail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.node.auth.http.HttpAuthenticationException;

@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API of a node that asks for an API key")
class AttributeApiAuthenticationTests {

    private static final String BODY = """
            {"operations": [{"name": "sapl.guarded", "value": 1}]}""";

    @TempDir
    static Path pdpDirectory;

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "false");
        registry.add("io.sapl.node.allow-basic-auth", () -> "false");
        registry.add("io.sapl.node.allow-api-key-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "read", "write", "delete", "list", "count" })
    @DisplayName("refuses a request without credentials with a problem detail of 401 that asks for a bearer token")
    void whenNoCredentialsThenUnauthorized(String operation) throws Exception {
        mockMvc.perform(
                post("/api/attributes/volatile/" + operation).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(
                        problemDetail(HttpStatus.UNAUTHORIZED, HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED))
                .andExpect(header().stringValues(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "read", "write", "delete", "list", "count" })
    @DisplayName("refuses a request with an API key the node does not know with a problem detail of 401")
    void whenUnknownApiKeyThenUnauthorized(String operation) throws Exception {
        mockMvc.perform(post("/api/attributes/volatile/" + operation).contentType(MediaType.APPLICATION_JSON)
                .content(BODY).header(HttpHeaders.AUTHORIZATION, "Bearer sapl_unknownkey_notasecret"))
                .andExpect(problemDetail(HttpStatus.UNAUTHORIZED,
                        HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED));
    }
}
