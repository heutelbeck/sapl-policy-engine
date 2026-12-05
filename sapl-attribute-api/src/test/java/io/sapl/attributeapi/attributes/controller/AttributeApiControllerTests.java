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
package io.sapl.attributeapi.attributes.controller;

import static io.sapl.attributeapi.attributes.controller.AttributeApiController.ERROR_UNEXPECTED;
import static io.sapl.attributeapi.attributes.controller.AttributeApiController.RETRY_AFTER;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import io.sapl.attributeapi.attributes.service.AttributeApiService;
import io.sapl.attributeapi.attributes.service.AttributeApiService.Outcome;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import lombok.val;

@WebMvcTest(AttributeApiController.class)
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = "io.sapl.attribute-api.enabled=true")
@DisplayName("AttributeApiController")
class AttributeApiControllerTests {

    private static final String NAME        = "sapl.test";
    private static final String UNAVAILABLE = "The attribute repository is closed.";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AttributeApiService service;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @ParameterizedTest(name = "{0} answers {1} when the change is {0}")
    @MethodSource("outcomes")
    @DisplayName("a change answers 204 once it took effect and 202 while it waits for the database")
    void whenChangeThenStatusOfItsOutcome(Outcome outcome, int status) throws Exception {
        when(service.publish(isNull(), eq(NAME), any(), any(), any())).thenReturn(outcome);
        when(service.delete(isNull(), eq(NAME), any(), any())).thenReturn(outcome);
        when(service.patchBatchChange(any(), anyList())).thenReturn(outcome);

        for (val request : changes()) {
            mockMvc.perform(request).andExpect(status().is(status));
        }
    }

    static Stream<Arguments> outcomes() {
        return Stream.of(arguments(Outcome.APPLIED, 204), arguments(Outcome.PENDING, 202));
    }

    @Test
    @DisplayName("an unavailable repository answers 503 with its message and when to try again")
    void whenRepositoryUnavailableThenServiceUnavailableWithRetryAfter() throws Exception {
        when(service.get(isNull(), eq(NAME), any(), any()))
                .thenThrow(new AttributeRepositoryUnavailableException(UNAVAILABLE));

        mockMvc.perform(get("/api/attributes/" + NAME)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.toSeconds())))
                .andExpect(content().string(UNAVAILABLE));
    }

    @Test
    @DisplayName("an unexpected failure answers 500 with a message that names no internals")
    void whenUnexpectedExceptionThenHttpInternalServerError() throws Exception {
        when(service.get(isNull(), eq(NAME), any(), any())).thenThrow(new IllegalStateException("internal detail"));

        mockMvc.perform(get("/api/attributes/" + NAME)).andExpect(status().isInternalServerError())
                .andExpect(content().string(ERROR_UNEXPECTED));
    }

    private static RequestBuilder[] changes() {
        return new RequestBuilder[] { put("/api/attributes/" + NAME).contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "x" }"""), delete("/api/attributes/" + NAME),
                patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                        [ { "op": "delete", "name": "sapl.test" } ]""") };
    }
}
