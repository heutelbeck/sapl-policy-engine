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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.node.http.StrictJsonConfiguration;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import io.sapl.spring.pdp.embedded.PdpObjectMapperAutoConfiguration;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.params.provider.Arguments.arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("OpenID Authorization API controller")
@WebMvcTest(controllers = OpenIdAuthorizationApiController.class)
@ContextConfiguration(classes = { OpenIdAuthorizationApiController.class, OpenIdAuthorizationApiExceptionHandler.class,
        PdpObjectMapperAutoConfiguration.class, StrictJsonConfiguration.class })
class OpenIdAuthorizationApiControllerTests {

    private static final String EVALUATION_PATH = "/access/v1/evaluation";

    private static final String VALID_REQUEST_BODY = """
            {
              "subject":  { "type": "user", "id": "alice@acme.com" },
              "action":   { "name": "can_read" },
              "resource": { "type": "book", "id": "42" }
            }
            """;

    @MockitoBean
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @MockitoBean
    private BlockingTenantResolver tenantResolver;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(tenantResolver.resolve()).thenReturn(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID);
    }

    @Nested
    @DisplayName("decision verb mapping")
    class VerbMapping {

        @Test
        @DisplayName("PERMIT answers decision true with the SAPL marker")
        void permitReturnsDecisionTrueWithSaplMarker() throws Exception {
            stubPdp(AuthorizationDecision.PERMIT);
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(true))
                    .andExpect(jsonPath("$.context.sapl.decision").value("PERMIT"));
        }

        @Test
        @DisplayName("DENY answers decision false with a user reason and the SAPL marker")
        void denyReturnsDecisionFalseWithReasonUserAndSaplMarker() throws Exception {
            stubPdp(AuthorizationDecision.DENY);
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_user.en-403").exists())
                    .andExpect(jsonPath("$.context.sapl.decision").value("DENY"));
        }

        @Test
        @DisplayName("NOT_APPLICABLE answers decision false with a user reason and the SAPL marker")
        void notApplicableReturnsDecisionFalseWithReasonUserAndSaplMarker() throws Exception {
            stubPdp(AuthorizationDecision.NOT_APPLICABLE);
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_user.en-403").exists())
                    .andExpect(jsonPath("$.context.sapl.decision").value("NOT_APPLICABLE"));
        }

        @Test
        @DisplayName("INDETERMINATE answers decision false with an admin reason")
        void indeterminateReturnsDecisionFalseWithReasonAdmin() throws Exception {
            stubPdp(AuthorizationDecision.INDETERMINATE);
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_admin.en").exists());
        }

        @Test
        @DisplayName("SUSPEND answers decision false with a user reason and the SAPL marker")
        void suspendReturnsDecisionFalseWithReasonUserAndSaplMarker() throws Exception {
            stubPdp(AuthorizationDecision.SUSPEND);
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_user.en-403").exists())
                    .andExpect(jsonPath("$.context.sapl.decision").value("SUSPEND"));
        }
    }

    @Nested
    @DisplayName("SAPL extensions in response context")
    class SaplExtensions {

        @Test
        @DisplayName("PERMIT with obligations answers false and carries the obligations in the context")
        void permitWithObligationsMapsToFalseAndCarriesObligationsInContext() throws Exception {
            stubPdp(new AuthorizationDecision(Decision.PERMIT, Value.ofArray(Value.of("notify-admin")),
                    Value.EMPTY_ARRAY, Value.UNDEFINED));
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_admin.en").exists())
                    .andExpect(jsonPath("$.context.sapl.decision").value("PERMIT"))
                    .andExpect(jsonPath("$.context.sapl.obligations").exists());
        }

        @Test
        @DisplayName("PERMIT with a resource transformation answers false and carries the resource in the context")
        void permitWithResourceTransformationMapsToFalseAndCarriesResourceInContext() throws Exception {
            stubPdp(new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY,
                    Value.of("redacted")));
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_admin.en").exists())
                    .andExpect(jsonPath("$.context.sapl.decision").value("PERMIT"))
                    .andExpect(jsonPath("$.context.sapl.resource").exists());
        }
    }

    @Nested
    @DisplayName("X-Request-ID echo")
    class RequestIdEcho {

        @Test
        @DisplayName("the X-Request-ID header is echoed in the response")
        void requestIdHeaderEchoedInResponse() throws Exception {
            stubPdp(AuthorizationDecision.PERMIT);
            mockMvc.perform(post(EVALUATION_PATH).contentType(MediaType.APPLICATION_JSON)
                    .header("X-Request-ID", "trace-abc-123").content(VALID_REQUEST_BODY)).andExpect(status().isOk())
                    .andExpect(header().string("X-Request-ID", "trace-abc-123"));
        }

        @Test
        @DisplayName("without an X-Request-ID header no header is echoed")
        void noRequestIdHeaderMeansNoEchoHeader() throws Exception {
            stubPdp(AuthorizationDecision.PERMIT);
            postValidRequest().andExpect(status().isOk()).andExpect(header().doesNotExist("X-Request-ID"));
        }
    }

    @Nested
    @DisplayName("free-form attributes")
    class FreeFormAttributes {

        private static final String REQUEST_WITH_ATTRIBUTES = """
                {
                  "subject":  { "type": "user", "id": "alice@acme.com", "properties": %s },
                  "action":   { "name": "can_read", "properties": %s },
                  "resource": { "type": "book", "id": "42", "properties": %s },
                  "context":  %s
                }
                """;

        private static final String NO_ATTRIBUTES = "{}";

        @Test
        @DisplayName("numbers reach the PDP exactly as written")
        void whenAttributesHoldNumbersThenSubscriptionHoldsThemExactly() throws Exception {
            stubPdp(AuthorizationDecision.PERMIT);
            val attributes = """
                    { "balance": 12345678901234567890.5, "rate": 2.50, "limits": [0.1234567890123456789012345678901234567890],
                      "account": { "number": 123456789012345678901234567890 }, "flag": true, "note": null }""";
            val expected   = Value.ofJson(attributes);
            val subject    = ObjectValue.builder().put("type", Value.of("user")).put("id", Value.of("alice@acme.com"))
                    .put("properties", expected).build();
            val action     = ObjectValue.builder().put("name", Value.of("can_read")).put("properties", expected)
                    .build();
            val resource   = ObjectValue.builder().put("type", Value.of("book")).put("id", Value.of("42"))
                    .put("properties", expected).build();

            postBody(REQUEST_WITH_ATTRIBUTES.formatted(attributes, attributes, attributes, attributes))
                    .andExpect(status().isOk());

            val subscription = ArgumentCaptor.forClass(AuthorizationSubscription.class);
            verify(pdp).decideOnce(subscription.capture(), eq(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID));
            assertThat(subscription.getValue())
                    .extracting(AuthorizationSubscription::subject, AuthorizationSubscription::action,
                            AuthorizationSubscription::resource, AuthorizationSubscription::environment)
                    .containsExactly(subject, action, resource, expected);
            assertThat(numbersOf(subscription.getValue().environment())).containsExactly(
                    new BigDecimal("12345678901234567890.5"), new BigDecimal("2.50"),
                    new BigDecimal("0.1234567890123456789012345678901234567890"),
                    new BigDecimal("123456789012345678901234567890"));
        }

        private static List<BigDecimal> numbersOf(Value value) {
            return switch (value) {
            case NumberValue(var number) -> List.of(number);
            case ArrayValue array        -> array.stream().flatMap(item -> numbersOf(item).stream()).toList();
            case ObjectValue object      -> object.values().stream().flatMap(item -> numbersOf(item).stream()).toList();
            default                      -> List.of();
            };
        }

        @ParameterizedTest(name = "{0} in {1}")
        @MethodSource
        @DisplayName("an attribute the value model does not admit is a bad request and the PDP is never consulted")
        void whenAttributeIsNotAdmittedThenBadRequest(String description, String place, String body) throws Exception {
            stubPdp(AuthorizationDecision.PERMIT);

            postBody(body).andExpect(status().isBadRequest());

            verifyNoInteractions(pdp);
        }

        static Stream<Arguments> whenAttributeIsNotAdmittedThenBadRequest() {
            val inadmissible = Map.of("a number with too many decimal places", "{ \"n\": [1E-1001] }",
                    "a number that is too large", "{ \"n\": { \"m\": 1E2000 } }", "a text with an unpaired surrogate",
                    "{ \"n\": \"\\uD83D\" }");
            return inadmissible.entrySet().stream()
                    .flatMap(entry -> Stream.of(
                            arguments(entry.getKey(), "subject properties",
                                    REQUEST_WITH_ATTRIBUTES.formatted(entry.getValue(), NO_ATTRIBUTES, NO_ATTRIBUTES,
                                            NO_ATTRIBUTES)),
                            arguments(entry.getKey(), "action properties",
                                    REQUEST_WITH_ATTRIBUTES.formatted(NO_ATTRIBUTES, entry.getValue(), NO_ATTRIBUTES,
                                            NO_ATTRIBUTES)),
                            arguments(entry.getKey(), "resource properties",
                                    REQUEST_WITH_ATTRIBUTES.formatted(NO_ATTRIBUTES, NO_ATTRIBUTES, entry.getValue(),
                                            NO_ATTRIBUTES)),
                            arguments(entry.getKey(), "context", REQUEST_WITH_ATTRIBUTES.formatted(NO_ATTRIBUTES,
                                    NO_ATTRIBUTES, NO_ATTRIBUTES, entry.getValue()))));
        }

        @Test
        @DisplayName("numbers of obligations, advice and resource are answered exactly as the PDP holds them")
        void whenDecisionHoldsNumbersThenResponseHoldsThemExactly() throws Exception {
            val numbers = "[12345678901234567890.5,2.50,123456789012345678901234567890]";
            stubPdp(new AuthorizationDecision(Decision.PERMIT, (ArrayValue) Value.ofJson(numbers),
                    (ArrayValue) Value.ofJson(numbers), Value.ofJson(numbers)));

            val answer = postValidRequest().andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            assertThat(answer).contains("\"obligations\":" + numbers, "\"advice\":" + numbers,
                    "\"resource\":" + numbers);
        }
    }

    @Nested
    @DisplayName("validation 400s")
    class Validation {

        @MethodSource("invalidBodies")
        @ParameterizedTest(name = "{0}")
        @DisplayName("an invalid body is a bad request")
        void invalidBodyReturnsBadRequest(String description, String body) throws Exception {
            postBody(body).andExpect(status().isBadRequest());
        }

        static Stream<Arguments> invalidBodies() {
            return Stream.of(arguments("missing subject", """
                    { "action": { "name": "can_read" }, "resource": { "type": "book", "id": "42" } }
                    """), arguments("missing action name", """
                    { "subject": { "type": "user", "id": "alice" },
                      "action":   { },
                      "resource": { "type": "book", "id": "42" } }
                    """), arguments("missing resource id", """
                    { "subject":  { "type": "user", "id": "alice" },
                      "action":   { "name": "can_read" },
                      "resource": { "type": "book" } }
                    """), arguments("a member twice", """
                    { "subject":  { "type": "user", "id": "alice" },
                      "subject":  { "type": "user", "id": "mallory" },
                      "action":   { "name": "can_read" },
                      "resource": { "type": "book", "id": "42" } }
                    """), arguments("malformed JSON", "not json at all"));
        }
    }

    @Nested
    @DisplayName("error handling")
    class ErrorHandling {

        @Test
        @DisplayName("a PDP error answers as INDETERMINATE")
        void pdpErrorReturnsIndeterminate() throws Exception {
            when(pdp.decideOnce(any(AuthorizationSubscription.class), eq(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)))
                    .thenThrow(new RuntimeException("boom"));
            postValidRequest().andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(false))
                    .andExpect(jsonPath("$.context.reason_admin.en").exists());
        }
    }

    private void stubPdp(AuthorizationDecision decision) {
        when(pdp.decideOnce(any(AuthorizationSubscription.class), eq(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)))
                .thenReturn(decision);
    }

    private ResultActions postValidRequest() throws Exception {
        return postBody(VALID_REQUEST_BODY);
    }

    private ResultActions postBody(String body) throws Exception {
        return mockMvc.perform(post(EVALUATION_PATH).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON).content(body));
    }
}
