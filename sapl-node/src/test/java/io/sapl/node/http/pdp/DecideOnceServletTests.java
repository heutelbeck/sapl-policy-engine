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
package io.sapl.node.http.pdp;

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITHOUT_KEYS;
import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static io.sapl.node.http.pdp.AbstractBypassServlet.ERROR_REQUEST_BODY_TOO_LARGE;
import static io.sapl.node.http.pdp.DecideOnceServlet.ERROR_MALFORMED_SUBSCRIPTION;
import static io.sapl.node.http.pdp.TooLargeInputStream.oversizedRequest;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthHandler.HttpAuthResult;
import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("DecideOnceServlet")
@ExtendWith(MockitoExtension.class)
class DecideOnceServletTests {

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @Mock
    private HttpAuthHandler authHandler;

    private final JsonMapper mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    @ValueSource(strings = { "{ \"subject\": ", "null", "[]", "{}" })
    @ParameterizedTest(name = "Rejected body {0}")
    @DisplayName("malformed subscription JSON is rejected with a problem detail of 400 and the PDP is never consulted")
    void whenSubscriptionJsonIsMalformedThenBadRequestAndPdpNotCalled(String body) throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        val request = new MockHttpServletRequest();
        request.setContent(body.getBytes(UTF_8));
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(request, response);

        assertProblemDetail(response, HttpStatus.BAD_REQUEST, ERROR_MALFORMED_SUBSCRIPTION);
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a failed authentication is rejected with a problem detail of 401 and the PDP is never consulted")
    void whenAuthenticationFailsThenUnauthorizedAndPdpNotCalled() throws Exception {
        when(authHandler.authenticate(any())).thenThrow(new HttpAuthenticationException("no credentials"));
        val request  = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(request, response);

        assertProblemDetail(response, HttpStatus.UNAUTHORIZED, HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a chunked over-limit body is rejected with a problem detail of 413 and the PDP is never consulted")
    void whenBodyExceedsLimitThenContentTooLargeAndPdpNotCalled() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(oversizedRequest(), response);

        assertProblemDetail(response, HttpStatus.CONTENT_TOO_LARGE, ERROR_REQUEST_BODY_TOO_LARGE);
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a request with another method than POST is refused with a problem detail of 405 that allows only POST")
    void whenMethodIsNotPostThenProblemDetailOfMethodNotAllowed() throws Exception {
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS)
                .service(new MockHttpServletRequest("GET", "/api/pdp/decide-once"), response);

        assertThat(response).satisfies(actual -> assertProblemDetail(actual, HttpStatus.METHOD_NOT_ALLOWED, null),
                actual -> assertThat(actual.getHeaders(HttpHeaders.ALLOW)).containsExactly("POST"));
        verifyNoInteractions(pdp, authHandler);
    }

    @Test
    @DisplayName("a PDP failure fails closed: SC_OK with an INDETERMINATE decision and no stack leak")
    void whenPdpThrowsThenFailsClosedToIndeterminate() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        when(pdp.decideOnce(any(), any())).thenThrow(new RuntimeException("boom"));
        val request = new MockHttpServletRequest();
        request.setContent("{\"subject\":\"alice\",\"action\":\"read\",\"resource\":\"doc\"}".getBytes(UTF_8));
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(request, response);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
            assertThat(actual.getContentAsString()).contains("INDETERMINATE");
        });
    }
}
