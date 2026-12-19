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
package io.sapl.spring.pdp.remote;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.nimbusds.jose.jwk.OctetKeyPair;
import com.sun.net.httpserver.HttpServer;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.val;

@DisplayName("Secrets of subscriptions sealed by the remote PDP of the starter")
class RemotePDPSecretsSealingTests {

    private static final OctetKeyPair              KEY          = SecretSealing.generateRecipientKey();
    private static final ObjectValue               SECRETS      = ObjectValue.builder().put("apiKey", Value.of("x"))
            .build();
    private static final AuthorizationSubscription SUBSCRIPTION = new AuthorizationSubscription(Value.of("s"),
            Value.of("a"), Value.of("r"), Value.NULL, SECRETS);
    private static final String                    PLAINTEXT    = "io.sapl.pdp.remote.use-plaintext-subscription-secrets=true";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RemotePDPAutoConfiguration.class))
            .withPropertyValues("io.sapl.pdp.remote.enabled=true", "io.sapl.pdp.remote.key=aKey",
                    "io.sapl.pdp.remote.secret=aSecret", "io.sapl.pdp.remote.allow-insecure-transport=true");

    private final List<String> received = Collections.synchronizedList(new ArrayList<>());
    private HttpServer         pdp;

    @BeforeEach
    void startPdp() throws IOException {
        pdp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pdp.createContext("/", exchange -> {
            received.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            val answer = "{\"decision\":\"PERMIT\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        pdp.start();
    }

    @AfterEach
    void stopPdp() {
        pdp.stop(0);
    }

    @Test
    @DisplayName("With seal-to the secrets of a subscription reach the remote PDP sealed to its key")
    void whenSealToThenSecretsReachThePdpSealed(@TempDir Path dir) throws IOException {
        httpPdp("io.sapl.pdp.remote.seal-to=" + keyFile(dir)).run(context -> {
            decideOnce(context.getBean(ReactivePolicyDecisionPoint.class));
            assertThat(sentSecrets()).matches(ValueSealer::hasSealedShape)
                    .extracting(sent -> ValueSealer.unseal(KEY, sent)).isEqualTo(SECRETS);
        });
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("seal-to and plaintext subscription secrets together prevent startup")
    void whenSealToAndPlaintextSubscriptionSecretsThenStartFails(String name, String[] transport, @TempDir Path dir)
            throws IOException {
        contextRunner.withPropertyValues(httpHost(), "io.sapl.pdp.remote.seal-to=" + keyFile(dir), PLAINTEXT)
                .withPropertyValues(transport).run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasMessageContaining(RemotePDPProperties.ERROR_SEAL_TO_WITH_PLAINTEXT);
                });
    }

    @Test
    @DisplayName("With use-plaintext-subscription-secrets and without seal-to the secrets reach the PDP as given")
    void whenUsingPlaintextSubscriptionSecretsThenSecretsReachThePdpAsGiven() {
        httpPdp(PLAINTEXT).run(context -> {
            decideOnce(context.getBean(ReactivePolicyDecisionPoint.class));
            assertThat(sentSecrets()).isEqualTo(SECRETS);
        });
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Without either option the client refuses secrets before sending the request and names both properties")
    void whenNeitherSealToNorPlaintextSubscriptionSecretsThenCallFailsAndNothingIsSent(String name,
            String[] transport) {
        contextRunner.withPropertyValues(httpHost()).withPropertyValues(transport).run(context -> {
            val remotePdp = context.getBean(ReactivePolicyDecisionPoint.class);
            assertThatThrownBy(() -> remotePdp.decideOnce(SUBSCRIPTION)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RemotePDPAutoConfiguration.ERROR_SECRETS_WITHOUT_SEAL_TO);
            assertThat(received).isEmpty();
        });
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("use-plaintext-subscription-secrets reaches the client of each transport, which then accepts the call")
    void whenUsingPlaintextSubscriptionSecretsThenClientOfEachTransportAcceptsTheCall(String name, String[] transport) {
        contextRunner.withPropertyValues(httpHost(), PLAINTEXT).withPropertyValues(transport).run(context -> {
            val decision = context.getBean(ReactivePolicyDecisionPoint.class).decideOnce(SUBSCRIPTION);
            assertThat(decision).isNotNull();
        });
    }

    static Stream<Arguments> transports() {
        return Stream.of(arguments("http", new String[] { "io.sapl.pdp.remote.type=http" }),
                arguments("rsocket", new String[] { "io.sapl.pdp.remote.type=rsocket",
                        "io.sapl.pdp.remote.host=127.0.0.1", "io.sapl.pdp.remote.port=1" }));
    }

    @Test
    @DisplayName("A seal-to key that cannot be read fails the start, so secrets are never sent unsealed by mistake")
    void whenSealToUnreadableThenStartFails(@TempDir Path dir) {
        httpPdp("io.sapl.pdp.remote.seal-to=" + dir.resolve("missing.jwk"))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("A seal-to key that cannot seal fails the start with an explanation that names seal-to")
    void whenSealToKeyCannotSealThenStartFailsNamingSealTo(@TempDir Path dir) throws IOException {
        val keyFile      = dir.resolve("pdp.pub.jwk");
        val withoutKeyId = new OctetKeyPair.Builder(KEY.toPublicJWK()).keyID(null).build();
        Files.writeString(keyFile, withoutKeyId.toJSONString());
        httpPdp("io.sapl.pdp.remote.seal-to=" + keyFile).run(context -> {
            assertThat(context).hasFailed();
            val explanation = explanationOf(requireNonNull(context.getStartupFailure()));
            assertThat(explanation).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RemotePDPAutoConfiguration.ERROR_SEAL_TO_UNUSABLE.formatted(keyFile,
                            requireNonNull(explanation.getCause()).getMessage()));
        });
    }

    // The starter explains the refusal of the client, so its exception is the one
    // right above the root cause.
    private static Throwable explanationOf(Throwable failure) {
        var explanation = failure;
        while (explanation.getCause() != null && explanation.getCause().getCause() != null) {
            explanation = explanation.getCause();
        }
        return explanation;
    }

    private ApplicationContextRunner httpPdp(String... properties) {
        return contextRunner.withPropertyValues("io.sapl.pdp.remote.type=http", httpHost())
                .withPropertyValues(properties);
    }

    private String httpHost() {
        return "io.sapl.pdp.remote.host=http://127.0.0.1:" + pdp.getAddress().getPort();
    }

    private static void decideOnce(ReactivePolicyDecisionPoint remotePdp) {
        remotePdp.decideOnce(SUBSCRIPTION).block(Duration.ofSeconds(5));
    }

    private Value sentSecrets() {
        assertThat(received).hasSize(1);
        return ((ObjectValue) Value.ofJson(received.getFirst())).get("secrets");
    }

    private static Path keyFile(Path dir) throws IOException {
        val keyFile = dir.resolve("pdp.pub.jwk");
        Files.writeString(keyFile, KEY.toPublicJWK().toJSONString());
        return keyFile;
    }
}
