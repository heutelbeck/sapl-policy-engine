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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("RSocket remote PDP builder transport security")
class RSocketRemoteBuilderSecurityTests {

    private final CapturedLog pdpLog = new CapturedLog(RSocketRemotePolicyDecisionPoint.class);

    private RSocketRemotePolicyDecisionPoint remotePdp;

    @AfterEach
    void disposeClient() {
        if (remotePdp != null) {
            remotePdp.dispose();
        }
        pdpLog.close();
    }

    private static Stream<Arguments> connections() {
        return Stream.of(
                arguments("no credentials", UnaryOperator.<RSocketRemotePolicyDecisionPoint.Builder>identity()),
                arguments("basicAuth",
                        (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) b -> b.basicAuth("user", "secret")),
                arguments("apiKey", (UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder>) b -> b.apiKey("token")));
    }

    private static RSocketRemotePolicyDecisionPoint.Builder overTcp() {
        return RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000);
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over plaintext is refused")
    @DisplayName("a plaintext connection is refused by default, with or without credentials")
    void whenNoTlsThenBuildFailsClosed(String name,
            UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder> connection) {
        val builder = connection.apply(overTcp());

        assertThatThrownBy(builder::build).isInstanceOf(InsecureTransportException.class)
                .hasMessage(RSocketRemotePolicyDecisionPoint.ERROR_INSECURE_TRANSPORT);
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over TLS builds")
    @DisplayName("a connection over TLS builds without a warning")
    void whenTlsThenBuildSucceedsWithoutWarning(String name,
            UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder> connection) {
        remotePdp = connection.apply(overTcp()).secure().build();

        assertThat(remotePdp).isNotNull();
        assertThat(pdpLog.warnings()).isEmpty();
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over plaintext with opt-in builds")
    @DisplayName("a plaintext connection builds only with the explicit insecure opt-in, which warns once")
    void whenNoTlsWithOptInThenBuildSucceedsAndWarns(String name,
            UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder> connection) {
        remotePdp = connection.apply(overTcp()).allowInsecureTransport().build();

        assertThat(remotePdp).isNotNull();
        assertThat(pdpLog.warnings()).containsExactly(RSocketRemotePolicyDecisionPoint.WARN_INSECURE_TRANSPORT);
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over a unix domain socket builds")
    @DisplayName("a unix domain socket never leaves the host, so it builds without TLS, opt-in or warning")
    void whenUnixDomainSocketThenBuildSucceedsWithoutOptInAndWarning(String name,
            UnaryOperator<RSocketRemotePolicyDecisionPoint.Builder> connection) {
        remotePdp = connection.apply(RSocketRemotePolicyDecisionPoint.builder().socketPath("/tmp/sapl-pdp.sock"))
                .build();

        assertThat(remotePdp).isNotNull();
        assertThat(pdpLog.warnings()).isEmpty();
    }

}
