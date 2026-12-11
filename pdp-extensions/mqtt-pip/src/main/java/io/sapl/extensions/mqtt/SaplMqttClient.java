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

import com.hivemq.client.mqtt.MqttClientSslConfig;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.Mqtt5ClientBuilder;
import com.hivemq.client.mqtt.mqtt5.message.auth.Mqtt5SimpleAuth;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.api.stream.TimeScheduler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.databind.JsonNode;

import java.io.Closeable;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static io.sapl.extensions.mqtt.SharedConnection.messageOf;
import static io.sapl.extensions.mqtt.TrustedCertificates.trustManagerFactory;
import static io.sapl.extensions.mqtt.util.ConfigUtility.getConfigValueOrDefault;
import static io.sapl.extensions.mqtt.util.ConfigUtility.getMqttBrokerConfig;
import static io.sapl.extensions.mqtt.util.ConfigUtility.getQos;
import static io.sapl.extensions.mqtt.util.ConfigUtility.isDefaultServer;
import static io.sapl.extensions.mqtt.util.DefaultResponseUtility.getDefaultResponseConfig;
import static io.sapl.extensions.mqtt.util.DefaultResponseUtility.getDefaultValue;
import static io.sapl.extensions.mqtt.util.PayloadFormatUtility.getContentType;
import static io.sapl.extensions.mqtt.util.PayloadFormatUtility.getPayloadFormatIndicator;
import static io.sapl.extensions.mqtt.util.PayloadFormatUtility.getValueOfJson;
import static io.sapl.extensions.mqtt.util.PayloadFormatUtility.isValidUtf8String;
import static io.sapl.extensions.mqtt.util.SubscriptionUtility.topicFilters;

/**
 * Subscribes to MQTT topics on an MQTT 5 broker and exposes the incoming
 * publish messages as a {@link Stream}{@code <Value>}. Streams whose resolved
 * connection settings are all equal share one connection, which ends with its
 * last stream. After a lost connection the MQTT client connects again and the
 * subscriptions of every stream are made again.
 */
@Slf4j
@RequiredArgsConstructor
public class SaplMqttClient implements Closeable {

    /** Configuration key for the prefix of the MQTT client identifier. */
    public static final String   ENVIRONMENT_CLIENT_ID                = "clientId";
    /** Configuration key permitting plaintext transport for credentials. */
    public static final String   ENVIRONMENT_ALLOW_INSECURE_TRANSPORT = "allowInsecureTransport";
    /** Configuration key for the MQTT broker host. */
    public static final String   ENVIRONMENT_HOST                     = "host";
    /** Configuration key for the MQTT broker port. */
    public static final String   ENVIRONMENT_PORT                     = "port";
    /** Configuration key controlling sentinel emission on reconnect. */
    public static final String   ENVIRONMENT_EMIT_AT_RETRY            = "emitAtRetry";
    /** Configuration key enabling TLS for the broker connection. */
    public static final String   ENVIRONMENT_TLS                      = "tls";
    private static final String  ENVIRONMENT_MAX_PAYLOAD_BYTES        = "maxPayloadBytes";
    private static final String  ENVIRONMENT_MAX_TOPIC_FILTERS        = "maxTopicFilters";
    private static final String  ENVIRONMENT_MAX_TOPIC_FILTER_BYTES   = "maxTopicFilterBytes";
    private static final String  ENVIRONMENT_USERNAME                 = "username";
    private static final String  ENVIRONMENT_SERVER_NAME              = "name";
    private static final String  ENVIRONMENT_QOS                      = "defaultQos";
    private static final String  MQTT                                 = "mqtt";
    private static final String  DEFAULT_CLIENT_ID                    = "mqtt_pip";
    private static final String  DEFAULT_USERNAME                     = "";
    private static final String  DEFAULT_PASSWORD                     = "";
    private static final String  DEFAULT_HOST                         = "localhost";
    private static final int     DEFAULT_PORT                         = 1883;
    private static final int     DEFAULT_MAX_PAYLOAD_BYTES            = 1_048_576;
    private static final int     DEFAULT_MAX_TOPIC_FILTERS            = 32;
    private static final long    DEFAULT_MAX_TOPIC_FILTER_BYTES       = 8_192L;
    private static final int     DEFAULT_QOS                          = 0;
    private static final String  SECRETS_PASSWORD                     = "password";
    private static final String  SECRETS_TRUSTED_CERTIFICATES         = "trustedCertificates";
    private static final boolean DEFAULT_EMIT_AT_RETRY                = false;
    private static final boolean DEFAULT_TLS                          = false;
    private static final boolean DEFAULT_ALLOW_INSECURE_TRANSPORT     = false;
    private static final int     PAYLOAD_FORMAT_UTF8                  = 1;
    private static final String  NO_TRUSTED_CERTIFICATES              = "";
    private static final String  TRUSTED_CERTIFICATES_NO_TEXT         = "no text";

