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
package io.sapl.attributeapi.auth.oauth2;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import dasniko.testcontainers.keycloak.KeycloakContainer;
import io.sapl.attributeapi.AttributeApiTestApplication;

@SpringBootTest(classes = AttributeApiTestApplication.class, properties = { "io.sapl.attribute-api.enabled=true",
        "io.sapl.attribute-api.allow-oauth2-auth=true" })
@Testcontainers
@AutoConfigureMockMvc
@DisabledOnOs(OS.WINDOWS)
class OAuth2Tests {

    @Container
    static KeycloakContainer keycloak = createKeycloakContainer();

    private static KeycloakContainer createKeycloakContainer() {
        val container = new KeycloakContainer("quay.io/keycloak/keycloak:26.7");
        container.withRealmImportFile("keycloak/realm-export.json");
        return container;
    }

    @DynamicPropertySource
    static void oauth2Props(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri",
                () -> keycloak.getAuthServerUrl() + "/realms/test-realm");
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("A valid token as JWT from Keycloak authenticates the user")
    void whenTokenIsValidThenUserIsAuthenticated() throws Exception {
        val token = getToken("test-api-client", "test-api-client-secret");

        mockMvc.perform(post("/api/attributes/write").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        { "operations": [{ "name": "sapl.oauth2", "value": "test_oauth2", "ttl": 60 }] }
                        """)).andExpect(status().isNoContent());

        mockMvc.perform(post("/api/attributes/read").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"sapl.oauth2\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").value("test_oauth2"));
    }

    @Test
    @DisplayName("An valid token is unauthorized when the set claim name for the pdp id is missing")
    void whenTokenClaimIsMissingThePdpIdClaimThenHttpUnauthorized() throws Exception {
        val token = getToken("test-no-pdp-id", "test-no-pdp-id-secret");
        mockMvc.perform(post("/api/attributes/write").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        { "operations": [{ "name": "sapl.oauth2", "value": "test_oauth2", "ttl": 60 }] }
                        """)).andExpect(status().isUnauthorized());
    }

    private String getToken(String clientId, String clientSecret) throws IOException, InterruptedException {
        val tokenURL = keycloak.getAuthServerUrl() + "/realms/test-realm/protocol/openid-connect/token";
        val form     = "grant_type=client_credentials&client_id=" + clientId + "&client_secret=" + clientSecret;
        val request  = HttpRequest.newBuilder(URI.create(tokenURL))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();

        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        val json     = JsonMapper.builder().build().readTree(response.body());
        return json.get("access_token").asString();
    }
}
