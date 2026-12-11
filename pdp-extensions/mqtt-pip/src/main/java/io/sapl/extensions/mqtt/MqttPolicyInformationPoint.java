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

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import lombok.RequiredArgsConstructor;

/**
 * Policy Information Point for subscribing to MQTT topics and receiving
 * messages
 * from MQTT brokers.
 */
@RequiredArgsConstructor
@PolicyInformationPoint(name = MqttPolicyInformationPoint.NAME, description = MqttPolicyInformationPoint.DESCRIPTION, pipDocumentation = MqttPolicyInformationPoint.DOCUMENTATION)
public class MqttPolicyInformationPoint {

    static final String NAME          = "mqtt";
    static final String DESCRIPTION   = "Policy Information Point for subscribing to MQTT topics.";
    static final String DOCUMENTATION = """
            This Policy Information Point subscribes to MQTT topics and returns messages from
            MQTT brokers as a reactive stream of attribute values.

            ## Attribute Invocation

            The `mqtt.messages` attribute accepts up to three parameters:

            | Policy syntax | Meaning |
            |---|---|
            | `topic.<mqtt.messages>` | Subscribe with QoS 0, using the default broker. |
            | `topic.<mqtt.messages(qos)>` | Subscribe with the given QoS level, using the default broker. |
            | `topic.<mqtt.messages(qos, "staging")>` | Subscribe with the given QoS, selecting the broker named `"staging"` from the `servers` array. |

            A policy selects a broker only by name or uses the default. A policy may not
            supply an inline broker configuration object.

            The topic can be a single topic string or an array of topic strings.

            ## Quality of Service Levels

            MQTT QoS levels determine message delivery guarantees:
            * QoS 0: At most once. Fire and forget, no acknowledgment
            * QoS 1: At least once. Acknowledged delivery, possible duplicates
            * QoS 2: Exactly once. Assured delivery, no duplicates

            ## Broker Configuration

            Configure the PIP through the `variables.mqtt` PDP variable in `pdp.json`.

            Top-level `variables.mqtt` settings:
            * `servers`: A single broker configuration object, or an array of named broker
              configuration objects for multi-broker setups
            * `allowInsecureTransport`: Allow broker credentials over plaintext MQTT when set to
              `true` (defaults to `false`). Prefer `tls: true` for credentialed broker connections.
            * `defaultServerName`: The `name` of the broker to use when no broker is
              specified in the policy (defaults to `"default"`)
            * `defaultQos`: The QoS level of `topic.<mqtt.messages>` (defaults to 0)
            * `defaultResponse`: Response when no messages arrive before timeout, either
              `"undefined"` or `"error"` (defaults to `"undefined"`)
            * `defaultResponseTimeoutMillis`: Timeout in milliseconds before emitting the default
              response (defaults to 2000). Zero or less emits no default response.
            * `emitAtRetry`: Emit `undefined` whenever the connection is lost or an attempt to
              connect fails, either `true` or `false` (defaults to `false`)
            * `maxPayloadBytes`: Maximum incoming message payload in bytes (defaults to 1048576). Must
              be positive. The PIP announces a Maximum Packet Size of this limit plus 262177 bytes
              for the rest of a message to the MQTT broker. The MQTT broker drops a message that
              needs a larger packet, so the attribute gets no value and no error for it. A message
              that fits the packet with a payload above the limit fails closed to an error value
              rather than being decoded. Connections are shared only between invocations with the
              same limit.
            * `maxTopicFilters`: Maximum number of topic filters accepted per subscription
              (defaults to 32).
            * `maxTopicFilterBytes`: Maximum total UTF-8 bytes across all topic filters accepted
              per subscription (defaults to 8192).
            * `tls`: Encrypt the connection to the MQTT broker with TLS when set to `true`
              (defaults to `false`). The certificate of the MQTT broker is then verified, see
              Trusted Certificates below.

            Each broker configuration object contains:
            * `name`: Broker identifier used for broker selection and secrets matching (see below)
            * `host`: Hostname or IP address of the MQTT broker (defaults to `"localhost"`)
            * `port`: Port number of the MQTT broker (defaults to 1883)
            * `clientId`: Prefix of the client identifier of a connection (defaults to `mqtt_pip`).
              Every connection adds a random part to it, so that several PDPs with the same
              configuration can connect to one MQTT broker.
            * `allowInsecureTransport`: Broker-level override for plaintext credential transport
            * `tls`: Broker-level override for the encryption of the connection
            * `defaultResponse`, `defaultResponseTimeoutMillis`: Broker-level overrides of the default
              response

            The settings `host`, `port`, `clientId`, `tls`, `allowInsecureTransport`,
            `defaultResponse` and `defaultResponseTimeoutMillis` are read from the selected broker
            configuration object first and from `variables.mqtt` second. All other settings are
            read from `variables.mqtt` only. The connection speaks MQTT 5.

            Example `pdp.json` with two named brokers:
            ```json
            {
              "variables": {
                "mqtt": {
                  "defaultServerName": "production",
                  "maxTopicFilters": 32,
                  "maxTopicFilterBytes": 8192,
                  "servers": [
                    {
                      "name": "production",
                      "host": "mqtt.example.com",
                      "port": 1883,
                      "clientId": "sapl-prod"
                    },
                    {
                      "name": "staging",
                      "host": "mqtt-staging.example.com",
                      "port": 1883,
                      "clientId": "sapl-staging"
                    }
                  ]
                }
              }
            }
            ```

            ## Broker Selection

            When the policy does not specify a broker (e.g. `topic.<mqtt.messages>`):
            1. The PDP reads `defaultServerName` from `variables.mqtt`.
               If not set, the default name is `"default"`.
            2. The `servers` array is searched for a broker whose `name` matches.
            3. If `servers` is a single object (not an array), it is used directly
               without name matching.

            When the policy specifies a broker name (e.g. `topic.<mqtt.messages(1, "staging")>`):
            1. The `servers` array is searched for a broker whose `name` matches `"staging"`.
               If `servers` is a single object, it is used when its `name` matches.
            2. If no match is found, an error is returned.

            A policy may only select a broker by name or use the default. Supplying an inline
            broker configuration object from a policy is rejected with an error value.

            ## Secrets Configuration

            Broker credentials are sourced exclusively from the `secrets` section in `pdp.json`.
            They are never read from broker configuration objects or policy parameters.
            When credentials are configured, broker connections require `tls: true` by default.
            Plaintext credential transport is rejected unless `variables.mqtt.allowInsecureTransport`
            or the selected broker's `allowInsecureTransport` is explicitly set to `true`.

            The broker `name` field is the join key between the broker configuration and the
            secrets. For a broker with `"name": "staging"`, the PDP looks up
            `secrets.mqtt.staging` for that broker's credentials.

            Credential resolution order:
            1. **Per-broker secrets**: If the resolved broker config has a `name` field, look
               for `secrets.mqtt.<name>` (e.g. `secrets.mqtt.production`).
            2. **Flat secrets**: If no per-broker match and the broker is the default server,
               check whether `secrets.mqtt` directly contains `username`, `password` or
               `trustedCertificates` fields.
            3. **Anonymous**: If no secrets are found at all, connect with empty credentials.

            The default server is the single object of `servers`, or the entry of the `servers`
            array whose `name` equals `defaultServerName` (`"default"` if not set). Flat secrets
            are never used for any other broker, also if a policy selects it by name. Such a
            broker reads only `secrets.mqtt.<name>`. The same holds for `trustedCertificates`.

            Multi-broker secrets example:
            ```json
            {
              "secrets": {
                "mqtt": {
                  "production": { "username": "prod-user", "password": "prod-secret" },
                  "staging": { "username": "staging-user", "password": "staging-secret" }
                }
              }
            }
            ```

            Single-broker or flat secrets example (used for the default server when no per-broker
            key matches):
            ```json
            {
              "secrets": {
                "mqtt": { "username": "sapl-user", "password": "secure-password" }
              }
            }
            ```

            ## Trusted Certificates

            With `tls` set to `true` the certificate of the MQTT broker is verified. The
            certificates to trust stand as PEM text under `trustedCertificates` in the secrets of
            the MQTT broker, in the same object as its credentials. They are read from the
            `secrets` section only, never from `variables.mqtt` or policy parameters.

            * If `trustedCertificates` is set, only these certificates are trusted for that MQTT
              broker.
            * If `trustedCertificates` is not set, the default trust of the JVM applies.
            * The value must be a text of one or more PEM blocks of the type `CERTIFICATE` with
              nothing but whitespace around them, of at most 1048576 bytes. Any other value gives
              an error value and no connection is opened.
            * Without `tls` the trusted certificates are not used.

            Example with an MQTT broker whose certificate a private authority issued:
            ```json
            {
              "variables": {
                "mqtt": {
                  "servers": { "name": "production", "host": "mqtt.example.com", "port": 8883, "tls": true }
                }
              },
              "secrets": {
                "mqtt": {
                  "production": {
                    "username": "prod-user",
                    "password": "prod-secret",
                    "trustedCertificates": "-----BEGIN CERTIFICATE-----\\nMIIB...\\n-----END CERTIFICATE-----\\n"
                  }
                }
              }
            }
            ```

            ## Complete pdp.json Example

            ```json
            {
              "variables": {
                "mqtt": {
                  "defaultServerName": "production",
                  "maxTopicFilters": 32,
                  "maxTopicFilterBytes": 8192,
                  "servers": [
                    { "name": "production", "host": "mqtt.example.com", "port": 1883, "clientId": "sapl-prod" },
                    { "name": "staging", "host": "mqtt-staging.example.com", "port": 1883, "clientId": "sapl-staging" }
                  ]
                }
              },
              "secrets": {
                "mqtt": {
                  "production": { "username": "prod-user", "password": "prod-secret" },
                  "staging": { "username": "staging-user", "password": "staging-secret" }
                }
              }
            }
            ```

            With this configuration:
            * `"sensors/#".<mqtt.messages>` connects to `mqtt.example.com` as `prod-user`
              (default broker is `"production"`).
            * `"sensors/#".<mqtt.messages(1, "staging")>` connects to `mqtt-staging.example.com`
              as `staging-user`.

            The broker connections of this example are plaintext, so the credentials are rejected
            unless `tls` or `allowInsecureTransport` is set.

            ## Message Format

            Received messages are automatically converted based on their MQTT payload format:
            * Messages with the UTF-8 payload format indicator and the content type
              `application/json` are parsed as JSON values
            * UTF-8 encoded text messages are returned as text values
            * Binary payloads are rejected with an error value. Publish text, JSON, or an explicit
              encoded string

            ## Topic Wildcards

            The PIP supports MQTT topic wildcards for flexible subscriptions:
            * `+`: Single-level wildcard (matches one topic level)
            * `#`: Multi-level wildcard (matches zero or more topic levels, must be last)

            Examples:
            * `sensors/+/temperature` matches `sensors/room1/temperature` and `sensors/room2/temperature`
            * `building/#` matches `building/floor1/room1` and `building/floor2/room3/sensor5`

            ## Reconnection Behavior

            The PIP automatically handles broker reconnection in case of connection loss.
            When reconnection occurs, the PIP re-subscribes to all active topics and continues
            emitting messages.
            """;