    private static final Duration DISCONNECT_TIMEOUT = Duration.ofSeconds(5L);

    static final String ERROR_BINARY_PAYLOAD_UNSUPPORTED         = "MQTT binary payloads are not supported. Publish UTF-8 text, JSON, or encode binary data before publishing.";
    static final String ERROR_CREDENTIALS_INVALID                = "The MQTT user name and password must each be at most 65535 UTF-8 bytes, and the user name without null characters.";
    static final String ERROR_CREDENTIAL_FINGERPRINT_UNAVAILABLE = "SHA-256 is required to fingerprint MQTT credentials.";
    static final String ERROR_INLINE_BROKER_CONFIG_NOT_ALLOWED   = "A policy may only select an mqtt broker by name or use the default. Supplying an inline broker configuration object is not permitted.";
    static final String ERROR_INSECURE_CREDENTIAL_TRANSPORT      = "Refusing to send MQTT broker credentials over a plaintext connection. Enable tls, or explicitly accept the risk with allowInsecureTransport.";
    static final String ERROR_INVALID_QOS                        = "Invalid MQTT QoS: must be 0, 1, or 2.";
    static final String ERROR_INVALID_UTF8_PAYLOAD               = "MQTT message declared UTF-8 payload but contains malformed UTF-8.";
    static final String ERROR_MAX_PAYLOAD_BYTES_NOT_POSITIVE     = "MQTT maxPayloadBytes must be positive.";
    static final String ERROR_NO_TOPICS                          = "MQTT subscription requires at least one topic.";
    static final String ERROR_PAYLOAD_TOO_LARGE                  = "MQTT message exceeded the configured limit of %d bytes.";
    static final String WARN_INSECURE_CREDENTIAL_TRANSPORT       = "Sending MQTT broker credentials over a plaintext connection because allowInsecureTransport is set. A network attacker can capture the credential. Do not use in production.";

    // Guards the single runtime warning about credentials being sent over
    // plaintext, so the insecure transport is observable without log flooding.
    private static final AtomicBoolean INSECURE_CREDENTIALS_WARNED = new AtomicBoolean(false);

    // Keyed on every resolved setting of a connection, so that streams share a
    // connection only if they reach the same MQTT broker in the same way with the
    // same credentials.
    private final ConcurrentHashMap<ConnectionSettings, SharedConnection> connections = new ConcurrentHashMap<>();

    private final Clock         clock;
    private final TimeScheduler scheduler;

    // Package-private view of the shared connections for tests.
    ConcurrentHashMap<ConnectionSettings, SharedConnection> cache() {
        return connections;
    }

    /**
     * Subscribes to the topics on the default MQTT broker with the quality of
     * service of the configuration.
     *
     * @param topic a topic or an array of topics to subscribe to
     * @param ctx the context of the attribute access with the variables and the
     * secrets of the PDP
     * @return the stream of the messages published on the topics, or of an error
     */
    public Stream<Value> buildSaplMqttMessageStream(Value topic, AttributeAccessContext ctx) {
        return buildSaplMqttMessageStream(topic, ctx, null, Value.UNDEFINED);
    }

