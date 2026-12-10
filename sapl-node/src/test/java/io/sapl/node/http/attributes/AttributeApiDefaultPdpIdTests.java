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

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.AttributeValue.Present;
import lombok.val;

/**
 * The PDP id of a request to the Attribute API whose authentication names
 * none, on a node that serves several PDP ids.
 */
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API of a node with its own default PDP id")
class AttributeApiDefaultPdpIdTests {

    private static final String NODE_DEFAULT_PDP_ID = "fallback";

    private static final Duration WAIT = Duration.ofSeconds(20);

    @TempDir
    static Path pdpDirectory;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) throws IOException {
        Files.createDirectories(pdpDirectory.resolve(NODE_DEFAULT_PDP_ID));
        registry.add("io.sapl.pdp.embedded.pdp-config-type", () -> "MULTI_DIRECTORY");
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "true");
        registry.add("io.sapl.node.default-pdp-id", () -> NODE_DEFAULT_PDP_ID);
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AttributeRepositoryRegistry registry;

    @Test
    @DisplayName("writes a value of a request without authentication under the default PDP id of the node")
    void whenWrittenWithoutAuthenticationThenUnderTheDefaultPdpIdOfTheNode() {
        val write = post("/api/attributes/volatile/write").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operations\": [{\"name\": \"sapl.written\", \"value\": 1}]}");

        await().atMost(WAIT).untilAsserted(() -> mockMvc.perform(write).andExpect(status().isNoContent()));

        val reader = (AttributeRepositoryReader) ((Registered) registry.repositoryFor(NODE_DEFAULT_PDP_ID, VOLATILE))
                .repository();
        assertThat(reader.get(NODE_DEFAULT_PDP_ID, new AttributeAddress(null, "sapl.written", List.of())))
                .isInstanceOf(Present.class);
    }
}
