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
import static io.sapl.node.http.ProblemDetailAssertions.problemDetailOf;
import static io.sapl.node.http.attributes.AttributeApiExceptionHandler.ERROR_BODY_UNREADABLE;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.node.http.attributes.AttributeApiExceptionHandler.ERROR_NO_INSTANCE;
import static io.sapl.node.http.attributes.AttributeApiExceptionHandler.ERROR_NO_VALUE;
import static io.sapl.node.http.attributes.AttributeApiExceptionHandler.ERROR_UNEXPECTED;
import static io.sapl.node.http.attributes.AttributeApiExceptionHandler.RETRY_AFTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import lombok.val;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayName("AttributeApiController")
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(controllers = AttributeApiController.class)
@ContextConfiguration(classes = { AttributeApiController.class, AttributeApiExceptionHandler.class })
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

    @Test
    @DisplayName("a write and a delete answer 204 once they took effect")
    void whenChangeTookEffectThenNoContent() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);

        for (val path : List.of("/api/attributes/volatile/write", "/api/attributes/volatile/delete")) {
            mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    @DisplayName("a read answers the bare value of the PDP id of the caller")
    void whenReadThenBareValue() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.read(PDP_ID, VOLATILE, BODY)).thenReturn(JsonNodeFactory.instance.stringNode("x"));

        mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(content().json("\"x\""));
    }

    @Test
    @DisplayName("a list and a count without a body take all values")
    void whenListOrCountWithoutBodyThenAll() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.list(PDP_ID, VOLATILE, null)).thenReturn(List.of());
        when(service.count(PDP_ID, VOLATILE, null)).thenReturn(7L);

        mockMvc.perform(post("/api/attributes/volatile/list")).andExpect(status().isOk())
                .andExpect(content().json("[]"));
        mockMvc.perform(post("/api/attributes/volatile/count")).andExpect(status().isOk())
                .andExpect(content().string("7"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "read", "write", "delete", "list", "count" })
    @DisplayName("an invalid request answers a problem detail of 400 with the reason")
    void whenRequestInvalidThenBadRequestWithReason(String operation) throws Exception {
        when(service.read(any(), eq(VOLATILE), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        doThrow(new IllegalArgumentException(INVALID)).when(service).write(any(), eq(VOLATILE), eq(BODY));
        doThrow(new IllegalArgumentException(INVALID)).when(service).delete(any(), eq(VOLATILE), eq(BODY));
        when(service.list(any(), eq(VOLATILE), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));
        when(service.count(any(), eq(VOLATILE), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));

        mockMvc.perform(
                post("/api/attributes/volatile/" + operation).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(HttpStatus.BAD_REQUEST, INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "read", "write", "delete" })
    @DisplayName("a read, a write or a delete without a body answers a problem detail of 400 and reaches no repository")
    void whenBodyMissingThenBadRequest(String operation) throws Exception {
        mockMvc.perform(post("/api/attributes/volatile/" + operation))
                .andExpect(problemDetail(HttpStatus.BAD_REQUEST, ERROR_BODY_UNREADABLE));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("an address without a value answers a problem detail of 404 whose type tells a machine there is no value")
    void whenNoValueThenNotFound() throws Exception {
        when(service.read(any(), eq(VOLATILE), eq(BODY))).thenThrow(new NoSuchElementException());

        mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(AttributeApiController.PROBLEM_TYPE_NO_VALUE, HttpStatus.NOT_FOUND,
                        ERROR_NO_VALUE));
    }

    @Test
    @DisplayName("a caller who gets no attribute repository instance under the name of the path gets a problem detail of 404 whose type tells a machine so, and nothing about why")
    void whenNoInstanceThenNotFound() throws Exception {
        when(service.read(any(), eq("other"), eq(BODY))).thenThrow(new NoSuchAttributeRepositoryException());

        mockMvc.perform(post("/api/attributes/other/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(AttributeApiController.PROBLEM_TYPE_NO_ATTRIBUTE_REPOSITORY,
                        HttpStatus.NOT_FOUND, ERROR_NO_INSTANCE));
    }

    @Test
    @DisplayName("a change the database refuses for its data answers a problem detail of 422, so that the caller does not try again")
    void whenRefusedThenUnprocessableContent() throws Exception {
        doThrow(new TransactionRefusedException(REFUSED)).when(service).write(any(), eq(VOLATILE), eq(BODY));

        mockMvc.perform(post("/api/attributes/volatile/write").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(HttpStatus.UNPROCESSABLE_CONTENT, REFUSED));
    }

    @Test
    @DisplayName("a change too large to ever be stored answers a problem detail of 413, so that the caller does not try again")
    void whenTooLargeThenContentTooLarge() throws Exception {
        doThrow(new TransactionTooLargeException(TOO_LARGE)).when(service).write(any(), eq(VOLATILE), eq(BODY));

        mockMvc.perform(post("/api/attributes/volatile/write").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(HttpStatus.CONTENT_TOO_LARGE, TOO_LARGE));
    }

    @Test
    @DisplayName("an unavailable repository answers a problem detail of 503 with its message and when to try again")
    void whenRepositoryUnavailableThenServiceUnavailableWithRetryAfter() throws Exception {
        when(service.read(any(), eq(VOLATILE), eq(BODY)))
                .thenThrow(new AttributeRepositoryUnavailableException(UNAVAILABLE));

        mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.toSeconds())))
                .andExpect(problemDetail(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE));
    }

    @Test
    @DisplayName("an unexpected failure answers a problem detail of 500 with a message that names no internals")
    void whenUnexpectedExceptionThenHttpInternalServerError() throws Exception {
        when(service.read(any(), eq(VOLATILE), eq(BODY))).thenThrow(new IllegalStateException("internal detail"));

        mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(problemDetail(HttpStatus.INTERNAL_SERVER_ERROR, ERROR_UNEXPECTED));
    }

    @Test
    @DisplayName("a refused request of a client that accepts only events still answers the problem detail")
    void whenClientAcceptsOnlyEventsThenProblemDetailAnyway() throws Exception {
        when(service.read(any(), eq(VOLATILE), eq(BODY))).thenThrow(new IllegalArgumentException(INVALID));

        mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM).content(BODY))
                .andExpect(problemDetail(HttpStatus.BAD_REQUEST, INVALID));
    }

    @Test
    @DisplayName("a value for a client that accepts only images answers the problem detail of Spring MVC for 406")
    void whenClientAcceptsOnlyImagesThenProblemDetailOfNotAcceptable() throws Exception {
        when(tenantResolver.resolve()).thenReturn(PDP_ID);
        when(service.read(PDP_ID, VOLATILE, BODY)).thenReturn(JsonNodeFactory.instance.stringNode("x"));

        val response = mockMvc.perform(post("/api/attributes/volatile/read").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.IMAGE_PNG).content(BODY)).andReturn().getResponse();

        assertThat(problemDetailOf(response, HttpStatus.NOT_ACCEPTABLE).path("detail").asString()).isNotBlank();
    }
}
