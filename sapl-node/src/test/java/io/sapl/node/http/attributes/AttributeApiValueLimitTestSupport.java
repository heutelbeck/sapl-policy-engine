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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * A node without authentication whose PDP id names a largest value for its
 * attribute repository, and the writes of its Attribute API.
 */
abstract class AttributeApiValueLimitTestSupport {

    static final int      MAX_VALUE_BYTES = 64;
    static final Duration WAIT            = Duration.ofSeconds(20);

    @TempDir
    static Path pdpDirectory;

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    /**
     * Names the attribute repository of the default PDP id.
     *
     * @param configuration the content of {@code ext-attributerepository.json}
     * @throws IOException if the file cannot be written
     */
    static void nameRepository(String configuration) throws IOException {
        Files.writeString(pdpDirectory.resolve("ext-attributerepository.json"), configuration);
    }

    ResultActions write(String text) throws Exception {
        return mockMvc.perform(post("/api/attributes/write").contentType(MediaType.APPLICATION_JSON).content("""
                {"operations": [{"name": "test.value", "value": "%s"}]}""".formatted(text)));
    }
}