    private final SaplMqttClient saplMqttClient;

    /**
     * Subscribes to MQTT topics and emits received messages as a reactive stream.
     * Uses QoS level 0 (at most once) by default.
     *
     * @param topic A topic string or array of topic strings to subscribe to.
     * @param ctx the attribute access context containing {@code variables.mqtt} and
     * {@code secrets.mqtt}.
     * @return A reactive stream of messages from the subscribed topics.
     */
    @Attribute(name = "messages", docs = """
            Subscribes to MQTT topics and emits messages as they arrive. Uses QoS level 0
            (at most once) by default.

            Accepts a single topic string or an array of topic strings. MQTT wildcards work
            in topic filters.

            Topic arrays are bounded by `variables.mqtt.maxTopicFilters`. The total
            UTF-8 bytes across all topic filters are bounded by
            `variables.mqtt.maxTopicFilterBytes`. If either limit is exceeded, the PIP
            returns an error value before opening a broker subscription.

            Example with single topic:
            ```sapl
            policy "single_temperature_sensor"
            permit
              "home/livingroom/temperature".<mqtt.messages>.celsius > 22.0;
            ```

            Example with multiple topics:
            ```sapl
            policy "multiple_sensors"
            permit
              var topics = ["sensors/temperature", "sensors/humidity"];
              topics.<mqtt.messages> != undefined;
            ```

            Example with single-level wildcard:
            ```sapl
            policy "all_room_temperatures"
            permit
              "building/+/temperature".<mqtt.messages>.value > 25.0;
            ```

            Example with multi-level wildcard:
            ```sapl
            policy "all_building_sensors"
            permit
              "building/#".<mqtt.messages>.alert == true;
            ```
            """)
    public Stream<Value> messages(Value topic, AttributeAccessContext ctx) {
        return saplMqttClient.buildSaplMqttMessageStream(topic, ctx);
    }