    /**
     * Subscribes to the topics on the default MQTT broker with the given
     * quality of service.
     *
     * @param topic a topic or an array of topics to subscribe to
     * @param ctx the context of the attribute access with the variables and the
     * secrets of the PDP
     * @param qos the quality of service of the subscriptions, 0, 1 or 2
     * @return the stream of the messages published on the topics, or of an error
     */
    public Stream<Value> buildSaplMqttMessageStream(Value topic, AttributeAccessContext ctx, Value qos) {
        return buildSaplMqttMessageStream(topic, ctx, qos, Value.UNDEFINED);
    }

    /**
     * Subscribes to the topics on the MQTT broker the selector names with the
     * given quality of service.
     *
     * @param topic a topic or an array of topics to subscribe to
     * @param ctx the context of the attribute access with the variables and the
     * secrets of the PDP
     * @param qos the quality of service of the subscriptions, 0, 1 or 2, or null
     * for the default of the configuration
     * @param brokerSelector the name of a configured MQTT broker, or undefined
     * for the default MQTT broker
     * @return the stream of the messages published on the topics, or of an error
     */
    public Stream<Value> buildSaplMqttMessageStream(Value topic, AttributeAccessContext ctx, Value qos,
            Value brokerSelector) {
        try {
            // Policy may select a broker only by name or default. An inline object could
            // pair a secret with a policy-chosen host.
            if (brokerSelector instanceof ObjectValue) {
                return Streams.error(ERROR_INLINE_BROKER_CONFIG_NOT_ALLOWED);
            }
            val variables    = ctx.variables();
            val pdpSecrets   = ctx.pdpSecrets().expose();
            val pipConfig    = resolvePipConfig(variables);
            val brokerConfig = getMqttBrokerConfig(pipConfig, brokerSelector);
            val effectiveQos = getQos(
                    qos != null ? qos : Value.of(getConfigValueOrDefault(pipConfig, ENVIRONMENT_QOS, DEFAULT_QOS)));
            // A policy-supplied QoS outside 0..2 yields a null MqttQos. Fail with
            // an error value instead of opening a subscription that would later
            // throw on the worker thread and hang the consumer.
            if (effectiveQos == null) {
                return Streams.error(ERROR_INVALID_QOS);
            }
            val maxTopicFilters = getConfigValueOrDefault(pipConfig, ENVIRONMENT_MAX_TOPIC_FILTERS,
                    DEFAULT_MAX_TOPIC_FILTERS);
            val maxTopicBytes   = getConfigValueOrDefault(pipConfig, ENVIRONMENT_MAX_TOPIC_FILTER_BYTES,
                    DEFAULT_MAX_TOPIC_FILTER_BYTES);
            val filters         = topicFilters(topic, maxTopicFilters, maxTopicBytes);
            // No topics means nothing to subscribe. Fail closed instead of opening
            // an authenticated connection with zero subscriptions.
            if (filters.isEmpty()) {
                return Streams.error(ERROR_NO_TOPICS);
            }
            val defaultResponseConfig = getDefaultResponseConfig(pipConfig, brokerSelector);
            val defaultValue          = getDefaultValue(defaultResponseConfig);
            val timeoutMs             = defaultResponseConfig.getDefaultResponseTimeoutMillis();
            val emitAtRetry           = getConfigValueOrDefault(pipConfig, ENVIRONMENT_EMIT_AT_RETRY,
                    DEFAULT_EMIT_AT_RETRY);
            val maxPayloadBytes       = getConfigValueOrDefault(pipConfig, ENVIRONMENT_MAX_PAYLOAD_BYTES,
                    DEFAULT_MAX_PAYLOAD_BYTES);
            if (maxPayloadBytes <= 0) {
                return Streams.error(ERROR_MAX_PAYLOAD_BYTES_NOT_POSITIVE);
            }
            val mqttSecrets = resolveMqttSecrets(pipConfig, brokerConfig, pdpSecrets);
            val settings    = connectionSettings(brokerConfig, pipConfig, mqttSecrets, maxPayloadBytes);
            return openStream(settings, () -> buildConnection(settings, mqttSecrets), filters, effectiveQos,
                    emitAtRetry, defaultValue, timeoutMs);
        } catch (RuntimeException e) {
            return Streams.error(messageOf(e));
        }
    }

