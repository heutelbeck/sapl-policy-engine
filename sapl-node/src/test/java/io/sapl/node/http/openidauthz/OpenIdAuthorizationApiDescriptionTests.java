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
package io.sapl.node.http.openidauthz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import io.sapl.spring.pdp.embedded.PdpObjectMapperAutoConfiguration;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("OpenID Authorization API description")
@WebMvcTest(controllers = OpenIdAuthorizationApiController.class)
@ContextConfiguration(classes = { OpenIdAuthorizationApiController.class, PdpObjectMapperAutoConfiguration.class })
@ImportAutoConfiguration({ SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class })
class OpenIdAuthorizationApiDescriptionTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @MockitoBean
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @Autowired
    private MockMvc mockMvc;

    @MethodSource
    @ParameterizedTest(name = "{1} of {0}")
    @DisplayName("free-form attributes are described as free-form objects")
    void whenDescribedThenFreeFormAttributesAreFreeFormObjects(String schema, String property) throws Exception {
        val described = schemas().path(schema).path("properties").path(property);

        assertThatObject(described).satisfies(actual -> {
            assertThat(actual.path("type").asString()).isEqualTo("object");
            assertThat(actual.path("additionalProperties")).isEqualTo(JSON.createObjectNode());
            assertThat(actual.propertyNames()).containsExactlyInAnyOrder("type", "additionalProperties", "description");
        });
    }

    static Stream<Arguments> whenDescribedThenFreeFormAttributesAreFreeFormObjects() {
        return Stream.of(arguments("OpenIdSubject", "properties"), arguments("OpenIdAction", "properties"),
                arguments("OpenIdResource", "properties"), arguments("OpenIdEvaluationRequest", "context"),
                arguments("OpenIdEvaluationResponse", "context"));
    }

    @Test
    @DisplayName("only the types of the API are described")
    void whenDescribedThenOnlyTheTypesOfTheApiAreDescribed() throws Exception {
        assertThat(schemas().propertyNames()).containsExactlyInAnyOrder("OpenIdSubject", "OpenIdAction",
                "OpenIdResource", "OpenIdEvaluationRequest", "OpenIdEvaluationResponse");
    }

    private JsonNode schemas() throws Exception {
        val description = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return JSON.readTree(description).path("components").path("schemas");
    }
}
