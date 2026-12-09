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
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.lenient;

import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint;
import io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint.Builder;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@Timeout(30)
@ExtendWith(MockitoExtension.class)
@DisplayName("RSocket client and node agree on the payload format")
class RSocketWireFormatInteroperabilityTests {

    private static final String   HOST                    = "127.0.0.1";
    private static final int      ANY_PORT                = 0;
    private static final int      MAX_INBOUND_PAYLOAD     = RSocketPdpServerLifecycle.PROTOCOL_PAYLOAD_CEILING;
    private static final int      MAX_MULTI_SUBSCRIPTIONS = 256;
    private static final Duration PATIENCE                = Duration.ofSeconds(10);

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("alice", "read", "doc");

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;

    @Mock
    private ReactivePolicyDecisionPoint pdp;

    private RSocketPdpServerLifecycle        node;
    private CloseableChannel                 protobufOnlyNode;
    private RSocketRemotePolicyDecisionPoint client;

    @AfterEach
    void stopClientAndNode() {
        if (client != null) {
            client.dispose();
        }
        if (node != null) {
            node.stop();
        }
        if (protobufOnlyNode != null) {
            protobufOnlyNode.dispose();
        }
    }

    static Stream<Arguments> clientFormats() {
        return Stream.of(arguments("the SAPL binary format", UnaryOperator.<Builder>identity()),
                arguments("protobuf", (UnaryOperator<Builder>) Builder::protobufFormat));
    }

    @MethodSource("clientFormats")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a client gets the decisions of the node on one-shot and stream routes")
    void whenClientConnectsToTheNodeThenItGetsTheDecisionsOfTheNode(String format, UnaryOperator<Builder> configure) {
        stubDecisions();
        node = new RSocketPdpServerLifecycle(true, HOST, ANY_PORT, null, MAX_INBOUND_PAYLOAD, MAX_MULTI_SUBSCRIPTIONS,
                blockingPdp, pdp, NODE_WITHOUT_KEYS, null, null, null);
        node.start();
        client = configure.apply(clientBuilder(node.boundPort())).build();

        val decisions = client.decideOnce(SUBSCRIPTION).concatWith(client.decide(SUBSCRIPTION).take(2));
        StepVerifier.create(decisions)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.PERMIT, AuthorizationDecision.DENY)
                .expectComplete().verify(PATIENCE);
    }

    @Test
    @DisplayName("a client gets the decisions of a node that reads protobuf only after falling back to protobuf")
    void whenTheNodeReadsProtobufOnlyThenTheClientFallsBackAndGetsItsDecisions() {
        stubDecisions();
        val setups   = new CopyOnWriteArrayList<String>();
        val acceptor = new RSocketPdpAcceptor(blockingPdp, pdp, NODE_WITHOUT_KEYS);
        protobufOnlyNode = RSocketServer.create((setup, sendingSocket) -> {
                             setups.add(setup.dataMimeType());
                             return acceptor.accept(protobufSetup(), sendingSocket);
                         }).bindNow(TcpServerTransport.create(HOST, ANY_PORT));
        client           = clientBuilder(protobufOnlyNode.address().getPort()).build();

        val decisions = client.decideOnce(SUBSCRIPTION).concatWith(client.decide(SUBSCRIPTION).take(2));
        StepVerifier.create(decisions)
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.PERMIT, AuthorizationDecision.DENY)
                .expectComplete().verify(PATIENCE);
        assertThat(setups).containsExactly(SaplBinaryCodec.MIME_TYPE, WireFormat.PROTOBUF_MIME_TYPE);
    }

    private void stubDecisions() {
        lenient().when(blockingPdp.decideOnce(SUBSCRIPTION, StreamingPolicyDecisionPoint.DEFAULT_PDP_ID))
                .thenReturn(AuthorizationDecision.DENY);
        lenient().when(pdp.decide(SUBSCRIPTION, StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)).thenReturn(
                Flux.just(AuthorizationDecision.PERMIT, AuthorizationDecision.DENY).concatWith(Flux.never()));
    }

    private Builder clientBuilder(int port) {
        return RSocketRemotePolicyDecisionPoint.builder().host(HOST).port(port).allowInsecureTransport();
    }
}
