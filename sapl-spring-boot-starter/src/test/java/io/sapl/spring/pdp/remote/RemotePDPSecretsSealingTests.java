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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

    private static final OctetKeyPair KEY     = SecretSealing.generateRecipientKey();
    private static final ObjectValue  SECRETS = ObjectValue.builder().put("apiKey", Value.of("x")).build();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RemotePDPAutoConfiguration.class)).withPropertyValues(
                    "io.sapl.pdp.remote.enabled=true", "io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.key=aKey",
                    "io.sapl.pdp.remote.secret=aSecret", "io.sapl.pdp.remote.allow-insecure-http=true");

    @Test
    @DisplayName("With seal-to the secrets of a subscription reach the remote PDP sealed to its key")
    void whenSealToThenSecretsReachThePdpSealed(@TempDir Path dir) throws IOException {
        val keyFile = dir.resolve("pdp.pub.jwk");
        Files.writeString(keyFile, KEY.toPublicJWK().toJSONString());
        val received = new AtomicReference<String>();
        val server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            val answer = "{\"decision\":\"PERMIT\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        try {
            contextRunner
                    .withPropertyValues("io.sapl.pdp.remote.host=http://127.0.0.1:" + server.getAddress().getPort(),
                            "io.sapl.pdp.remote.seal-to=" + keyFile)
                    .run(context -> {
                        context.getBean(ReactivePolicyDecisionPoint.class)
                                .decideOnce(new AuthorizationSubscription(Value.of("s"), Value.of("a"), Value.of("r"),
                                        Value.NULL, SECRETS))
                                .block(Duration.ofSeconds(5));
                        val sent = ((ObjectValue) Value.ofJson(received.get())).get("secrets");
                        assertThat(ValueSealer.hasSealedShape(sent)).isTrue();
                        assertThat(ValueSealer.unseal(KEY, sent)).isEqualTo(SECRETS);
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A seal-to key that cannot be read fails the start, so secrets are never sent unsealed by mistake")
    void whenSealToUnreadableThenStartFails(@TempDir Path dir) {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.host=http://127.0.0.1:1",
                        "io.sapl.pdp.remote.seal-to=" + dir.resolve("missing.jwk"))
                .run(context -> assertThat(context).hasFailed());
    }
}
