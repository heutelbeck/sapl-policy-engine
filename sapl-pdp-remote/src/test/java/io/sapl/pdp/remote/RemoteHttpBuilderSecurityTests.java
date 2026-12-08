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

import javax.net.ssl.SSLException;

import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.RemoteHttpPolicyDecisionPointBuilder;
import lombok.val;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import reactor.netty.http.client.HttpClient;

@DisplayName("HTTP remote PDP builder transport security")
class RemoteHttpBuilderSecurityTests {

    private final CapturedLog pdpLog = new CapturedLog(RemoteHttpReactivePolicyDecisionPoint.class);

    @AfterEach
    void releasePdpLog() {
        pdpLog.close();
    }

    private static Stream<Arguments> connections() {
        return Stream.of(arguments("no credentials", UnaryOperator.<RemoteHttpPolicyDecisionPointBuilder>identity()),
                arguments("basicAuth",
                        (UnaryOperator<RemoteHttpPolicyDecisionPointBuilder>) b -> b.basicAuth("user", "secret")),
                arguments("apiKey", (UnaryOperator<RemoteHttpPolicyDecisionPointBuilder>) b -> b.apiKey("token")));
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over plaintext http is refused")
    @DisplayName("a plaintext http connection is refused by default, with or without credentials")
    void whenNoTlsThenBuildFailsClosed(String name, UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> connection) {
        val builder = connection.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost"));

        assertThatThrownBy(builder::build).isInstanceOf(InsecureTransportException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_TRANSPORT);
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over https builds")
    @DisplayName("an https connection builds without a warning")
    void whenHttpsThenBuildSucceedsWithoutWarning(String name,
            UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> connection) {
        val pdp = connection.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("https://localhost")).build();

        assertThat(pdp).isNotNull();
        assertThat(pdpLog.warnings()).isEmpty();
    }

    @MethodSource("connections")
    @ParameterizedTest(name = "{0} over plaintext http with opt-in builds")
    @DisplayName("a plaintext http connection builds only with the explicit insecure opt-in, which warns once")
    void whenNoTlsWithOptInThenBuildSucceedsAndWarns(String name,
            UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> connection) {
        val pdp = connection.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost"))
                .allowInsecureTransport().build();

        assertThat(pdp).isNotNull();
        assertThat(pdpLog.warnings()).containsExactly(RemoteHttpReactivePolicyDecisionPoint.WARN_INSECURE_TRANSPORT);
    }

    private static Stream<Arguments> publicConstructors() throws SSLException {
        val sslContext = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        return Stream.of(
                arguments("Basic-auth",
                        (ThrowingCallable) () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                                "secret")),
                arguments("Basic-auth HttpClient",
                        (ThrowingCallable) () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                                "secret", HttpClient.create())),
                arguments("Basic-auth SslContext",
                        (ThrowingCallable) () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                                "secret", sslContext)));
    }

    @MethodSource("publicConstructors")
    @DisplayName("a public constructor refuses plaintext http")
    @ParameterizedTest(name = "public {0} constructor refuses plaintext http")
    void whenPublicConstructorUsesPlaintextHttpThenFailsClosed(String name, ThrowingCallable constructorCall) {
        assertThatThrownBy(constructorCall).isInstanceOf(InsecureTransportException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_TRANSPORT);
    }
}
