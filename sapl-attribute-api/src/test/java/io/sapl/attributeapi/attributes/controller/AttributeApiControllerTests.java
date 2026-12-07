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

import static io.sapl.attributeapi.attributes.controller.AttributeApiController.ERROR_BODY_UNREADABLE;
import static io.sapl.attributeapi.attributes.controller.AttributeApiController.ERROR_UNEXPECTED;
import static io.sapl.attributeapi.attributes.controller.AttributeApiController.RETRY_AFTER;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.attributeapi.attributes.service.AttributeApiService;
import io.sapl.attributeapi.attributes.service.AttributeApiService.Outcome;
import io.sapl.attributeapi.attributes.service.TransactionRefusedException;
import io.sapl.attributeapi.attributes.service.TransactionTooLargeException;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import lombok.val;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayName("AttributeApiController")
@WebMvcTest(AttributeApiController.class)
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = "io.sapl.attribute-api.enabled=true")
class AttributeApiControllerTests {

    private static final String PDP_ID      = "tenant";
    private static final String BODY        = """
            {"name": "sapl.test"}""";
    private static final String INVALID     = "The member 'surplus' is unknown here.";
    private static final String REFUSED     = "The database refuses the change.";
    private static final String TOO_LARGE   = "The change is too large for the attribute repository to store.";
    private static final String UNAVAILABLE = "The attribute repository is closed.";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AttributeApiService service;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @MethodSource("outcomes")
    @ParameterizedTest(name = "{0} answers {1} when the change is {0}")
    @DisplayName("a write and a delete answer 204 once they took effect and 202 while they wait for the database")
    void whenChangeThenStatusOfItsOutcome(Outcome outcome, int status) throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.write(PDP_ID, BODY)).thenReturn(outcome);
        when(service.delete(PDP_ID, BODY)).thenReturn(outcome);

        for (val path : List.of("/api/attributes/write", "/api/attributes/delete")) {
            mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().is(status));
        }
    }

    static Stream<Arguments> outcomes() {
        return Stream.of(arguments(Outcome.APPLIED, 204), arguments(Outcome.PENDING, 202));
    }

    @Test
    @DisplayName("a read answers the bare value of the PDP id of the caller")
    void whenReadThenBareValue() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.read(PDP_ID, BODY)).thenReturn(JsonNodeFactory.instance.stringNode("x"));

        mockMvc.perform(post("/api/attributes/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(content().json("\"x\""));
    }

    @Test
    @DisplayName("a list and a count without a body take all values")
    void whenListOrCountWithoutBodyThenAll() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.list(PDP_ID, null)).thenReturn(List.of());
        when(service.count(PDP_ID, null)).thenReturn(7L);

        mockMvc.perform(post("/api/attributes/list")).andExpect(status().isOk()).andExpect(content().json("[]"));
        mockMvc.perform(post("/api/attributes/count")).andExpect(status().isOk()).andExpect(content().string("7"));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("an invalid request answers 400 with the reason")
    @ValueSource(strings = { "read", "write", "delete", "list", "count" })
    void whenRequestInvalidThenBadRequestWithReason(String operation) throws Exception {
        when(service.read(any(), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        when(service.write(any(), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        when(service.delete(any(), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        when(service.list(any(), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        when(service.count(any(), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));

        mockMvc.perform(post("/api/attributes/" + operation).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(content().string(INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "read", "write", "delete" })
    @DisplayName("a read, a write or a delete without a body answers 400 and reaches no repository")
    void whenBodyMissingThenBadRequest(String operation) throws Exception {
        mockMvc.perform(post("/api/attributes/" + operation)).andExpect(status().isBadRequest())
                .andExpect(content().string(ERROR_BODY_UNREADABLE));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("an address without a value answers 404")
    void whenNoValueThenNotFound() throws Exception {
        when(service.read(any(), eq(BODY))).thenThrow(new NoSuchElementException());

        mockMvc.perform(post("/api/attributes/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a change the database refuses for its data answers 422, so that the caller does not try again")
    void whenRefusedThenUnprocessableContent() throws Exception {
        when(service.write(any(), eq(BODY))).thenThrow(new TransactionRefusedException(REFUSED));

        mockMvc.perform(post("/api/attributes/write").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableContent()).andExpect(content().string(REFUSED));
    }

    @Test
    @DisplayName("a change too large to ever be stored answers 413, so that the caller does not try again")
    void whenTooLargeThenContentTooLarge() throws Exception {
        when(service.write(any(), eq(BODY))).thenThrow(new TransactionTooLargeException(TOO_LARGE));

        mockMvc.perform(post("/api/attributes/write").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isContentTooLarge()).andExpect(content().string(TOO_LARGE));
    }

    @Test
    @DisplayName("an unavailable repository answers 503 with its message and when to try again")
    void whenRepositoryUnavailableThenServiceUnavailableWithRetryAfter() throws Exception {
        when(service.read(any(), eq(BODY))).thenThrow(new AttributeRepositoryUnavailableException(UNAVAILABLE));

        mockMvc.perform(post("/api/attributes/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.toSeconds())))
                .andExpect(content().string(UNAVAILABLE));
    }

    @Test
    @DisplayName("an unexpected failure answers 500 with a message that names no internals")
    void whenUnexpectedExceptionThenHttpInternalServerError() throws Exception {
        when(service.read(any(), eq(BODY))).thenThrow(new IllegalStateException("internal detail"));

        mockMvc.perform(post("/api/attributes/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isInternalServerError()).andExpect(content().string(ERROR_UNEXPECTED));
    }
}
