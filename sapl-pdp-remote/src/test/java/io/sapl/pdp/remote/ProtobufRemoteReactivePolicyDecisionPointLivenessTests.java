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

import static io.sapl.api.proto.SaplProtobufCodec.writeAuthorizationDecision;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static reactor.core.publisher.Flux.merge;
import static reactor.core.publisher.Mono.just;
import static reactor.test.StepVerifier.create;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

@Timeout(10)
@ExtendWith(MockitoExtension.class)
@DisplayName("RSocket decision timeouts and client shutdown")
class ProtobufRemoteReactivePolicyDecisionPointLivenessTests {

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("subject", "action",
            "resource");

    @Mock
    private RSocket rSocket;

    @MethodSource("silentStreams")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A silent server fails closed when the first decision is overdue")
    <T> void whenFirstDecisionNeverArrivesThenStreamFailsClosed(String scenario,
            Function<ProtobufRemoteReactivePolicyDecisionPoint, Flux<T>> decide, T expected) {
        when(rSocket.requestStream(any(Payload.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, Payload.class).release();
            return Flux.never();
        });
        val pdp       = new ProtobufRemoteReactivePolicyDecisionPoint(just(rSocket), 1, 2, 200);
        val decisions = decide.apply(pdp).take(1);

        create(decisions).expectNext(expected).verifyComplete();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("missingResponses")
    @DisplayName("Missing one-shot responses fail closed")
    <T> void whenNoDecisionArrivesThenRequestFailsClosed(String scenario, Mono<Payload> response,
            Function<ProtobufRemoteReactivePolicyDecisionPoint, Mono<T>> decide, T expected) {
        when(rSocket.requestResponse(any(Payload.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, Payload.class).release();
            return response;
        });
        val pdp      = new ProtobufRemoteReactivePolicyDecisionPoint(just(rSocket), 1, 2, 200);
        val decision = decide.apply(pdp);

        create(decision).expectNext(expected).verifyComplete();
    }

    @Test
    @DisplayName("Disposing after a permit ends all active RSocket streams and cancels their requests")
    void whenDisposedAfterPermitThenAllStreamsEnd() throws IOException {
        val active = new AtomicInteger();
        val permit = DefaultPayload.create(writeAuthorizationDecision(AuthorizationDecision.PERMIT));
        when(rSocket.requestStream(any(Payload.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, Payload.class).release();
            val pending = Flux.<Payload>never().doOnCancel(active::decrementAndGet);
            return active.getAndIncrement() == 0 ? pending.startWith(permit) : pending;
        });
        val pdp = new ProtobufRemoteReactivePolicyDecisionPoint(just(rSocket), 1, 1);

        val streams = activeStreams(pdp);
        create(streams).expectNext(AuthorizationDecision.PERMIT).then(() -> assertThat(active).hasValue(3))
                .then(pdp::dispose).then(() -> assertThat(active).hasValue(0)).expectComplete().verify(ofSeconds(2));

        verify(rSocket).dispose();
    }

    @Test
    @DisplayName("A disposed RSocket client completes new streams and fails closed on one-shot requests")
    void whenSubscribedAfterDisposalThenNoConnectionIsAttempted() {
        val attempts = new AtomicInteger();
        val connect  = Mono.<RSocket>error(new IOException()).doOnSubscribe(ignored -> attempts.incrementAndGet());
        val pdp      = new ProtobufRemoteReactivePolicyDecisionPoint(connect, 1, 1);
        val streams  = activeStreams(pdp);
        pdp.dispose();

        val single   = pdp.decideOnce(SUBSCRIPTION);
        val bundled  = pdp.decideAllOnce(multiSubscription());
        val expected = MultiAuthorizationDecision.indeterminate();
        create(single).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();
        create(bundled).expectNext(expected).verifyComplete();
        create(streams).verifyComplete();

        assertThat(attempts).hasValue(0);
    }

    @Test
    @DisplayName("Disposal ends a pending request and closes a late socket without sending the request")
    void whenDisposeRunsDuringInFlightConnectThenLateSocketIsDisposed() {
        val connect  = Sinks.<RSocket>one();
        val pdp      = new ProtobufRemoteReactivePolicyDecisionPoint(connect.asMono(), 1, 1);
        val decision = pdp.decideOnce(SUBSCRIPTION);

        create(decision).then(pdp::dispose).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                .verify(ofSeconds(2));

        assertThat(connect.tryEmitValue(rSocket)).isEqualTo(Sinks.EmitResult.OK);
        verify(rSocket).dispose();
        verify(rSocket, never()).requestResponse(any(Payload.class));
    }

    private static MultiAuthorizationSubscription multiSubscription() {
        return new MultiAuthorizationSubscription().addSubscription("id", SUBSCRIPTION);
    }

    private static Flux<Object> activeStreams(ProtobufRemoteReactivePolicyDecisionPoint pdp) {
        val multi = multiSubscription();
        return merge(pdp.decide(SUBSCRIPTION), pdp.decide(multi), pdp.decideAll(multi));
    }

    private static Stream<Arguments> silentStreams() {
        return Stream.of(streamCase("Single", pdp -> pdp.decide(SUBSCRIPTION), AuthorizationDecision.INDETERMINATE),
                streamCase("Identified", pdp -> pdp.decide(multiSubscription()),
                        IdentifiableAuthorizationDecision.INDETERMINATE),
                streamCase("Bundled", pdp -> pdp.decideAll(multiSubscription()),
                        MultiAuthorizationDecision.indeterminate()));
    }

    private static <T> Arguments streamCase(String scenario,
            Function<ProtobufRemoteReactivePolicyDecisionPoint, Flux<T>> decide, T expected) {
        return arguments(scenario, decide, expected);
    }

    private static Stream<Arguments> missingResponses() {
        return Stream.of(
                responseCase("Single timeout", Mono.never(), pdp -> pdp.decideOnce(SUBSCRIPTION),
                        AuthorizationDecision.INDETERMINATE),
                responseCase("Empty single response", Mono.empty(), pdp -> pdp.decideOnce(SUBSCRIPTION),
                        AuthorizationDecision.INDETERMINATE),
                responseCase("Bundled timeout", Mono.never(), pdp -> pdp.decideAllOnce(multiSubscription()),
                        MultiAuthorizationDecision.indeterminate()),
                responseCase("Empty bundled response", Mono.empty(), pdp -> pdp.decideAllOnce(multiSubscription()),
                        MultiAuthorizationDecision.indeterminate()));
    }

    private static <T> Arguments responseCase(String scenario, Mono<Payload> response,
            Function<ProtobufRemoteReactivePolicyDecisionPoint, Mono<T>> decide, T expected) {
        return arguments(scenario, response, decide, expected);
    }
}
