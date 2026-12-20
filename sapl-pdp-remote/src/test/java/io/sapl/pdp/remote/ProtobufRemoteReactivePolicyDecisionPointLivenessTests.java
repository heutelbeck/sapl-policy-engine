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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Proves the direct-RSocket PDP client fails closed within a bounded time on a
 * live but application-silent server across every decision entry point (single
 * and multi, streaming and one-shot), and that disposing the client while a
 * connect is in flight does not leak the connection that arrives afterwards.
 */
@ExtendWith(MockitoExtension.class)
class ProtobufRemoteReactivePolicyDecisionPointLivenessTests {

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("subject", "action",
            "resource");

    private static final MultiAuthorizationSubscription MULTI_SUBSCRIPTION = new MultiAuthorizationSubscription()
            .addAuthorizationSubscription("id", JSON.stringNode("subject"), JSON.stringNode("action"),
                    JSON.stringNode("resource"));

    @Mock
    private RSocket rSocket;

    @Test
    @Timeout(10)
    @DisplayName("A live server that never sends the first multi-decide stream item times out to INDETERMINATE")
    void whenMultiDecideFirstItemNeverArrivesThenTimesOutToIndeterminate() {
        when(rSocket.requestStream(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            return Flux.never();
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 2, 200);

        StepVerifier.create(pdp.decide(MULTI_SUBSCRIPTION, "default").take(1))
                .expectNext(IdentifiableAuthorizationDecision.INDETERMINATE).verifyComplete();
    }

    @Test
    @Timeout(10)
    @DisplayName("A live server that never sends the first decide-all stream item times out to INDETERMINATE")
    void whenDecideAllFirstItemNeverArrivesThenTimesOutToIndeterminate() {
        when(rSocket.requestStream(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            return Flux.never();
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 2, 200);

        StepVerifier.create(pdp.decideAll(MULTI_SUBSCRIPTION, "default").take(1))
                .expectNext(MultiAuthorizationDecision.indeterminate()).verifyComplete();
    }

    @Test
    @Timeout(10)
    @DisplayName("A live server that never answers a one-shot decide-once request times out to INDETERMINATE")
    void whenDecideOnceResponseNeverArrivesThenTimesOutToIndeterminate() {
        when(rSocket.requestResponse(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            return Mono.never();
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 2, 200);

        StepVerifier.create(pdp.decideOnce(SUBSCRIPTION, "default")).expectNext(AuthorizationDecision.INDETERMINATE)
                .verifyComplete();
    }

    @Test
    @Timeout(10)
    @DisplayName("A live server that never answers a one-shot decide-all-once request times out to INDETERMINATE")
    void whenDecideAllOnceResponseNeverArrivesThenTimesOutToIndeterminate() {
        when(rSocket.requestResponse(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            return Mono.never();
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 2, 200);

        StepVerifier.create(pdp.decideAllOnce(MULTI_SUBSCRIPTION))
                .expectNext(MultiAuthorizationDecision.indeterminate()).verifyComplete();
    }

    @Test
    @Timeout(10)
    @DisplayName("A server that completes a one-shot decide-all-once with no decision fails closed to INDETERMINATE")
    void whenDecideAllOnceResponseIsEmptyThenFailsClosedToIndeterminate() {
        when(rSocket.requestResponse(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            return Mono.empty();
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 2, 200);

        StepVerifier.create(pdp.decideAllOnce(MULTI_SUBSCRIPTION))
                .expectNext(MultiAuthorizationDecision.indeterminate()).verifyComplete();
    }

    @Test
    @Timeout(10)
    @DisplayName("Disposing after a permit ends all active RSocket streams and cancels their requests")
    void whenDisposedAfterPermitThenAllStreamsEnd() throws IOException {
        val active = new AtomicInteger();
        val permit = DefaultPayload.create(SaplProtobufCodec.writeAuthorizationDecision(AuthorizationDecision.PERMIT));
        when(rSocket.requestStream(any(Payload.class))).thenAnswer(invocation -> {
            ((Payload) invocation.getArgument(0)).release();
            val pending = Flux.<Payload>never().doOnCancel(active::decrementAndGet);
            return active.getAndIncrement() == 0 ? pending.startWith(permit) : pending;
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.just(rSocket), 1, 1);

        StepVerifier
                .withVirtualTime(() -> Flux.merge(pdp.decide(SUBSCRIPTION), pdp.decide(MULTI_SUBSCRIPTION),
                        pdp.decideAll(MULTI_SUBSCRIPTION)))
                .expectNext(AuthorizationDecision.PERMIT).then(() -> assertThat(active).hasValue(3)).then(pdp::dispose)
                .then(() -> assertThat(active).hasValue(0)).expectComplete().verify(Duration.ofSeconds(2));

        verify(rSocket).dispose();
    }

    @Test
    @Timeout(10)
    @DisplayName("A disposed RSocket client completes new streams and fails closed on one-shot requests")
    void whenSubscribedAfterDisposalThenNoConnectionIsAttempted() {
        val attempts = new AtomicInteger();
        val connect  = Mono.<RSocket>error(new IOException()).doOnSubscribe(ignored -> attempts.incrementAndGet());
        val pdp      = new ProtobufRemoteReactivePolicyDecisionPoint(connect, 1, 1);
        val streams  = Flux.merge(pdp.decide(SUBSCRIPTION), pdp.decide(MULTI_SUBSCRIPTION),
                pdp.decideAll(MULTI_SUBSCRIPTION));
        pdp.dispose();

        val single  = pdp.decideOnce(SUBSCRIPTION);
        val bundled = pdp.decideAllOnce(MULTI_SUBSCRIPTION);
        StepVerifier.create(single).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();
        StepVerifier.create(bundled).expectNext(MultiAuthorizationDecision.indeterminate()).verifyComplete();
        StepVerifier.create(streams).verifyComplete();

        assertThat(attempts).hasValue(0);
    }

    @Test
    @Timeout(10)
    @DisplayName("Disposal ends a pending request and closes a late socket without sending the request")
    void whenDisposeRunsDuringInFlightConnectThenLateSocketIsDisposed() {
        val connect  = Sinks.<RSocket>one();
        val pdp      = new ProtobufRemoteReactivePolicyDecisionPoint(connect.asMono(), 1, 1);
        val decision = pdp.decideOnce(SUBSCRIPTION);

        StepVerifier.create(decision).then(pdp::dispose).expectNext(AuthorizationDecision.INDETERMINATE)
                .expectComplete().verify(Duration.ofSeconds(2));

        assertThat(connect.tryEmitValue(rSocket)).isEqualTo(Sinks.EmitResult.OK);
        verify(rSocket).dispose();
        verify(rSocket, never()).requestResponse(any(Payload.class));
    }
}
