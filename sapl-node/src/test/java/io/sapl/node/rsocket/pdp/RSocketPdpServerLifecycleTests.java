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
import static io.sapl.node.rsocket.pdp.RSocketPdpServerLifecycle.PROTOCOL_PAYLOAD_CEILING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.node.boot.SaplStartupConfigurationException;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;

/**
 * Specifications for {@link RSocketPdpServerLifecycle}.
 * <p>
 * The lifecycle's job is to bind the protobuf RSocket transport when
 * enabled and stay completely out of the way when disabled. The tests
 * cover the contracts that do not require an actual port bind: the
 * disabled path must be a no-op everywhere, misconfiguration of
 * {@code maxInboundPayloadSize} must fail loudly at start time, and
 * stop must be safe to call without a prior successful start. Live
 * port-bind paths are exercised by {@code RSocketTransportIT}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RSocketPdpServerLifecycle")
class RSocketPdpServerLifecycleTests {

    private static final String BIND_ADDRESS            = "127.0.0.1";
    private static final int    PORT                    = 7000;
    private static final int    ANY_PORT                = 0;
    private static final int    VALID_PAYLOAD           = 16_777_215;
    private static final int    INVALID_PAYLOAD         = 0;
    private static final int    MAX_MULTI_SUBSCRIPTIONS = 256;
    private static final int    SUB_CEILING_PAYLOAD     = 1024;

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;

    @Mock
    private ReactivePolicyDecisionPoint pdp;

    @Mock
    private RSocketConnectionAuthenticator authenticator;

    @Nested
    @DisplayName("disabled")
    class Disabled {

        @Test
        @DisplayName("start does nothing and isRunning stays false when enabled is false")
        void whenDisabledThenStartIsNoOp() {
            val sut = new RSocketPdpServerLifecycle(false, BIND_ADDRESS, PORT, null, VALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            sut.start();

            assertThat(sut.isRunning()).isFalse();
        }

        @Test
        @DisplayName("isAutoStartup mirrors the enabled flag so Spring will not try to start a disabled lifecycle")
        void whenDisabledThenIsAutoStartupFalse() {
            val sut = new RSocketPdpServerLifecycle(false, BIND_ADDRESS, PORT, null, VALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThat(sut.isAutoStartup()).isFalse();
        }

        @Test
        @DisplayName("a misconfigured maxInboundPayloadSize is ignored when disabled (no early validation)")
        void whenDisabledThenInvalidPayloadDoesNotThrow() {
            val sut = new RSocketPdpServerLifecycle(false, BIND_ADDRESS, PORT, null, INVALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatCode(sut::start).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("start invoked twice on a disabled lifecycle still results in not-running, no exception")
        void whenDisabledAndStartCalledTwiceThenStillNotRunning() {
            val sut = new RSocketPdpServerLifecycle(false, BIND_ADDRESS, PORT, null, VALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            sut.start();
            sut.start();

            assertThat(sut.isRunning()).isFalse();
        }
    }

    @Nested
    @DisplayName("misconfiguration when enabled")
    class Misconfiguration {

        @Test
        @DisplayName("a non-positive maxInboundPayloadSize throws IllegalStateException so the misconfig is visible at startup")
        void whenEnabledAndPayloadSizeNonPositiveThenStartThrows() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, PORT, null, INVALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatThrownBy(sut::start).isInstanceOf(IllegalStateException.class).hasMessage(
                    RSocketPdpServerLifecycle.ERROR_PAYLOAD_SIZE.formatted(INVALID_PAYLOAD, PROTOCOL_PAYLOAD_CEILING));
        }

        @Test
        @DisplayName("a positive but sub-ceiling maxInboundPayloadSize is rejected at startup, as the message promises")
        void whenEnabledAndPayloadSizeBelowProtocolCeilingThenStartThrows() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, PORT, null, SUB_CEILING_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatThrownBy(sut::start).isInstanceOf(SaplStartupConfigurationException.class)
                    .hasMessage(RSocketPdpServerLifecycle.ERROR_PAYLOAD_SIZE.formatted(SUB_CEILING_PAYLOAD,
                            PROTOCOL_PAYLOAD_CEILING))
                    .satisfies(e -> assertThat(((SaplStartupConfigurationException) e).getAction())
                            .contains(String.valueOf(PROTOCOL_PAYLOAD_CEILING)));
        }

        @Test
        @DisplayName("the protocol payload ceiling is the smallest legal value and passes the startup guard")
        void whenEnabledAndPayloadSizeAtProtocolCeilingThenGuardPasses() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, ANY_PORT, null, PROTOCOL_PAYLOAD_CEILING,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatCode(sut::start).doesNotThrowAnyException();
            assertThat(sut.isRunning()).isTrue();
            sut.stop();
        }

        @Test
        @DisplayName("a server started on port zero tells the port the operating system chose")
        void whenStartedOnPortZeroThenBoundPortIsTheChosenPort() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, ANY_PORT, null, PROTOCOL_PAYLOAD_CEILING,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);
            sut.start();
            try {
                assertThat(sut.boundPort()).isPositive();
            } finally {
                sut.stop();
            }
        }

        @Test
        @DisplayName("a server that is not started tells no port")
        void whenNotStartedThenBoundPortIsRefused() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, ANY_PORT, null, PROTOCOL_PAYLOAD_CEILING,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatThrownBy(sut::boundPort).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RSocketPdpServerLifecycle.ERROR_NOT_LISTENING_ON_TCP);
        }

        @Test
        @DisplayName("isAutoStartup returns true when enabled, even with misconfigured maxInboundPayloadSize")
        void whenEnabledThenIsAutoStartupTrueRegardlessOfPayloadConfig() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, PORT, null, INVALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThat(sut.isAutoStartup()).isTrue();
        }
    }

    @Nested
    @DisplayName("port already in use")
    class PortInUse {

        @Test
        @DisplayName("binding an occupied port yields a startup configuration error with a remedy, not a raw bind exception")
        void whenPortOccupiedThenStartThrowsActionableStartupError() throws IOException {
            try (val occupier = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                val occupiedPort = occupier.getLocalPort();
                val sut          = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, occupiedPort, null,
                        PROTOCOL_PAYLOAD_CEILING, MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS,
                        authenticator, null, null);

                assertThatThrownBy(sut::start).isInstanceOf(SaplStartupConfigurationException.class)
                        .satisfies(e -> assertThat(((SaplStartupConfigurationException) e).getAction())
                                .isEqualTo(RSocketPdpServerLifecycle.ACTION_PORT_IN_USE));
            }
        }

        @MethodSource("bindFailures")
        @ParameterizedTest(name = "{0}")
        @DisplayName("only a bind failure for an address in use is recognised as address-in-use")
        void whenBindFailsThenOnlyAddressInUseIsRecognised(String description, Throwable failure,
                boolean addressInUse) {
            assertThat(RSocketPdpServerLifecycle.isAddressInUse(failure)).isEqualTo(addressInUse);
        }

        static Stream<Arguments> bindFailures() {
            return Stream.of(
                    arguments(
                            "a bind failure that is not address-in-use is not masked as a startup configuration error",
                            new IllegalStateException(
                                    "transport handshake failed", new IOException("connection reset")),
                            false),
                    arguments(
                            "a BindException anywhere in the cause chain is recognised as address-in-use regardless of transport",
                            new IllegalStateException("failed to bind", new BindException("Address already in use")),
                            true),
                    arguments(
                            "the native epoll errno 98 message is recognised as address-in-use even without a BindException type",
                            new RuntimeException("bind(..) failed with error(-98): Address already in use"), true),
                    arguments(
                            "a BindException for a non-in-use reason is not misreported as a port conflict to the operator",
                            new IllegalStateException("failed to bind",
                                    new BindException("Cannot assign requested address")),
                            false));
        }
    }

    @Nested
    @DisplayName("stop without prior start")
    class StopWithoutStart {

        @Test
        @DisplayName("stop on a never-started lifecycle is a no-op and does not NPE")
        void whenStopWithoutStartThenNoException() {
            val sut = new RSocketPdpServerLifecycle(true, BIND_ADDRESS, PORT, null, VALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            assertThatCode(sut::stop).doesNotThrowAnyException();
            assertThat(sut.isRunning()).isFalse();
        }

        @Test
        @DisplayName("stop after a no-op disabled start is a no-op and leaves running false")
        void whenDisabledStartThenStopIsSafe() {
            val sut = new RSocketPdpServerLifecycle(false, BIND_ADDRESS, PORT, null, VALID_PAYLOAD,
                    MAX_MULTI_SUBSCRIPTIONS, blockingPdp, pdp, NODE_WITHOUT_KEYS, authenticator, null, null);

            sut.start();
            assertThatCode(sut::stop).doesNotThrowAnyException();
            assertThat(sut.isRunning()).isFalse();
        }
    }
}
