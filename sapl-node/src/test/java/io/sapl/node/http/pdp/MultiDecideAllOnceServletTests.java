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

import static io.sapl.node.MultiSubscriptionLimits.exceededMessage;
import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITHOUT_KEYS;
import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static io.sapl.node.http.pdp.AbstractBypassServlet.ERROR_REQUEST_BODY_TOO_LARGE;
import static io.sapl.node.http.pdp.MultiDecideAllOnceServlet.ERROR_MALFORMED_MULTI_SUBSCRIPTION;
import static io.sapl.node.http.pdp.TooLargeInputStream.oversizedRequest;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthHandler.HttpAuthResult;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("MultiDecideAllOnceServlet")
class MultiDecideAllOnceServletTests {

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @Mock
    private HttpAuthHandler authHandler;

    private final JsonMapper mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    @Test
    @DisplayName("a chunked over-limit body is rejected with a problem detail of 413 and the PDP is never consulted")
    void whenBodyExceedsLimitThenContentTooLargeAndPdpNotCalled() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        val response = new MockHttpServletResponse();

        new MultiDecideAllOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(oversizedRequest(),
                response);

        assertProblemDetail(response, HttpStatus.CONTENT_TOO_LARGE, ERROR_REQUEST_BODY_TOO_LARGE);
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a JSON literal null body is rejected with a problem detail of 400 and the PDP is never consulted")
    void whenSubscriptionBodyIsJsonNullThenBadRequestAndPdpNotCalled() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        val request = new MockHttpServletRequest();
        request.setContent("null".getBytes(UTF_8));
        val response = new MockHttpServletResponse();

        new MultiDecideAllOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(request, response);

        assertProblemDetail(response, HttpStatus.BAD_REQUEST, ERROR_MALFORMED_MULTI_SUBSCRIPTION);
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a multi-subscription above the configured entry limit is rejected with a problem detail of 400 and the PDP is never consulted")
    void whenMultiSubscriptionCountExceedsLimitThenBadRequestAndPdpNotCalled() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        val body    = """
                {
                  "sub1": { "subject": "alice", "action": "read", "resource": "doc1" },
                  "sub2": { "subject": "bob", "action": "write", "resource": "doc2" }
                }
                """.getBytes(UTF_8);
        val request = new MockHttpServletRequest();
        request.setContent(body);
        val response = new MockHttpServletResponse();

        new MultiDecideAllOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS, 1).handlePost(request, response);

        assertProblemDetail(response, HttpStatus.BAD_REQUEST,
                exceededMessage(mapper.readValue(body, MultiAuthorizationSubscription.class), 1));
        verifyNoInteractions(pdp);
    }

    @Test
    @DisplayName("a PDP runtime failure does not leak a 500 but fails closed to a 200 INDETERMINATE body")
    void whenPdpEvaluationThrowsThenOkWithIndeterminateBody() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        when(pdp.decideAll(any(), any())).thenThrow(new IllegalStateException("evaluation exploded"));
        val request = new MockHttpServletRequest();
        request.setContent("{}".getBytes(UTF_8));
        val response = new MockHttpServletResponse();

        new MultiDecideAllOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(request, response);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        val decision = mapper.readValue(response.getContentAsByteArray(), MultiAuthorizationDecision.class);
        assertThat(decision.getDecisionType("")).isEqualTo(Decision.INDETERMINATE);
    }
}
