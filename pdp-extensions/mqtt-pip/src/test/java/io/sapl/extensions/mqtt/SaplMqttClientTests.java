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

import com.hivemq.client.mqtt.mqtt5.message.auth.Mqtt5SimpleAuth;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5PayloadFormatIndicator;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.api.test.stream.StreamAssertions;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SaplMqttClient")
class SaplMqttClientTests {

    static Stream<Arguments> publishesAndDecodedValues() {
        return Stream.of(
                arguments("a message larger than the configured limit fails closed to an error value",
                        Mqtt5Publish.builder().topic("sapl/test").payload(new byte[2048]).build(),
                        Value.error(SaplMqttClient.ERROR_PAYLOAD_TOO_LARGE, 1024)),
                arguments("a message within the configured limit is decoded",
                        Mqtt5Publish.builder().topic("sapl/test").payload("hello".getBytes(StandardCharsets.UTF_8))
                                .build(),
                        Value.of("hello")),
                arguments("a message declared as UTF-8 with malformed bytes fails closed to an error value",
                        Mqtt5Publish.builder().topic("sapl/test")
                                .payloadFormatIndicator(Mqtt5PayloadFormatIndicator.UTF_8)
                                .payload(new byte[] { (byte) 0xC3, 0x28 }).build(),
                        Value.error(SaplMqttClient.ERROR_INVALID_UTF8_PAYLOAD)),
                arguments(
                        "a binary message fails closed to an error value", Mqtt5Publish.builder().topic("sapl/test")
                                .payload(new byte[] { (byte) 0xFF, (byte) 0xFE }).build(),
                        Value.error(SaplMqttClient.ERROR_BINARY_PAYLOAD_UNSUPPORTED)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("publishesAndDecodedValues")
    @DisplayName("a message is decoded within the configured limit of 1024 bytes")
    void whenPublishIsDecodedThenValueMatchesPayload(String description, Mqtt5Publish publish, Value expected) {
        assertThat(SaplMqttClient.decodePublish(publish, 1024)).isEqualTo(expected);
    }

    static Stream<Arguments> payloadsAndContentTypes() {
        return Stream.of(arguments("text", "hello".getBytes(StandardCharsets.UTF_8), null, Value.of("hello")),
                arguments("JSON with its content type", """
                        {"a":1}""".getBytes(StandardCharsets.UTF_8), "application/json", Value.of("""
                        {"a":1}""")), arguments("bytes that are no UTF-8", new byte[] { (byte) 0xFF, (byte) 0xFE },
                        null, Value.error(SaplMqttClient.ERROR_BINARY_PAYLOAD_UNSUPPORTED)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("payloadsAndContentTypes")
    @DisplayName("a payload format indicator that is present with the value 0 is read like no indicator")
    void whenPayloadFormatIndicatorIsZeroThenMessageIsReadLikeWithoutIndicator(String description, byte[] payload,
            String contentType, Value expected) {
        val withoutIndicator    = Mqtt5Publish.builder().topic("sapl/test").contentType(contentType).payload(payload)
                .build();
        val withIndicatorOfZero = Mqtt5Publish.builder().topic("sapl/test").contentType(contentType)
                .payloadFormatIndicator(Mqtt5PayloadFormatIndicator.UNSPECIFIED).payload(payload).build();

        assertThat(SaplMqttClient.decodePublish(withIndicatorOfZero, 1024)).isEqualTo(expected)
                .isEqualTo(SaplMqttClient.decodePublish(withoutIndicator, 1024));
    }

    private static AttributeAccessContext ctx() {
        val pipConfig = json("""
                {
                  "defaultServerName": "default",
                  "servers": [
                    { "name": "default", "host": "localhost", "port": 1883 }
                  ]
                }
                """);
        val variables = ObjectValue.builder().put("mqtt", pipConfig).build();
        return new AttributeAccessContext(variables, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
    }

    private static AttributeAccessContext ctxWithMqttConfig(String config) {
        return new AttributeAccessContext(ObjectValue.builder().put("mqtt", json(config)).build(), Value.EMPTY_OBJECT,
                Value.EMPTY_OBJECT);
    }

    private static AttributeAccessContext ctxWithMqttConfigAndSecrets(String config, ObjectValue pdpSecrets) {
        return new AttributeAccessContext(ObjectValue.builder().put("mqtt", json(config)).build(), pdpSecrets,
                Value.EMPTY_OBJECT);
    }

    static Stream<Arguments> rejectedSubscriptions() {
        val topicFilterCountLimited = ctxWithMqttConfig("""
                {
                  "maxTopicFilters": 1,
                  "servers": { "host": "localhost" }
                }
                """);
        val topicFilterBytesLimited = ctxWithMqttConfig("""
                {
                  "maxTopicFilterBytes": 4,
                  "servers": { "host": "localhost" }
                }
                """);
        return Stream.of(
                arguments("a policy-supplied QoS outside 0..2", Value.of("test/qos"), ctx(), Value.of(5),
                        isError(SaplMqttClient.ERROR_INVALID_QOS)),
                arguments("an empty topic array", Value.EMPTY_ARRAY, ctx(), Value.of(0),
                        isError(SaplMqttClient.ERROR_NO_TOPICS)),
                arguments("too many topic filters", Value.ofArray(Value.of("test/one"), Value.of("test/two")),
                        topicFilterCountLimited, Value.of(0), isAnError()),
                arguments("topic filters exceeding the byte limit", Value.of("tests/too-large"),
                        topicFilterBytesLimited, Value.of(0), isAnError()));
    }

    private static Consumer<Value> isError(String message) {
        return value -> assertThat(value).isEqualTo(Value.error(message));
    }

    // The messages of the limits of topic filters are constants of another
    // package.
    private static Consumer<Value> isAnError() {
        return value -> assertThat(value).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedSubscriptions")
    @DisplayName("a rejected subscription yields an error value and never opens a client")
    void whenSubscriptionIsRejectedThenErrorValueAndNoClientOpened(String description, Value topics,
            AttributeAccessContext ctx, Value qos, Consumer<Value> expectedError) {
        val saplMqttClient = new SaplMqttClient(Clock.systemUTC(), new RealTimeScheduler(Clock.systemUTC()));

        try (val stream = saplMqttClient.buildSaplMqttMessageStream(topics, ctx, qos)) {
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(expectedError);
        }

        assertThat(saplMqttClient.cache()).isEmpty();
    }

    @Test
    @DisplayName("a policy-supplied inline broker config object yields an error value and never opens a client or reads a secret")
    void whenPolicySuppliesInlineBrokerConfigThenErrorValueAndNoClientOpened() {
        val saplMqttClient = new SaplMqttClient(Clock.systemUTC(), new RealTimeScheduler(Clock.systemUTC()));
        val inlineBroker   = json("""
                { "host": "attacker.host", "port": 1883, "clientId": "policy-chosen" }
                """);

        try (val stream = saplMqttClient.buildSaplMqttMessageStream(Value.of("test/inline"), ctx(), Value.of(0),
                inlineBroker)) {
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(SaplMqttClient.ERROR_INLINE_BROKER_CONFIG_NOT_ALLOWED));
        }

        assertThat(saplMqttClient.cache()).isEmpty();
    }

    private static String passwordOf(Mqtt5SimpleAuth auth) {
        return auth.getPassword().map(p -> StandardCharsets.UTF_8.decode(p.duplicate()).toString()).orElse("");
    }

    @Nested
    @DisplayName("credential sourcing")
    class CredentialSourcing {

        @Test
        @DisplayName("a password configured in secrets is used as the credential")
        void whenSecretHasPasswordThenItIsUsed() {
            val passwordSecrets = ObjectValue.builder().put("username", Value.of("alice"))
                    .put("password", Value.of("fromSecrets")).build();

            val auth = SaplMqttClient.buildAuth(passwordSecrets);

            assertThat(passwordOf(auth)).isEqualTo("fromSecrets");
        }
    }

    @Nested
    @DisplayName("insecure transport detection")
    class InsecureTransportDetection {

        private static final ObjectValue CREDENTIALS = ObjectValue.builder().put("username", Value.of("alice"))
                .put("password", Value.of("secret")).build();

        private static final ObjectValue CREDENTIAL_SECRETS = ObjectValue.builder().put("mqtt", CREDENTIALS).build();

        static Stream<Arguments> credentialsAndTransports() {
            return Stream.of(arguments("credentials over a plaintext connection", CREDENTIALS, false, true),
                    arguments("credentials over a TLS connection", CREDENTIALS, true, false),
                    arguments("no credentials over a plaintext connection", Value.EMPTY_OBJECT, false, false));
        }

        @MethodSource("credentialsAndTransports")
        @ParameterizedTest(name = "{0} insecure: {3}")
        @DisplayName("only credentials over a plaintext connection are flagged as insecure")
        void whenCredentialsGoOverPlaintextThenTheyAreFlaggedAsInsecure(String description, ObjectValue secrets,
                boolean tlsEnabled, boolean expectedInsecure) {
            val auth = SaplMqttClient.buildAuth(secrets);

            assertThat(SaplMqttClient.carriesCredentialsOverPlaintext(tlsEnabled, auth)).isEqualTo(expectedInsecure);
        }

        @Test
        @DisplayName("plaintext broker credentials fail before a client is opened without explicit opt-in")
        void whenPlaintextCredentialsHaveNoOptInThenErrorValueAndNoClientOpened() {
            val saplMqttClient = new SaplMqttClient(Clock.systemUTC(), new RealTimeScheduler(Clock.systemUTC()));
            val ctx            = ctxWithMqttConfigAndSecrets("""
                    {
                      "servers": {
                        "name": "default",
                        "host": "localhost",
                        "port": 1
                      }
                    }
                    """, CREDENTIAL_SECRETS);

            try (val stream = saplMqttClient.buildSaplMqttMessageStream(Value.of("test/plaintext"), ctx, Value.of(0))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                        v -> assertThat(v).isInstanceOfSatisfying(ErrorValue.class, error -> assertThat(error.message())
                                .isEqualTo(SaplMqttClient.ERROR_INSECURE_CREDENTIAL_TRANSPORT)));
            }

            assertThat(saplMqttClient.cache()).isEmpty();
        }

        @Test
        @DisplayName("plaintext broker credentials with explicit opt-in are allowed to attempt the connection")
        void whenPlaintextCredentialsHaveExplicitOptInThenConnectionAttemptAllowed() {
            val auth = SaplMqttClient.buildAuth(CREDENTIALS);

            assertThatCode(() -> SaplMqttClient.enforceCredentialTransportSecurity(false, true, auth))
                    .doesNotThrowAnyException();
        }
    }
}
