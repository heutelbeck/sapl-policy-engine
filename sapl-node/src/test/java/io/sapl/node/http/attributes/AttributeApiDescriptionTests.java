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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Attribute API description")
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(controllers = AttributeApiController.class)
@ContextConfiguration(classes = { AttributeApiController.class, AttributeApiExceptionHandler.class })
@ImportAutoConfiguration({ SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class })
class AttributeApiDescriptionTests {

    private static final JsonMapper JSON                     = JsonMapper.builder().build();
    private static final String     PROBLEM_DETAIL           = "ProblemDetail";
    private static final String     PROBLEM_DETAIL_REFERENCE = "#/components/schemas/" + PROBLEM_DETAIL;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AttributeApiService service;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @Test
    @DisplayName("the problem detail is the only type of the API, and no type of the Java implementation appears")
    void whenDescribedThenTheProblemDetailIsTheOnlyType() throws Exception {
        val schemas = description().path("components").path("schemas");

        assertThatObject(schemas).satisfies(
                actual -> assertThat(actual.propertyNames()).containsExactly(PROBLEM_DETAIL),
                actual -> assertThat(actual.path(PROBLEM_DETAIL).path("properties").propertyNames())
                        .containsExactlyInAnyOrder("title", "status", "detail"));
    }

    @MethodSource
    @ParameterizedTest(name = "{1} of {0}")
    @DisplayName("a rejected request is described with a reference to the problem detail the client receives")
    void whenRequestIsRejectedThenTheProblemDetailIsReferenced(String operation, String status) throws Exception {
        val content = response(operation, status).path("content");

        assertThatObject(content).satisfies(
                actual -> assertThat(actual.propertyNames()).containsExactly(MediaType.APPLICATION_PROBLEM_JSON_VALUE),
                actual -> assertThat(
                        actual.path(MediaType.APPLICATION_PROBLEM_JSON_VALUE).path("schema").path("$ref").asString())
                        .isEqualTo(PROBLEM_DETAIL_REFERENCE));
    }

    static Stream<Arguments> whenRequestIsRejectedThenTheProblemDetailIsReferenced() {
        return Stream.of(arguments("read", "400"), arguments("read", "413"), arguments("read", "503"),
                arguments("write", "400"), arguments("write", "413"), arguments("write", "422"),
                arguments("write", "503"), arguments("delete", "400"), arguments("delete", "413"),
                arguments("delete", "422"), arguments("delete", "503"), arguments("list", "400"),
                arguments("list", "413"), arguments("list", "503"), arguments("count", "400"),
                arguments("count", "413"), arguments("count", "503"));
    }

    @Test
    @DisplayName("a read without a value is described with the problem detail whose type tells it apart")
    void whenReadFindsNoValueThenTheProblemDetailWithTypeIsDescribed() throws Exception {
        val content = response("read", "404").path("content");

        assertThatObject(content).satisfies(
                actual -> assertThat(actual.propertyNames()).containsExactly(MediaType.APPLICATION_PROBLEM_JSON_VALUE),
                actual -> assertThat(actual.path(MediaType.APPLICATION_PROBLEM_JSON_VALUE).path("schema")
                        .path("properties").propertyNames())
                        .containsExactlyInAnyOrder("type", "title", "status", "detail"));
    }

    @MethodSource
    @ParameterizedTest(name = "{1} of {0}")
    @DisplayName("an answer without a body is described without content")
    void whenAnswerHasNoBodyThenNoContentIsDescribed(String operation, String status) throws Exception {
        assertThat(response(operation, status).has("content")).isFalse();
    }

    static Stream<Arguments> whenAnswerHasNoBodyThenNoContentIsDescribed() {
        return Stream.of(arguments("write", "202"), arguments("write", "204"), arguments("delete", "202"),
                arguments("delete", "204"));
    }

    @MethodSource
    @ParameterizedTest(name = "{0} answers {1}")
    @DisplayName("a successful read, list and count is described as the JSON the client receives")
    void whenAnswerIsJsonThenItsShapeIsDescribed(String operation, String type) throws Exception {
        val content = response(operation, "200").path("content");

        assertThatObject(content).satisfies(
                actual -> assertThat(actual.propertyNames()).containsExactly("application/json"),
                actual -> assertThat(actual.path("application/json").path("schema").path("type").asString())
                        .isEqualTo(type));
    }

    static Stream<Arguments> whenAnswerIsJsonThenItsShapeIsDescribed() {
        return Stream.of(arguments("list", "array"), arguments("count", "integer"));
    }

    @Test
    @DisplayName("a read is described as any JSON value, not as a type of the Java implementation")
    void whenReadSucceedsThenAnyJsonValueIsDescribed() throws Exception {
        val content = response("read", "200").path("content");

        assertThatObject(content).satisfies(
                actual -> assertThat(actual.propertyNames()).containsExactly("application/json"),
                actual -> assertThat(actual.path("application/json").path("schema").has("$ref")).isFalse());
    }

    private JsonNode response(String operation, String status) throws Exception {
        return description().path("paths").path("/api/attributes/{attributeRepository}/" + operation).path("post")
                .path("responses").path(status);
    }

    private JsonNode description() throws Exception {
        val description = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return JSON.readTree(description);
    }
}
