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
package io.sapl.extensions.mqtt;

import com.hivemq.client.mqtt.mqtt5.Mqtt5BlockingClient;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.api.test.stream.StreamAssertions;
import lombok.val;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.sapl.extensions.mqtt.MqttTestUtility.buildMqttPublishMessage;
import static io.sapl.extensions.mqtt.MqttTestUtility.newTlsMosquittoContainer;
import static io.sapl.extensions.mqtt.MqttTestUtility.startPublisher;
import static io.sapl.extensions.mqtt.MqttTestUtility.tlsMaterial;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end test that the MQTT PIP connects to an MQTT broker over TLS and
 * verifies the certificate of the MQTT broker against the trust store of the
 * JVM. The MQTT broker runs a TLS listener (8883) for the PIP and a plaintext
 * listener (1883) for the test publisher. Its certificate is issued by a
 * private authority, which the default trust store of the JVM does not hold.
 */
@DisplayName("MQTT Policy Information Point over TLS")
class MqttPolicyInformationPointTlsIT {

    @SuppressWarnings("resource")
    static GenericContainer<?>        broker = newTlsMosquittoContainer();
    static String                     brokerHost;
    static volatile int               tlsPort;
    static Mqtt5BlockingClient        publisher;
    static MqttPolicyInformationPoint pip;
    static SaplMqttClient             saplMqttClient;

    private static final AtomicInteger CLIENT_SEQ = new AtomicInteger();
    private static final Duration      PATIENCE   = Duration.ofSeconds(30);
    private static final String        AUTHORITY  = tlsMaterial("server.crt");

    @BeforeAll
    static void setUp() {
        broker.start();
        brokerHost     = broker.getHost();
        tlsPort        = broker.getMappedPort(8883);
        publisher      = startPublisher(brokerHost, broker.getMappedPort(1883));
        saplMqttClient = new SaplMqttClient(Clock.systemUTC(), new RealTimeScheduler(Clock.systemUTC()));
        pip            = new MqttPolicyInformationPoint(saplMqttClient);
    }

    @AfterAll
    static void tearDown() {
        if (publisher != null) {
            publisher.disconnect();
        }
        if (saplMqttClient != null) {
            saplMqttClient.close();
        }
        if (broker != null) {
            broker.stop();
        }
    }

    private static AttributeAccessContext tlsCtx() {
        val brokerConfig = ObjectValue.builder().put("name", Value.of("secure")).put("host", Value.of(brokerHost))
                .put("port", Value.of(tlsPort)).put("clientId", Value.of("sapl-tls-" + CLIENT_SEQ.incrementAndGet()))
                .put("tls", Value.TRUE).build();
        val pipConfig    = ObjectValue.builder().put("defaultServerName", Value.of("secure"))
                .put("servers", Value.ofArray(brokerConfig)).build();
        return new AttributeAccessContext(ObjectValue.builder().put("mqtt", pipConfig).build(), Value.EMPTY_OBJECT,
                Value.EMPTY_OBJECT);
    }

    @Nested
    @DisplayName("with a trust store of the JVM that holds the authority of the MQTT broker")
    class TrustStoreOfTheJvm {

        private static final String TRUST_STORE          = "javax.net.ssl.trustStore";
        private static final String TRUST_STORE_PASSWORD = "javax.net.ssl.trustStorePassword";
        private static final String TRUST_STORE_TYPE     = "javax.net.ssl.trustStoreType";
        private static final String PASSWORD             = "changeit";

        @TempDir
        static Path directory;

        private static final Map<String, String> PROPERTIES_BEFORE = new HashMap<>();

        // The JVM reads its trust store from system properties, so the test stands in
        // for the operator who starts the JVM with them.
        @BeforeAll
        static void trustTheAuthority() throws GeneralSecurityException, IOException {
            val certificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(AUTHORITY.getBytes(StandardCharsets.US_ASCII)));
            val trustStore  = KeyStore.getInstance("PKCS12");
            trustStore.load(null, null);
            trustStore.setCertificateEntry("authority", certificate);
            val file = directory.resolve("trust-store.p12");
            try (val out = Files.newOutputStream(file)) {
                trustStore.store(out, PASSWORD.toCharArray());
            }
            setProperty(TRUST_STORE, file.toString());
            setProperty(TRUST_STORE_PASSWORD, PASSWORD);
            setProperty(TRUST_STORE_TYPE, "PKCS12");
        }

        private static void setProperty(String name, String value) {
            PROPERTIES_BEFORE.put(name, System.setProperty(name, value));
        }

        @AfterAll
        static void restoreTheTrustStore() {
            PROPERTIES_BEFORE.forEach((name, value) -> {
                if (value == null) {
                    System.clearProperty(name);
                } else {
                    System.setProperty(name, value);
                }
            });
        }

        @Test
        @DisplayName("a message reaches the PIP over the connection")
        void whenTheTrustStoreOfTheJvmHoldsTheAuthorityOfTheMqttBrokerThenMessageArrives() {
            val topic   = "test/tls/trusted";
            val message = buildMqttPublishMessage(topic, "secure-hello", true);
            // Retained, so that the MQTT broker sends it as soon as the subscription
            // over TLS is made and delivery does not race the handshake.
            publisher.publish(message);

            try (val stream = pip.messages(Value.of(topic), tlsCtx())) {
                // The default response may come before the message, since the handshake
                // takes its time.
                StreamAssertions.assertThat(stream).withinTimeout(PATIENCE).awaitsNextMatching(
                        v -> !(v instanceof UndefinedValue), v -> assertThat(v).isEqualTo(Value.of("secure-hello")));
            }
        }
    }

    @Test
    @DisplayName("without the authority in the trust store of the JVM the connection is refused and ends the stream with an error")
    void whenTheTrustStoreOfTheJvmDoesNotHoldTheAuthorityThenTheStreamEndsWithAnError() {
        val topic = "test/tls/not-trusted";
        publisher.publish(buildMqttPublishMessage(topic, "must-not-arrive", true));

        try (val stream = pip.messages(Value.of(topic), tlsCtx())) {
            StreamAssertions.assertThat(stream).withinTimeout(PATIENCE)
                    .awaitsNextMatching(v -> !(v instanceof UndefinedValue),
                            v -> assertThat(v).isInstanceOf(ErrorValue.class))
                    .awaitsCompletion();
        }
    }
}
