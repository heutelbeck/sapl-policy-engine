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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.containers.GenericContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.sapl.extensions.mqtt.MqttTestUtility.buildMqttPublishMessage;
import static io.sapl.extensions.mqtt.MqttTestUtility.newTlsMosquittoContainer;
import static io.sapl.extensions.mqtt.MqttTestUtility.startPublisher;
import static io.sapl.extensions.mqtt.MqttTestUtility.tlsMaterial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * End-to-end test that the MQTT PIP connects to an MQTT broker over TLS and
 * verifies the certificate of the MQTT broker against the trusted certificates
 * in the secrets of the PDP. The MQTT broker runs a TLS listener (8883) for
 * the PIP and a plaintext listener (1883) for the test publisher. Its
 * certificate is issued by a private authority, which the default trust of the
 * JVM does not hold.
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

    private static final AtomicInteger CLIENT_SEQ      = new AtomicInteger();
    private static final Duration      PATIENCE        = Duration.ofSeconds(30);
    private static final Value         AUTHORITY       = Value.of(tlsMaterial("server.crt"));
    private static final Value         OTHER_AUTHORITY = Value.of(tlsMaterial("other-authority.crt"));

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

    private static ObjectValue trusting(Value trustedCertificates) {
        val secretsOfTheBroker = ObjectValue.builder().put("trustedCertificates", trustedCertificates).build();
        return ObjectValue.builder().put("mqtt", ObjectValue.builder().put("secure", secretsOfTheBroker).build())
                .build();
    }

    private static AttributeAccessContext tlsCtx(ObjectValue furtherBrokerSettings, ObjectValue pdpSecrets) {
        val brokerConfig = ObjectValue.builder().put("name", Value.of("secure")).put("host", Value.of(brokerHost))
                .put("port", Value.of(tlsPort)).put("clientId", Value.of("sapl-tls-" + CLIENT_SEQ.incrementAndGet()))
                .put("tls", Value.TRUE).putAll(furtherBrokerSettings).build();
        val pipConfig    = ObjectValue.builder().put("defaultServerName", Value.of("secure"))
                .put("servers", Value.ofArray(brokerConfig)).build();
        return new AttributeAccessContext(ObjectValue.builder().put("mqtt", pipConfig).build(), pdpSecrets,
                Value.EMPTY_OBJECT);
    }

    @Test
    @DisplayName("a message reaches the PIP over a connection to an MQTT broker whose authority the secrets name as trusted")
    void whenTheAuthorityOfTheMqttBrokerIsTrustedThenMessageArrives() {
        val topic   = "test/tls/trusted";
        val message = buildMqttPublishMessage(topic, "secure-hello", true);

        // Retained, so that the MQTT broker sends it as soon as the subscription
        // over TLS is made and delivery does not race the handshake.
        publisher.publish(message);

        try (val stream = pip.messages(Value.of(topic), tlsCtx(Value.EMPTY_OBJECT, trusting(AUTHORITY)))) {
            // The default response may come before the message, since the handshake
            // takes its time.
            StreamAssertions.assertThat(stream).withinTimeout(PATIENCE).awaitsNextMatching(
                    v -> !(v instanceof UndefinedValue), v -> assertThat(v).isEqualTo(Value.of("secure-hello")));
        }
    }

    static List<Arguments> settingsThatDoNotTrustTheAuthorityOfTheMqttBroker() {
        val authorityInTheConfiguration = ObjectValue.builder().put("trustedCertificates", AUTHORITY).build();
        return List.of(
                arguments("no trusted certificates, so the default trust of the JVM", Value.EMPTY_OBJECT,
                        Value.EMPTY_OBJECT),
                arguments("another authority as the only trusted certificate", Value.EMPTY_OBJECT,
                        trusting(OTHER_AUTHORITY)),
                arguments("the authority in the broker configuration and not in the secrets",
                        authorityInTheConfiguration, Value.EMPTY_OBJECT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("settingsThatDoNotTrustTheAuthorityOfTheMqttBroker")
    @DisplayName("the connection to an MQTT broker whose authority is not trusted is refused and ends the stream with an error")
    void whenTheAuthorityOfTheMqttBrokerIsNotTrustedThenTheStreamEndsWithAnError(String description,
            ObjectValue furtherBrokerSettings, ObjectValue pdpSecrets) {
        val topic = "test/tls/not-trusted";
        publisher.publish(buildMqttPublishMessage(topic, "must-not-arrive", true));

        try (val stream = pip.messages(Value.of(topic), tlsCtx(furtherBrokerSettings, pdpSecrets))) {
            StreamAssertions.assertThat(stream).withinTimeout(PATIENCE)
                    .awaitsNextMatching(v -> !(v instanceof UndefinedValue),
                            v -> assertThat(v).isInstanceOf(ErrorValue.class))
                    .awaitsCompletion();
        }
    }
}
