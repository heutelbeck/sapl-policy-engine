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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.RemoteHttpPolicyDecisionPointBuilder;
import lombok.val;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import reactor.netty.http.client.HttpClient;

@DisplayName("HTTP remote PDP builder transport security")
class RemoteHttpBuilderSecurityTests {

    private static Stream<Arguments> credentialAppliers() {
        return Stream.of(
                arguments("basicAuth",
                        (UnaryOperator<RemoteHttpPolicyDecisionPointBuilder>) b -> b.basicAuth("user", "secret")),
                arguments("apiKey", (UnaryOperator<RemoteHttpPolicyDecisionPointBuilder>) b -> b.apiKey("token")));
    }

    @MethodSource("credentialAppliers")
    @ParameterizedTest(name = "{0} over plaintext http is refused")
    @DisplayName("credentials over plaintext http are refused by default (fail closed)")
    void whenCredentialsWithoutTlsThenBuildFailsClosed(String name,
            UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> credential) {
        val builder = credential.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost"));

        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @MethodSource("credentialAppliers")
    @ParameterizedTest(name = "{0} over https builds")
    @DisplayName("credentials over https build successfully")
    void whenCredentialsWithHttpsThenBuildSucceeds(String name,
            UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> credential) {
        val pdp = credential.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("https://localhost")).build();

        assertThat(pdp).isNotNull();
    }

    @MethodSource("credentialAppliers")
    @ParameterizedTest(name = "{0} over plaintext http with opt-in builds")
    @DisplayName("credentials over plaintext http build only with the explicit insecure opt-in")
    void whenCredentialsPlaintextWithOptInThenBuildSucceeds(String name,
            UnaryOperator<RemoteHttpPolicyDecisionPointBuilder> credential) {
        val pdp = credential.apply(RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost"))
                .allowInsecureTransport().build();

        assertThat(pdp).isNotNull();
    }

    @Test
    @DisplayName("a connection without credentials does not require TLS")
    void whenNoCredentialsThenBuildSucceedsWithoutTls() {
        val pdp = RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost").build();

        assertThat(pdp).isNotNull();
    }

    @Test
    @DisplayName("public Basic-auth constructor refuses plaintext http credentials")
    void whenPublicBasicConstructorUsesPlaintextHttpThenFailsClosed() {
        ThrowingCallable constructorCall = () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                "secret");

        assertThatThrownBy(constructorCall).isInstanceOf(IllegalStateException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @Test
    @DisplayName("public Basic-auth HttpClient constructor refuses plaintext http credentials")
    void whenPublicBasicHttpClientConstructorUsesPlaintextHttpThenFailsClosed() {
        ThrowingCallable constructorCall = () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                "secret", HttpClient.create());

        assertThatThrownBy(constructorCall).isInstanceOf(IllegalStateException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @Test
    @DisplayName("public Basic-auth SslContext constructor refuses plaintext http credentials")
    void whenPublicBasicSslContextConstructorUsesPlaintextHttpThenFailsClosed() throws SSLException {
        val              sslContext      = SslContextBuilder.forClient()
                .trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        ThrowingCallable constructorCall = () -> new RemoteHttpReactivePolicyDecisionPoint("http://localhost", "user",
                "secret", sslContext);

        assertThatThrownBy(constructorCall).isInstanceOf(IllegalStateException.class)
                .hasMessage(RemoteHttpReactivePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }
}
