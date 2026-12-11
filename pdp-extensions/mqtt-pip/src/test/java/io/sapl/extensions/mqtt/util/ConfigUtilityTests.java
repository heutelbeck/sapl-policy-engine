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
package io.sapl.extensions.mqtt.util;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.extensions.mqtt.SaplMqttClient;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("ConfigUtility")
class ConfigUtilityTests {

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private static ObjectNode brokerEntry(String name, String address, int port, String clientId) {
        return JSON.objectNode().put(ConfigUtility.ENVIRONMENT_SERVER_NAME, name)
                .put(SaplMqttClient.ENVIRONMENT_HOST, address).put(SaplMqttClient.ENVIRONMENT_PORT, port)
                .put(SaplMqttClient.ENVIRONMENT_CLIENT_ID, clientId);
    }

    @Nested
    @DisplayName("getConfigValueOrDefault")
    class ConfigValueLookup {

        @Test
        @DisplayName("when long key present in config then existing long value returned")
        void whenLongKeyPresentThenReturnsExistingValue() {
            val mqttConfig = JSON.objectNode().put("someLongKey", 6L);

            val config = ConfigUtility.getConfigValueOrDefault(mqttConfig, "someLongKey", 5L);

            assertThat(config).isEqualTo(6L);
        }

        @Test
        @DisplayName("when long key absent from config then default long value returned")
        void whenLongKeyAbsentThenReturnsDefault() {
            val config = ConfigUtility.getConfigValueOrDefault(JSON.objectNode(), "someLongKey", 5L);

            assertThat(config).isEqualTo(5L);
        }
    }

    @Nested
    @DisplayName("getMqttBrokerConfig with invalid inputs")
    class InvalidBrokerConfig {

        static Stream<Arguments> invalidBrokerConfigCases() {
            val nullBrokerConfig             = JSON.objectNode()
                    .put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS, JSON.nullNode());
            val arrayWithoutMatchingName     = JSON.objectNode()
                    .put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS,
                            JSON.arrayNode()
                                    .add(JSON.objectNode().put(SaplMqttClient.ENVIRONMENT_HOST, "localhost")
                                            .put(SaplMqttClient.ENVIRONMENT_PORT, 1883)
                                            .put(SaplMqttClient.ENVIRONMENT_CLIENT_ID, "mqttPipDefault")));
            val objectWithMismatchedName     = JSON.objectNode()
                    .put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS,
                            brokerEntry("production", "localhost", 1883, "mqttPipDefault"));
            val objectWithoutNameButPropsSet = JSON.objectNode()
                    .put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS,
                            JSON.objectNode().put(SaplMqttClient.ENVIRONMENT_HOST, "localhost")
                                    .put(SaplMqttClient.ENVIRONMENT_PORT, 1883)
                                    .put(SaplMqttClient.ENVIRONMENT_CLIENT_ID, "mqttPipDefault"));

            return Stream.of(arguments("null pdp-config and undefined param", null, Value.UNDEFINED),
                    arguments("null servers with undefined param", nullBrokerConfig, Value.UNDEFINED),
                    arguments("null servers with non-text param", nullBrokerConfig, Value.FALSE),
                    arguments("null servers with text reference", nullBrokerConfig, Value.of("reference")),
                    arguments("array servers with no matching name", arrayWithoutMatchingName, Value.UNDEFINED),
                    arguments("object servers with mismatched name", objectWithMismatchedName, Value.of("reference")),
                    arguments("object servers without name field referenced by text", objectWithoutNameButPropsSet,
                            Value.of("reference")));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidBrokerConfigCases")
        @DisplayName("throws NoSuchElementException")
        void whenBrokerConfigInvalidThenThrowsNoSuchElement(String description, ObjectNode pdpConfig,
                Value attributeFinderParam) {
            assertThatThrownBy(() -> ConfigUtility.getMqttBrokerConfig(pdpConfig, attributeFinderParam))
                    .isExactlyInstanceOf(NoSuchElementException.class)
                    .hasMessage(ConfigUtility.ERROR_NO_VALID_MQTT_PIP_CONFIG);
        }
    }

    @Nested
    @DisplayName("getMqttBrokerConfig resolution paths")
    class BrokerConfigResolution {

        static Stream<Arguments> resolvableBrokerConfigCases() {
            val arrayWithTwoEntries = JSON.objectNode().put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS,
                            JSON.arrayNode().add(brokerEntry("production", "localhost", 1883, "mqttPipDefault"))
                                    .add(brokerEntry("broker2", "localhost", 1883, "broker2")));
            val objectNamedBroker2  = JSON.objectNode().put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS, brokerEntry("broker2", "localhost", 1883, "broker2"));
            val objectOfProduction  = JSON.objectNode().put(ConfigUtility.ENVIRONMENT_DEFAULT_SERVER_NAME, "production")
                    .set(ConfigUtility.ENVIRONMENT_SERVERS, brokerEntry("production", "localhost", 1883, "production"));

            return Stream.of(
                    arguments("array servers referenced by name", arrayWithTwoEntries, Value.of("broker2"), "broker2"),
                    arguments("object servers whose name matches the reference", objectNamedBroker2,
                            Value.of("broker2"), "broker2"),
                    arguments("object servers without an attribute finder parameter", objectOfProduction,
                            Value.UNDEFINED, "production"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("resolvableBrokerConfigCases")
        @DisplayName("the server the attribute finder parameter selects is returned")
        void whenServerIsSelectedThenItsConfigIsReturned(String description, ObjectNode pdpConfig,
                Value attributeFinderParam, String expectedClientId) {
            val config = ConfigUtility.getMqttBrokerConfig(pdpConfig, attributeFinderParam);

            assertThat(config.get(SaplMqttClient.ENVIRONMENT_CLIENT_ID).asString()).isEqualTo(expectedClientId);
        }
    }

    @Nested
    @DisplayName("getQos")
    class GetQos {

        @Test
        @DisplayName("a non-number qos is rejected with a domain error, not a class cast")
        void whenQosIsNotANumberThenThrows() {
            val notANumber = Value.of("two");

            assertThatThrownBy(() -> ConfigUtility.getQos(notANumber)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ConfigUtility.ERROR_INVALID_QOS);
        }

        static Stream<Arguments> qosNumbersThatAreNoLevel() {
            return Stream.of(arguments("a fractional qos", Value.of(BigDecimal.valueOf(1.5))), arguments(
                    "a qos beyond the int range", Value.of(BigDecimal.valueOf(Integer.MAX_VALUE).add(BigDecimal.ONE))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("qosNumbersThatAreNoLevel")
        @DisplayName("a qos number that is no whole number of the int range is rejected instead of becoming a valid level")
        void whenQosIsNoWholeNumberOfTheIntRangeThenThrows(String description, Value qos) {
            assertThatThrownBy(() -> ConfigUtility.getQos(qos)).isInstanceOf(ArithmeticException.class);
        }
    }
}
