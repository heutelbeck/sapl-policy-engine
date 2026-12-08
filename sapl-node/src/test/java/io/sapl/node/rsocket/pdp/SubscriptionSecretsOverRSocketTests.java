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
package io.sapl.node.rsocket.pdp;

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITH_KEY;
import static io.sapl.node.SubscriptionSecretsFixtures.SECRETS;
import static io.sapl.node.SubscriptionSecretsFixtures.TOKEN;
import static io.sapl.node.SubscriptionSecretsFixtures.sealedSecrets;
import static io.sapl.node.SubscriptionSecretsFixtures.subscriptionWith;
import static io.sapl.node.rsocket.pdp.SetupPayloads.protobufSetup;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.reactivestreams.Publisher;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.exceptions.RejectedException;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
@DisplayName("Secrets of subscriptions over the RSocket API of the PDP")
class SubscriptionSecretsOverRSocketTests {

    private static final String   PDP_ID  = "default";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;
    @Mock
    private ReactivePolicyDecisionPoint             pdp;
    @Mock
    private RSocket                                 sendingSocket;
    private RSocket                                 node;

    @BeforeEach
    void connect() {
        node = new RSocketPdpAcceptor(blockingPdp, pdp, NODE_WITH_KEY).accept(protobufSetup(), sendingSocket)
                .block(TIMEOUT);
    }

    private static boolean isMulti(String route) {
        return route.startsWith("multi");
    }

    private static Payload payload(String route, ObjectValue secrets) throws IOException {
        val subscription = subscriptionWith(secrets);
        val data         = isMulti(route)
                ? SaplProtobufCodec.writeMultiAuthorizationSubscription(
                        new MultiAuthorizationSubscription().addSubscription("forecast", subscription))
                : SaplProtobufCodec.writeAuthorizationSubscription(subscription);
        return DefaultPayload.create(data, route.getBytes(StandardCharsets.UTF_8));
    }

    private Publisher<Payload> request(String route, ObjectValue secrets) throws IOException {
        val payload = payload(route, secrets);
        return route.endsWith("once") ? node.requestResponse(payload) : node.requestStream(payload);
    }

    static Stream<String> routes() {
        return Stream.of("decide-once", "multi-decide-all-once", "decide", "multi-decide", "multi-decide-all");
    }

    @MethodSource("routes")
    @ParameterizedTest(name = "{0}")
    @DisplayName("secrets in clear text are refused as a rejected request, not an invalid one that a client takes for a refusal of its format")
    void whenSecretsAreInClearTextThenTheRequestIsRejected(String route) throws Exception {
        val response = request(route, SECRETS);

        StepVerifier.create(response)
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(RejectedException.class)
                        .satisfies(invalid -> assertThat(invalid.getMessage()).isNotBlank().doesNotContain(TOKEN)))
                .verify(TIMEOUT);
        verifyNoInteractions(blockingPdp, pdp);
    }

    @Test
    @DisplayName("decide-once hands the PDP the subscription with its secrets unsealed")
    void whenSecretsAreSealedThenDecideOnceDecidesOnTheUnsealedSecrets() throws Exception {
        when(blockingPdp.decideOnce(any(), any())).thenReturn(AuthorizationDecision.PERMIT);

        val answers = request("decide-once", sealedSecrets());
        StepVerifier.create(answers).expectNextCount(1).expectComplete().verify(TIMEOUT);

        verify(blockingPdp).decideOnce(subscriptionWith(SECRETS), PDP_ID);
    }

    @Test
    @DisplayName("decide hands the PDP the subscription with its secrets unsealed")
    void whenSecretsAreSealedThenDecideDecidesOnTheUnsealedSecrets() throws Exception {
        when(pdp.decide(subscriptionWith(SECRETS), PDP_ID)).thenReturn(Flux.just(AuthorizationDecision.PERMIT));

        val answers = request("decide", sealedSecrets());
        StepVerifier.create(answers).expectNextCount(1).expectComplete().verify(TIMEOUT);
    }

    @Test
    @DisplayName("multi-decide-all hands the PDP the subscriptions with their secrets unsealed")
    void whenSecretsAreSealedThenMultiDecideAllDecidesOnTheUnsealedSecrets() throws Exception {
        val unsealed = new MultiAuthorizationSubscription().addSubscription("forecast", subscriptionWith(SECRETS));
        when(pdp.decideAll(unsealed, PDP_ID)).thenReturn(Flux.empty());

        val answers = request("multi-decide-all", sealedSecrets());
        StepVerifier.create(answers).expectComplete().verify(TIMEOUT);

        verify(pdp).decideAll(unsealed, PDP_ID);
    }
}