    /**
     * Subscribes to MQTT topics with a specified Quality of Service level and emits
     * received messages as a reactive stream.
     *
     * @param topic A topic string or array of topic strings to subscribe to.
     * @param ctx the attribute access context containing {@code variables.mqtt} and
     * {@code secrets.mqtt}.
     * @param qos The Quality of Service level (0, 1, or 2).
     * @return A reactive stream of messages from the subscribed topics.
     */
    @Attribute(name = "messages", docs = """
            Subscribes to MQTT topics with a specified Quality of Service level.

            QoS levels and their trade-offs:
            * QoS 0: At most once. Fastest but may lose messages
            * QoS 1: At least once. Acknowledged delivery, may receive duplicates
            * QoS 2: Exactly once. Slowest but guaranteed

            Accepts a single topic string or an array of topic strings. Topic arrays are
            bounded by `variables.mqtt.maxTopicFilters`. The total UTF-8 bytes across all
            topic filters are bounded by `variables.mqtt.maxTopicFilterBytes`. If either
            limit is exceeded, the PIP returns an error value before opening a broker
            subscription.

            Example with QoS 1 for reliable monitoring:
            ```sapl
            policy "critical_alarm_monitoring"
            permit
              "alarms/critical".<mqtt.messages(1)>.severity == "HIGH";
            ```

            Example with QoS 2 for command processing:
            ```sapl
            policy "device_command_processing"
            permit
              var commandTopics = ["device/shutdown", "device/restart"];
              commandTopics.<mqtt.messages(2)>.confirmed == true;
            ```

            Example with QoS 0 for high-frequency sensor data:
            ```sapl
            policy "sensor_stream"
            permit
              "sensors/motion/#".<mqtt.messages(0)> != undefined;
            ```
            """)
    public Stream<Value> messages(Value topic, AttributeAccessContext ctx, Value qos) {
        return saplMqttClient.buildSaplMqttMessageStream(topic, ctx, qos);
    }

