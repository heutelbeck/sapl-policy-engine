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
package io.sapl.pdp.remote;

import static io.sapl.pdp.remote.UnsendableSubscriptions.multiSubscription;
import static io.sapl.pdp.remote.UnsendableSubscriptions.subscription;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * A subscription the binary format cannot carry can never be sent, however
 * often the client tries. Its stream says so once and ends, instead of
 * trying again without end.
 */
@Timeout(30)
@DisplayName("RSocket remote PDP with a subscription the binary format cannot carry")
class RSocketRemotePolicyDecisionPointUnsendableSubscriptionTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final AtomicInteger requests = new AtomicInteger();

    private CloseableChannel                 node;
    private RSocketRemotePolicyDecisionPoint pdp;

    @BeforeEach
    void startNodeAndClient() {
        node = RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
                 @Override
                 public Flux<Payload> requestStream(Payload request) {
                     request.release();
                     requests.incrementAndGet();
                     return Flux.never();
                 }
             })).bindNow(TcpServerTransport.create("localhost", 0));
        pdp  = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(node.address().getPort())
                .binaryFormat().allowInsecureTransport().build();
    }

    @AfterEach
    void stopClientAndNode() {
        pdp.dispose();
        node.dispose();
    }

    @Test
    @DisplayName("the stream of a subscription decides INDETERMINATE once and ends, and nothing is sent")
    void whenSubscriptionCannotBeSentThenItsStreamEndsIndeterminate() {
        StepVerifier.create(pdp.decide(subscription())).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                .verify(PATIENCE);
        assertThat(requests).hasValue(0);
    }

    @Test
    @DisplayName("the stream of single decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfSingleDecisionsEndsIndeterminate() {
        StepVerifier.create(pdp.decide(multiSubscription())).expectNext(IdentifiableAuthorizationDecision.INDETERMINATE)
                .expectComplete().verify(PATIENCE);
        assertThat(requests).hasValue(0);
    }

    @Test
    @DisplayName("the stream of all decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfAllDecisionsEndsIndeterminate() {
        StepVerifier.create(pdp.decideAll(multiSubscription())).assertNext(
                decisions -> assertThat(decisions).containsExactly(IdentifiableAuthorizationDecision.INDETERMINATE))
                .expectComplete().verify(PATIENCE);
        assertThat(requests).hasValue(0);
    }
}
