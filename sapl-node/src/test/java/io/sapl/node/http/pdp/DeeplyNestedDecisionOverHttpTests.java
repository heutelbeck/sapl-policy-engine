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
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthHandler.HttpAuthResult;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * A decision can hold a value that a PIP or a function library inside the JVM
 * nested more deeply than any wire format takes. The HTTP endpoints of SAPL
 * Node must still answer the subscriber with a decision.
 */
@DisplayName("Deeply nested decisions over HTTP")
@ExtendWith(MockitoExtension.class)
class DeeplyNestedDecisionOverHttpTests {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final byte[] SUBSCRIPTION = """
            {"subject":"alice","action":"read","resource":"document"}
            """.getBytes(UTF_8);

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @Mock
    private HttpAuthHandler authHandler;

    @Mock
    private HttpServletRequest request;

    @Mock
    private AsyncContext asyncContext;

    @Mock
    private HttpServletResponse streamResponse;

    @Mock
    private SseConnectionRegistry connectionRegistry;

    private final JsonMapper mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    private static AuthorizationDecision permitWithObligationDeeperThanTheWireFormats() {
        Value value = Value.of(1);
        for (int level = 0; level <= ValueJsonMarshaller.MAX_DEPTH; level++) {
            value = ObjectValue.builder().put("k", value).build();
        }
        return new AuthorizationDecision(Decision.PERMIT, new ArrayValue(List.of(value)), Value.EMPTY_ARRAY,
                Value.UNDEFINED);
    }

    @Test
    @DisplayName("a streamed decision that cannot be written is sent as INDETERMINATE and the stream goes on")
    void whenAStreamedDecisionCannotBeWrittenThenTheSubscriberGetsIndeterminateAndLaterDecisions() throws Exception {
        val frames    = new StringWriter();
        val scheduler = Executors.newSingleThreadScheduledExecutor();
        val pump      = Executors.newVirtualThreadPerTaskExecutor();
        val decisions = new LatestSlotStream<AuthorizationDecision>();
        try (decisions) {
            lenient().when(streamResponse.getWriter()).thenReturn(new PrintWriter(frames, true));
            lenient().when(asyncContext.getResponse()).thenReturn(streamResponse);
            when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
            when(request.getInputStream())
                    .thenReturn(new DelegatingServletInputStream(new ByteArrayInputStream(SUBSCRIPTION)));
            when(request.startAsync()).thenReturn(asyncContext);
            when(pdp.decide(any(AuthorizationSubscription.class), any())).thenReturn(decisions);
            decisions.put(AuthorizationDecision.PERMIT);

            new DecideStreamServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS, Duration.ofSeconds(30), scheduler,
                    pump, connectionRegistry).handlePost(request, streamResponse);
            verify(streamResponse, timeout(TIMEOUT.toMillis())).getWriter();
            decisions.put(permitWithObligationDeeperThanTheWireFormats());
            await().atMost(TIMEOUT).until(() -> frames.toString().contains("INDETERMINATE"));
            decisions.put(AuthorizationDecision.DENY);
            await().atMost(TIMEOUT).until(() -> frames.toString().contains("DENY"));
            decisions.complete();
            verify(asyncContext, timeout(TIMEOUT.toMillis())).complete();

            assertThat(frames.toString()).as("frames written to the subscriber").containsSubsequence("PERMIT",
                    "INDETERMINATE", "DENY");
        } finally {
            scheduler.shutdownNow();
            pump.shutdownNow();
        }
    }

    @Test
    @DisplayName("a one-shot decision that cannot be written is answered with INDETERMINATE")
    void whenAOneShotDecisionCannotBeWrittenThenIndeterminate() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        when(pdp.decideOnce(any(), any())).thenReturn(permitWithObligationDeeperThanTheWireFormats());
        val oneShotRequest = new MockHttpServletRequest();
        oneShotRequest.setContent(SUBSCRIPTION);
        val response = new MockHttpServletResponse();

        new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS).handlePost(oneShotRequest, response);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
            assertThat(actual.getContentAsString()).contains("INDETERMINATE");
        });
    }

    @Test
    @DisplayName("a stack overflow while the PDP decides once is answered with INDETERMINATE, not passed to the container")
    void whenTheOneShotDecisionOverflowsTheStackThenIndeterminate() throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult("default", null));
        when(pdp.decideOnce(any(), any())).thenThrow(new StackOverflowError());
        val oneShotRequest = new MockHttpServletRequest();
        oneShotRequest.setContent(SUBSCRIPTION);
        val response = new MockHttpServletResponse();

        val thrown = catchThrowable(() -> new DecideOnceServlet(pdp, authHandler, mapper, NODE_WITHOUT_KEYS)
                .handlePost(oneShotRequest, response));

        assertThat(thrown).isNull();
        assertThat(response.getContentAsString()).contains("INDETERMINATE");
    }
}
