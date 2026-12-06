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
package io.sapl.attributeapi.auth.apikey;

import io.sapl.attributeapi.AttributeApiTestApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E2E tests for API key authentication in the standalone attribute API.
 * Wire format is sapl_&lt;api-key-id&gt;_&lt;secret&gt;. The configured api-key is
 * the Argon2 encoding (Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8())
 * of the full raw key "sapl_Gd405gc3Ri_testsecretsecret123" below.
 */
@SpringBootTest(classes = AttributeApiTestApplication.class, properties = { "io.sapl.attribute-api.enabled=true",
        "io.sapl.attribute-api.allow-api-key-auth=true", "io.sapl.attribute-api.users[0].id=service-api-01",
        "io.sapl.attribute-api.users[0].pdpId=service-api-01", "io.sapl.attribute-api.users[0].api-key-id=Gd405gc3Ri",
        "io.sapl.attribute-api.users[0].api-key=$argon2id$v=19$m=16384,t=2,p=1$IT2dTRKDWOXkBS3oot6g5A$y4Ez2CLLAsbCua/wkIEVopbi2XumdZjYPGB2Sy1KxMM" })
@AutoConfigureMockMvc
@DisabledOnOs(OS.WINDOWS)
class ApiKeyEndToEndTests {

    private static final String VALID_KEY_HEADER   = "Bearer sapl_Gd405gc3Ri_testsecretsecret123";
    private static final String UNKNOWN_KEY_HEADER = "Bearer sapl_doesnotexist_x";

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("Valid API key authenticates and can publish and read an attribute")
    void whenApiKeyValidThenPublishAndRead() throws Exception {
        mockMvc.perform(post("/api/attributes/write").header(HttpHeaders.AUTHORIZATION, VALID_KEY_HEADER)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        { "operations": [{ "name": "sapl.apikey", "value": "test_apikey", "ttl": 60 }] }
                        """)).andExpect(status().isNoContent());

        mockMvc.perform(post("/api/attributes/read").header(HttpHeaders.AUTHORIZATION, VALID_KEY_HEADER)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"sapl.apikey\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").value("test_apikey"));
    }

    @Test
    @DisplayName("Unknown API key is rejected")
    void whenApiKeyIsUnknownThenReject() throws Exception {
        mockMvc.perform(post("/api/attributes/read").header(HttpHeaders.AUTHORIZATION, UNKNOWN_KEY_HEADER)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"sapl.apikey\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Missing Authorization header is rejected")
    void whenAuthorizationHeaderIsMissingThenReject() throws Exception {
        mockMvc.perform(post("/api/attributes/read").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"sapl.apikey\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Authorization header without the sapl_ API key prefix is rejected")
    void whenApiKeyPrefixIsWrongThenReject() throws Exception {
        mockMvc.perform(post("/api/attributes/read").header(HttpHeaders.AUTHORIZATION, "Bearer sometoken")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"sapl.apikey\"}"))
                .andExpect(status().isUnauthorized());
    }
}
