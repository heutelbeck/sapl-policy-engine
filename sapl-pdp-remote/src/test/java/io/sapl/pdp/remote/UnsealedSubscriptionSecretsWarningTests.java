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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.RemoteHttpPolicyDecisionPointBuilder;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.secrets.SecretSealing;
import lombok.val;

@DisplayName("Warning of the remote PDP clients that let secrets of subscriptions leave unsealed")
class UnsealedSubscriptionSecretsWarningTests {

    private static final OctetKeyPair KEY = SecretSealing.generateRecipientKey().toPublicJWK();

    private final CapturedLog sealingLog = new CapturedLog(SubscriptionSealing.class);

    @AfterEach
    void releaseSealingLog() {
        sealingLog.close();
    }

    @MethodSource("clients")
    @ParameterizedTest(name = "{0}")
    @DisplayName("The warning tells who can read the secrets on this connection, once when the client is built")
    void whenClientIsBuiltThenWarnsOnceForItsConnection(String name, Supplier<ReactivePolicyDecisionPoint> build,
            List<String> expectedWarnings) throws Exception {
        val pdp = build.get();
        try {
            assertThat(sealingLog.warnings()).containsExactlyElementsOf(expectedWarnings);
        } finally {
            if (pdp instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    static Stream<Arguments> clients() {
        val onProtected   = List.of(SubscriptionSealing.WARN_UNSEALED_SECRETS_ON_PROTECTED_CONNECTION);
        val onUnprotected = List.of(SubscriptionSealing.WARN_UNSEALED_SECRETS_ON_UNPROTECTED_CONNECTION);
        val none          = List.<String>of();
        return Stream.of(
                client("HTTP over https with the opt-in", () -> https().allowUnsealedSubscriptionSecrets().build(),
                        onProtected),
                client("HTTP over plaintext with the opt-in", () -> http().allowUnsealedSubscriptionSecrets().build(),
                        onUnprotected),
                client("RSocket over TLS with the opt-in",
                        () -> tcp().secure().allowUnsealedSubscriptionSecrets().build(), onProtected),
                client("RSocket over plaintext with the opt-in",
                        () -> tcp().allowInsecureTransport().allowUnsealedSubscriptionSecrets().build(), onUnprotected),
                client("RSocket over a unix domain socket with the opt-in",
                        () -> RSocketRemotePolicyDecisionPoint.builder().socketPath("/tmp/sapl-pdp.sock")
                                .allowUnsealedSubscriptionSecrets().build(),
                        onProtected),
                client("HTTP with the opt-in and a key",
                        () -> https().allowUnsealedSubscriptionSecrets().sealSecretsWith(KEY).build(), none),
                client("RSocket with the opt-in and a key",
                        () -> tcp().secure().sealSecretsWith(KEY).allowUnsealedSubscriptionSecrets().build(), none),
                client("HTTP without the opt-in", () -> https().build(), none),
                client("HTTP over plaintext without the opt-in", () -> http().build(), none),
                client("RSocket without the opt-in", () -> tcp().secure().build(), none));
    }

    private static Arguments client(String name, Supplier<ReactivePolicyDecisionPoint> build,
            List<String> expectedWarnings) {
        return arguments(name, build, expectedWarnings);
    }

    private static RemoteHttpPolicyDecisionPointBuilder https() {
        return RemotePolicyDecisionPoint.builder().http().baseUrl("https://localhost");
    }

    private static RemoteHttpPolicyDecisionPointBuilder http() {
        return RemotePolicyDecisionPoint.builder().http().baseUrl("http://localhost").allowInsecureTransport();
    }

    private static RSocketRemotePolicyDecisionPoint.Builder tcp() {
        return RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000);
    }
}