    private Stream<Value> openStream(ConnectionSettings settings, Supplier<SharedConnection> opener,
            List<MqttTopicFilter> filters, MqttQos qos, boolean emitAtRetry, Value defaultValue, long timeoutMs) {
        return Streams.fromCallback((emit, complete) -> {
            val member = new ConnectionMember(filters, qos, emitAtRetry, clock.instant(), emit, complete);
            // Throws if the settings open no connection, before a timer is set.
            val connection = join(settings, opener, member);
            if (timeoutMs > 0L) {
                member.answerWithoutMessageAt(clock.instant().plusMillis(timeoutMs), defaultValue, scheduler);
            }
            return () -> connection.leave(member);
        });
    }

    // Puts the stream on the connection with its settings. A connection is opened
    // only if there is none that takes the stream, so the credentials and the
    // trusted certificates are read once for a connection and not for a stream that
    // joins it. Opening reads no file and waits for nothing, so it is done within
    // the atomic map operation. Settings that open no connection throw out of it
    // and leave the map as it was.
    private SharedConnection join(ConnectionSettings settings, Supplier<SharedConnection> opener,
            ConnectionMember member) {
        val connection = connections.compute(settings, (key, existing) -> {
            if (existing != null && existing.admit(member)) {
                return existing;
            }
            val opened = opener.get();
            opened.admit(member);
            return opened;
        });
        connection.membersChanged();
        return connection;
    }

    // Resolves every setting of a connection, each from the broker configuration
    // first and from the configuration of the policy information point second.
    private static ConnectionSettings connectionSettings(JsonNode brokerConfig, JsonNode pipConfig,
            ObjectValue mqttSecrets, int maxPayloadBytes) {
        val host                   = getConfigValueOrDefault(brokerConfig, ENVIRONMENT_HOST,
                getConfigValueOrDefault(pipConfig, ENVIRONMENT_HOST, DEFAULT_HOST));
        val port                   = getConfigValueOrDefault(brokerConfig, ENVIRONMENT_PORT,
                getConfigValueOrDefault(pipConfig, ENVIRONMENT_PORT, DEFAULT_PORT));
        val clientId               = getConfigValueOrDefault(brokerConfig, ENVIRONMENT_CLIENT_ID,
                getConfigValueOrDefault(pipConfig, ENVIRONMENT_CLIENT_ID, (String) null));
        val tls                    = getConfigValueOrDefault(brokerConfig, ENVIRONMENT_TLS,
                getConfigValueOrDefault(pipConfig, ENVIRONMENT_TLS, DEFAULT_TLS));
        val allowInsecureTransport = getConfigValueOrDefault(brokerConfig, ENVIRONMENT_ALLOW_INSECURE_TRANSPORT,
                getConfigValueOrDefault(pipConfig, ENVIRONMENT_ALLOW_INSECURE_TRANSPORT,
                        DEFAULT_ALLOW_INSECURE_TRANSPORT));
        return new ConnectionSettings(host, port, clientId, tls, trustedCertificatesFingerprint(mqttSecrets),
                allowInsecureTransport, credentialFingerprint(mqttSecrets), maxPayloadBytes);
    }

    // Neither marker is a fingerprint, which is 64 hexadecimal digits.
    private static String trustedCertificatesFingerprint(ObjectValue mqttSecrets) {
        val trustedCertificates = mqttSecrets.get(SECRETS_TRUSTED_CERTIFICATES);
        if (trustedCertificates == null) {
            return NO_TRUSTED_CERTIFICATES;
        }
        if (trustedCertificates instanceof TextValue(var pem)) {
            return fingerprint(pem);
        }
        return TRUSTED_CERTIFICATES_NO_TEXT;
    }