    /**
     * Subscribes to MQTT topics with a specified Quality of Service level,
     * selecting an operator-configured broker by name.
     *
     * @param topic A topic string or array of topic strings to subscribe to.
     * @param ctx the attribute access context containing {@code variables.mqtt} and
     * {@code secrets.mqtt}.
     * @param qos The Quality of Service level (0, 1, or 2).
     * @param brokerName The name of an operator-configured broker.
     * @return A reactive stream of messages from the subscribed topics.
     */
    @Attribute(name = "messages", docs = """
            Subscribes to MQTT topics on an operator-configured broker selected by name.

            The `brokerName` parameter is the name of a broker from the operator-configured
            `servers`. A policy may only select a broker by name or use the default. A
            policy may not supply an inline broker configuration object. Doing so yields an
            error value.

            Accepts a single topic string or an array of topic strings. Topic arrays are
            bounded by `variables.mqtt.maxTopicFilters`. The total UTF-8 bytes across all
            topic filters are bounded by `variables.mqtt.maxTopicFilterBytes`. If either
            limit is exceeded, the PIP returns an error value before opening a broker
            subscription.

            Example referencing a broker by name:
            ```sapl
            policy "staging_environment_monitoring"
            permit
              var topics = ["sensors/data", "actuators/status"];
              topics.<mqtt.messages(1, "staging")>.operational == true;
            ```
            """)
    public Stream<Value> messages(Value topic, AttributeAccessContext ctx, Value qos, Value brokerName) {
        return saplMqttClient.buildSaplMqttMessageStream(topic, ctx, qos, brokerName);
    }
}
