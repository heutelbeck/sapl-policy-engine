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

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITH_KEY;
import static io.sapl.node.SubscriptionSecretsFixtures.SECRETS;
import static io.sapl.node.SubscriptionSecretsFixtures.TOKEN;
import static io.sapl.node.SubscriptionSecretsFixtures.sealedSecrets;
import static io.sapl.node.SubscriptionSecretsFixtures.subscriptionWith;
import static io.sapl.node.http.ProblemDetailAssertions.problemDetailOf;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthHandler.HttpAuthResult;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("Secrets of subscriptions over the HTTP API of the PDP")
class SubscriptionSecretsOverHttpTests {

    private static final String PDP_ID = "default";

    private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @Mock
    private HttpAuthHandler authHandler;

    @Mock
    private ExecutorService pumpExecutor;

    @Mock
    private ScheduledExecutorService keepAliveScheduler;

    @Mock
    private SseConnectionRegistry connectionRegistry;

    private record Route(AbstractBypassServlet servlet, boolean multi) {}

    private Route route(String name) {
        val keepAlive = Duration.ofSeconds(15);
        return switch (name) {
        case "decide-once"           ->
            new Route(new DecideOnceServlet(pdp, authHandler, MAPPER, NODE_WITH_KEY), false);
        case "multi-decide-all-once" ->
            new Route(new MultiDecideAllOnceServlet(pdp, authHandler, MAPPER, NODE_WITH_KEY), true);
        case "decide"                -> new Route(new DecideStreamServlet(pdp, authHandler, MAPPER, NODE_WITH_KEY,
                keepAlive, keepAliveScheduler, pumpExecutor, connectionRegistry), false);
        case "multi-decide"          -> new Route(new MultiDecideServlet(pdp, authHandler, MAPPER, NODE_WITH_KEY,
                keepAlive, keepAliveScheduler, pumpExecutor, connectionRegistry), true);
        default                      -> new Route(new MultiDecideAllServlet(pdp, authHandler, MAPPER, NODE_WITH_KEY,
                keepAlive, keepAliveScheduler, pumpExecutor, connectionRegistry), true);
        };
    }

    private static String body(ObjectValue secrets, boolean multi) {
        val subscription = """
                {"subject":"alice","action":"read","resource":"forecast","secrets":%s}"""
                .formatted(ValueJsonMarshaller.toJsonString(secrets));
        return multi ? "{\"forecast\":" + subscription + "}" : subscription;
    }

    private MockHttpServletResponse post(Route route, String body) throws Exception {
        when(authHandler.authenticate(any())).thenReturn(new HttpAuthResult(PDP_ID, null));
        val request = new MockHttpServletRequest();
        request.setAsyncSupported(true);
        request.setContent(body.getBytes(UTF_8));
        val response = new MockHttpServletResponse();
        route.servlet().handlePost(request, response);
        return response;
    }

    static Stream<String> routes() {
        return Stream.of("decide-once", "multi-decide-all-once", "decide", "multi-decide", "multi-decide-all");
    }

    @MethodSource("routes")
    @ParameterizedTest(name = "{0}")
    @DisplayName("secrets in clear text are refused with a problem detail of 400 that does not repeat them, before the PDP sees the subscription")
    void whenSecretsAreInClearTextThenTheSubscriptionIsRefused(String name) throws Exception {
        val route = route(name);

        val response = post(route, body(SECRETS, route.multi()));

        assertThat(problemDetailOf(response, HttpStatus.BAD_REQUEST).path("detail").asString()).isNotBlank()
                .doesNotContain(TOKEN);
        verifyNoInteractions(pdp, pumpExecutor, connectionRegistry);
    }

    @Test
    @DisplayName("decide-once hands the PDP the subscription with its secrets unsealed")
    void whenSecretsAreSealedThenDecideOnceDecidesOnTheUnsealedSecrets() throws Exception {
        when(pdp.decideOnce(any(), any())).thenReturn(AuthorizationDecision.PERMIT);

        val response = post(route("decide-once"), body(sealedSecrets(), false));

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        verify(pdp).decideOnce(subscriptionWith(SECRETS), PDP_ID);
    }

    @Test
    @DisplayName("multi-decide-all-once hands the PDP the subscriptions with their secrets unsealed")
    void whenSecretsAreSealedThenMultiDecideAllOnceDecidesOnTheUnsealedSecrets() throws Exception {
        when(pdp.decideAll(any(), any())).thenThrow(new IllegalStateException("No decision needed by this test."));

        post(route("multi-decide-all-once"), body(sealedSecrets(), true));

        verify(pdp).decideAll(
                new MultiAuthorizationSubscription().addSubscription("forecast", subscriptionWith(SECRETS)), PDP_ID);
    }

    static Stream<String> streamingRoutes() {
        return Stream.of("decide", "multi-decide", "multi-decide-all");
    }

    @SuppressWarnings("unchecked")
    @ParameterizedTest(name = "{0}")
    @MethodSource("streamingRoutes")
    @DisplayName("the streaming routes open the stream on the subscription with its secrets unsealed")
    void whenSecretsAreSealedThenTheStreamingRoutesUnsealThem(String name) throws Exception {
        val route    = route(name);
        val servlet  = (SseStreamServlet<Object, ?>) route.servlet();
        val sealed   = route.multi()
                ? new MultiAuthorizationSubscription().addSubscription("forecast", subscriptionWith(sealedSecrets()))
                : subscriptionWith(sealedSecrets());
        val expected = route.multi()
                ? new MultiAuthorizationSubscription().addSubscription("forecast", subscriptionWith(SECRETS))
                : subscriptionWith(SECRETS);

        assertThat(servlet.unsealSecrets(sealed)).isEqualTo(expected);
    }
}
