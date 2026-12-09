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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;

/**
 * The Attribute API of a node for a client whose PDP id has no accepted
 * configuration, so that it uses no attribute repository instance.
 */
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API for a PDP id without an accepted configuration")
class AttributeApiWithoutConfigurationTests {

    private static final String PDP_ID = "gamma";

    @TempDir
    static Path pdpDirectory;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AttributeRepositoryInstances instances;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @MethodSource("requests")
    @ParameterizedTest(name = "{0}")
    @DisplayName("answers 503 with the time to try again, and no instance holds a value of the PDP id")
    void whenNoAcceptedConfigurationThenUnavailableAndNothingWritten(String operation, String body) throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);

        mockMvc.perform(post("/api/attributes/" + operation).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        assertThat(instances.all()).isNotEmpty()
                .allSatisfy(instance -> assertThat(
                        ((AttributeRepositoryReader) instance.repository()).count(PDP_ID, AttributeFilter.ALL))
                        .isZero());
    }

    static Stream<Arguments> requests() {
        return Stream.of(arguments("write", """
                {"operations": [{"name": "sapl.test", "value": 1}]}"""), arguments("delete", """
                {"addresses": [{"name": "sapl.test"}]}"""), arguments("read", """
                {"name": "sapl.test"}"""), arguments("list", "{}"), arguments("count", "{}"));
    }
}
