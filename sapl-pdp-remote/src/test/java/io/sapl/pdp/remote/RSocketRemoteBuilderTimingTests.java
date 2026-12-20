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

import static io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint.ERROR_INVALID_BACKOFF;
import static io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint.ERROR_INVALID_TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.val;
import reactor.core.publisher.Mono;
import reactor.netty.tcp.TcpServer;
import reactor.test.StepVerifier;

@DisplayName("RSocket remote PDP retry and timeout settings")
class RSocketRemoteBuilderTimingTests {

    private static final AuthorizationSubscription SUBSCRIPTION   = AuthorizationSubscription.of("subject", "action",
            "resource");
    private static final Duration                  SHORT_TIMEOUT  = Duration.ofMillis(200);
    private static final Duration                  BEFORE_DEFAULT = Duration.ofSeconds(2);
    private static final Duration                  TOO_LONG       = Duration.ofMillis(Integer.MAX_VALUE + 1L);

    private final List<RSocketRemotePolicyDecisionPoint> clients = new ArrayList<>();
    private CloseableChannel                             node;

    @AfterEach
    void disposeClientsAndNode() {
        clients.forEach(RSocketRemotePolicyDecisionPoint::dispose);
        if (node != null) {
            node.dispose();
            node.onClose().block(Duration.ofSeconds(5));
        }
    }

    @Test
    @DisplayName("A node that never answers is given up on after the timeout set on the builder")
    void whenNodeNeverAnswersThenDecisionIsIndeterminateAfterConfiguredTimeout() {
        node = RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
            @Override
            public Mono<Payload> requestResponse(Payload payload) {
                payload.release();
                return Mono.never();
            }
        })).bind(TcpServerTransport.create(TcpServer.create().host("127.0.0.1").port(0)))
                .blockOptional(Duration.ofSeconds(5)).orElseThrow();
        val pdp = track(RSocketRemotePolicyDecisionPoint.builder().host("127.0.0.1").port(node.address().getPort())
                .timeout(SHORT_TIMEOUT).allowInsecureTransport().build());

        StepVerifier.create(pdp.decideOnce(SUBSCRIPTION)).expectNext(AuthorizationDecision.INDETERMINATE)
                .expectComplete().verify(BEFORE_DEFAULT);
    }

    @Test
    @DisplayName("The reconnect backoff set on the builder is the one the client uses")
    void whenBackoffIsSetThenClientUsesIt() {
        val pdp = track(RSocketRemotePolicyDecisionPoint.builder().host("127.0.0.1").port(7000)
                .backoff(Duration.ofMillis(100), Duration.ofSeconds(10)).allowInsecureTransport().build());

        assertThat(pdp).returns(100, RSocketRemotePolicyDecisionPoint::getFirstBackoffMillis).returns(10_000,
                RSocketRemotePolicyDecisionPoint::getMaxBackOffMillis);
    }

    static Stream<Arguments> invalidKeepAlive() {
        val tiny = Duration.ofNanos(500000);
        return Stream.of(arguments(tiny, SHORT_TIMEOUT), arguments(SHORT_TIMEOUT, tiny),
                arguments(SHORT_TIMEOUT, TOO_LONG), arguments(TOO_LONG, TOO_LONG),
                arguments(SHORT_TIMEOUT, Duration.ofMillis(10)));
    }

    @MethodSource("invalidKeepAlive")
    @ParameterizedTest(name = "{0} with lifetime {1}")
    @DisplayName("Keepalive times must fit the wire and allow a heartbeat")
    void whenKeepAliveCannotWorkThenRejectConfiguration(Duration interval, Duration lifetime) {
        val builder = RSocketRemotePolicyDecisionPoint.builder().secure();
        assertThatThrownBy(() -> builder.keepAlive(interval, lifetime)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(RSocketRemotePolicyDecisionPoint.ERROR_INVALID_KEEP_ALIVE.formatted(Integer.MAX_VALUE));
    }

    static Stream<Arguments> invalidSettings() {
        val backoffMessage = ERROR_INVALID_BACKOFF.formatted(Integer.MAX_VALUE);
        val timeoutMessage = ERROR_INVALID_TIMEOUT.formatted(Integer.MAX_VALUE);
        return Stream.of(
                arguments("zero first backoff",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .backoff(Duration.ZERO, Duration.ofSeconds(1)),
                        backoffMessage),
                arguments("negative first backoff",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .backoff(Duration.ofMillis(-1), Duration.ofSeconds(1)),
                        backoffMessage),
                arguments("maximum below first backoff",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .backoff(Duration.ofSeconds(2), Duration.ofSeconds(1)),
                        backoffMessage),
                arguments("maximum backoff beyond the range",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .backoff(Duration.ofSeconds(1), TOO_LONG),
                        backoffMessage),
                arguments("zero timeout",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .timeout(Duration.ZERO),
                        timeoutMessage),
                arguments("negative timeout",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder
                                .timeout(Duration.ofMillis(-1)),
                        timeoutMessage),
                arguments("timeout beyond the range",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) builder -> builder.timeout(TOO_LONG),
                        timeoutMessage));
    }

    @MethodSource("invalidSettings")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A backoff or timeout the client cannot use is refused when it is set")
    void whenSettingIsInvalidThenBuilderRefusesIt(String name,
            UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder> setting, String expectedMessage) {
        val builder = RSocketRemotePolicyDecisionPoint.builder().host("127.0.0.1").port(7000);

        assertThatThrownBy(() -> setting.apply(builder)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(expectedMessage);
    }

    private RSocketRemotePolicyDecisionPoint track(RSocketRemotePolicyDecisionPoint client) {
        clients.add(client);
        return client;
    }
}
