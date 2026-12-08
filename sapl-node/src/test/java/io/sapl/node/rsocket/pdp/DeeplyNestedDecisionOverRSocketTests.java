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

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITHOUT_KEYS;
import static io.sapl.node.rsocket.pdp.SetupPayloads.protobufSetup;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * A decision can hold a value that a PIP or a function library inside the JVM
 * nested more deeply than any wire format takes, and deciding can overflow the
 * stack. The RSocket endpoints of SAPL Node must still answer the requester
 * with a decision.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Deeply nested decisions over RSocket")
class DeeplyNestedDecisionOverRSocketTests {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;
    @Mock
    private ReactivePolicyDecisionPoint             pdp;
    @Mock
    private RSocket                                 sendingSocket;
    private RSocket                                 node;

    private Thread.@Nullable UncaughtExceptionHandler previousHandler;

    @BeforeEach
    void keepUncaughtErrorsOutOfTheOutput() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {});
    }

    @AfterEach
    void restoreUncaughtHandler() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler);
    }

    @BeforeEach
    void connect() {
        node = new RSocketPdpAcceptor(blockingPdp, pdp, NODE_WITHOUT_KEYS).accept(protobufSetup(), sendingSocket)
                .block(TIMEOUT);
    }

    private static Payload request(String route) throws IOException {
        val subscription = AuthorizationSubscription.of("alice", "read", "document");
        return DefaultPayload.create(SaplProtobufCodec.writeAuthorizationSubscription(subscription),
                route.getBytes(StandardCharsets.UTF_8));
    }

    private static Decision decisionOf(Payload payload) {
        val data  = payload.getData();
        val bytes = new byte[data.remaining()];
        data.get(bytes);
        try {
            return SaplProtobufCodec.readAuthorizationDecision(bytes).decision();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static AuthorizationDecision permitWithObligationDeeperThanTheWireFormats() {
        Value value = Value.of(1);
        for (int level = 0; level <= ValueJsonMarshaller.MAX_DEPTH; level++) {
            value = ObjectValue.builder().put("k", value).build();
        }
        return new AuthorizationDecision(Decision.PERMIT, new ArrayValue(List.of(value)), Value.EMPTY_ARRAY,
                Value.UNDEFINED);
    }

    @Test
    @DisplayName("a streamed decision that cannot be written is sent as INDETERMINATE")
    void whenAStreamedDecisionCannotBeWrittenThenIndeterminate() throws Exception {
        when(pdp.decide(any(AuthorizationSubscription.class), any()))
                .thenReturn(Flux.just(AuthorizationDecision.PERMIT, permitWithObligationDeeperThanTheWireFormats()));

        val answers = node.requestStream(request("decide")).map(DeeplyNestedDecisionOverRSocketTests::decisionOf);

        StepVerifier.create(answers).expectNext(Decision.PERMIT, Decision.INDETERMINATE).expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    @DisplayName("a stack overflow in the decision stream is sent as INDETERMINATE")
    void whenTheDecisionStreamFailsWithAStackOverflowThenIndeterminate() throws Exception {
        when(pdp.decide(any(AuthorizationSubscription.class), any()))
                .thenReturn(Flux.concat(Flux.just(AuthorizationDecision.PERMIT), Flux.error(new StackOverflowError())));

        val answers = node.requestStream(request("decide")).map(DeeplyNestedDecisionOverRSocketTests::decisionOf);

        StepVerifier.create(answers).expectNext(Decision.PERMIT, Decision.INDETERMINATE).expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    @DisplayName("a stack overflow while the PDP decides once is answered, not left without a response")
    void whenTheOneShotDecisionOverflowsTheStackThenTheRequesterIsAnswered() throws Exception {
        when(blockingPdp.decideOnce(any(), any())).thenThrow(new StackOverflowError());

        val answer = node.requestResponse(request("decide-once")).map(DeeplyNestedDecisionOverRSocketTests::decisionOf);

        StepVerifier.create(answer).expectNext(Decision.INDETERMINATE).expectComplete().verify(TIMEOUT);
    }
}