    // Read from the secrets of the PDP only, null if they hold none.
    private static String credentialFingerprint(ObjectValue mqttSecrets) {
        return fingerprint(textOrDefault(mqttSecrets, ENVIRONMENT_USERNAME, DEFAULT_USERNAME),
                textOrDefault(mqttSecrets, SECRETS_PASSWORD, DEFAULT_PASSWORD));
    }

    // The settings of a connection hold no secret in the clear.
    private static String fingerprint(String secret, String... furtherSecrets) {
        try {
            val digest = MessageDigest.getInstance("SHA-256");
            digest.update(secret.getBytes(StandardCharsets.UTF_8));
            for (val further : furtherSecrets) {
                digest.update((byte) 0);
                digest.update(further.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(ERROR_CREDENTIAL_FINGERPRINT_UNAVAILABLE, e);
        }
    }

    private SharedConnection buildConnection(ConnectionSettings settings, ObjectValue mqttSecrets) {
        val                configuredClientId = settings.clientId();
        val                prefix             = configuredClientId == null ? DEFAULT_CLIENT_ID : configuredClientId;
        val                clientId           = prefix + "-" + UUID.randomUUID();
        Mqtt5ClientBuilder builder            = Mqtt5Client.builder().identifier(clientId)
                .serverAddress(InetSocketAddress.createUnresolved(settings.host(), settings.port()))
                .automaticReconnectWithDefaultConfig();
        if (settings.tls()) {
            builder = applyTls(builder, mqttSecrets.get(SECRETS_TRUSTED_CERTIFICATES));
        }
        val auth = buildAuth(mqttSecrets);
        enforceCredentialTransportSecurity(settings.tls(), settings.allowInsecureTransport(), auth);
        return new SharedConnection(settings, clientId, builder.simpleAuth(auth),
                publish -> decodePublish(publish, settings.maxPayloadBytes()), connections, clock, scheduler);
    }

    // True when credentials (a username or a password) are present but the
    // connection is unencrypted, so the credentials would be sent in cleartext.
    static boolean carriesCredentialsOverPlaintext(boolean tlsEnabled, Mqtt5SimpleAuth auth) {
        if (tlsEnabled) {
            return false;
        }
        val hasUsername = auth.getUsername().map(u -> !u.toString().isEmpty()).orElse(false);
        val hasPassword = auth.getPassword().map(p -> p.remaining() > 0).orElse(false);
        return hasUsername || hasPassword;
    }

    static void enforceCredentialTransportSecurity(boolean tlsEnabled, boolean allowInsecureTransport,
            Mqtt5SimpleAuth auth) {
        if (!carriesCredentialsOverPlaintext(tlsEnabled, auth)) {
            return;
        }
        if (!allowInsecureTransport) {
            throw new IllegalArgumentException(ERROR_INSECURE_CREDENTIAL_TRANSPORT);
        }
        if (INSECURE_CREDENTIALS_WARNED.compareAndSet(false, true)) {
            log.warn(WARN_INSECURE_CREDENTIAL_TRANSPORT);
        }
    }

    // With trusted certificates in the secrets only these are trusted. Without,
    // the MQTT broker is verified against the default trust of the JVM.
    private static Mqtt5ClientBuilder applyTls(Mqtt5ClientBuilder builder, Value trustedCertificates) {
        if (trustedCertificates == null) {
            return builder.sslWithDefaultConfig();
        }
        return builder.sslConfig(
                MqttClientSslConfig.builder().trustManagerFactory(trustManagerFactory(trustedCertificates)).build());
    }

    // Credentials are sourced exclusively from the resolved secrets object.
    // A password is never read from the (potentially policy-controlled)
    // broker configuration, so an inline config cannot inject credentials.
    static Mqtt5SimpleAuth buildAuth(ObjectValue mqttSecrets) {
        val username = textOrDefault(mqttSecrets, ENVIRONMENT_USERNAME, DEFAULT_USERNAME);
        val password = textOrDefault(mqttSecrets, SECRETS_PASSWORD, DEFAULT_PASSWORD).getBytes(StandardCharsets.UTF_8);
        return simpleAuth(username, password)
                .orElseThrow(() -> new IllegalArgumentException(ERROR_CREDENTIALS_INVALID));
    }

    private static String textOrDefault(ObjectValue mqttSecrets, String key, String defaultText) {
        return mqttSecrets.get(key) instanceof TextValue(var text) ? text : defaultText;
    }

    // Empty if the MQTT client refuses a credential. Its message repeats the user
    // name, so neither it nor the exception that carries it is passed on.
    private static Optional<Mqtt5SimpleAuth> simpleAuth(String username, byte[] password) {
        try {
            return Optional.of(Mqtt5SimpleAuth.builder().username(username).password(password).build());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // The secrets of a server stand under its name. What stands directly under
    // the secrets of MQTT counts for the default server only, so that a policy
    // that selects another server by name does not send them there.
    private static ObjectValue resolveMqttSecrets(JsonNode pipConfig, JsonNode brokerConfig, ObjectValue pdpSecrets) {
        if (pdpSecrets == null || pdpSecrets.isEmpty()) {
            return Value.EMPTY_OBJECT;
        }
        val mqttSecretsValue = pdpSecrets.get(MQTT);
        if (!(mqttSecretsValue instanceof ObjectValue mqttSecrets)) {
            return Value.EMPTY_OBJECT;
        }
        if (brokerConfig != null && brokerConfig.has(ENVIRONMENT_SERVER_NAME)) {
            val brokerName      = brokerConfig.get(ENVIRONMENT_SERVER_NAME).asString();
            val perBrokerSecret = mqttSecrets.get(brokerName);
            if (perBrokerSecret instanceof ObjectValue perBrokerSecrets) {
                return perBrokerSecrets;
            }
        }
        if (isDefaultServer(pipConfig, brokerConfig)
                && (mqttSecrets.containsKey(ENVIRONMENT_USERNAME) || mqttSecrets.containsKey(SECRETS_PASSWORD)
                        || mqttSecrets.containsKey(SECRETS_TRUSTED_CERTIFICATES))) {
            return mqttSecrets;
        }
        return Value.EMPTY_OBJECT;
    }

    static Value decodePublish(Mqtt5Publish publishMessage, int maxPayloadBytes) {
        val payload = publishMessage.getPayloadAsBytes();
        if (payload.length > maxPayloadBytes) {
            return Value.error(ERROR_PAYLOAD_TOO_LARGE.formatted(maxPayloadBytes));
        }
        // An indicator of 0 says what no indicator says: the format is unspecified.
        if (getPayloadFormatIndicator(publishMessage) == PAYLOAD_FORMAT_UTF8) {
            if ("application/json".equals(getContentType(publishMessage))) {
                return getValueOfJson(publishMessage);
            }
            if (!isValidUtf8String(payload)) {
                return Value.error(ERROR_INVALID_UTF8_PAYLOAD);
            }
            return Value.of(new String(payload, StandardCharsets.UTF_8));
        }
        if (isValidUtf8String(payload)) {
            return Value.of(new String(payload, StandardCharsets.UTF_8));
        }
        return Value.error(ERROR_BINARY_PAYLOAD_UNSUPPORTED);
    }

    private static JsonNode resolvePipConfig(ObjectValue variables) {
        val raw = variables.get(MQTT);
        if (raw == null || raw instanceof UndefinedValue) {
            return null;
        }
        return ValueJsonMarshaller.toJsonNode(raw);
    }

    @Override
    public void close() {
        for (val connection : List.copyOf(connections.values())) {
            try {
                connection.shutDown().get(DISCONNECT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                log.debug("Error disconnecting an MQTT client: {}", messageOf(e));
            }
        }
    }

    /**
     * Static factory using the system clock and a real
     * {@link RealTimeScheduler}. It is intended for production wiring outside
     * of tests.
     */
    public static SaplMqttClient withDefaults() {
        return new SaplMqttClient(Clock.systemUTC(), new RealTimeScheduler(Clock.systemUTC()));
    }
}
