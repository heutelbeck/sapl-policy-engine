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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.NoSuchElementException;
import java.util.function.BiFunction;

/**
 * This utility class provides functions to look up configurations from json
 * objects, to handle broker configurations and provides even further utility
 * functions.
 */
@UtilityClass
public class ConfigUtility {

    /**
     * The reference for the default broker configuration name in the
     * configurations.
     */
    public static final String  ENVIRONMENT_DEFAULT_SERVER_NAME = "defaultServerName";
    /**
     * The reference for the broker configuration name in the configurations.
     */
    public static final String  ENVIRONMENT_SERVER_NAME         = "name";
    /**
     * The reference for the broker configuration settings in configurations.
     */
    public static final String  ENVIRONMENT_SERVERS             = "servers";
    private static final String DEFAULT_SERVER_NAME             = "default";

    static final String ERROR_INVALID_QOS              = "The mqtt quality of service level must be a number.";
    static final String ERROR_NO_VALID_MQTT_PIP_CONFIG = "No valid configuration for mqtt pip client connection provided.";

    /**
     * Tries to look up the value specified under the key in the clientConfig
     * object. If the clientConfig object is no json object or no entry exists under
     * the key then the default value will be returned.
     *
     * @param clientConfig the object to look up the referenced value
     * @param key the key to look up the value in the json object
     * @param defaultConfig the value returned if the referenced object does not
     * exist
     * @return returns the referenced value if existing or else the defaultConfig
     * object
     */
    public static String getConfigValueOrDefault(JsonNode clientConfig, String key, String defaultConfig) {
        return valueOrDefault(clientConfig, key, defaultConfig, JsonNode::asString);
    }

    /**
     * Tries to look up the value specified under the key in the clientConfig
     * object. If the clientConfig object is no json object or no entry exists under
     * the key then the default value will be returned.
     *
     * @param clientConfig the object to look up the referenced value
     * @param key the key to look up the value in the json object
     * @param defaultConfig the value returned if the referenced object does not
     * exist
     * @return returns the referenced value if existing or else the defaultConfig
     * object
     */
    public static int getConfigValueOrDefault(JsonNode clientConfig, String key, int defaultConfig) {
        return valueOrDefault(clientConfig, key, defaultConfig, JsonNode::asInt);
    }

    /**
     * Tries to look up the value specified under the key in the clientConfig
     * object. If the clientConfig object is no json object or no entry exists under
     * the key then the default value will be returned.
     *
     * @param clientConfig the object to look up the referenced value
     * @param key the key to look up the value in the json object
     * @param defaultConfig the value returned if the referenced object does not
     * exist
     * @return returns the referenced value if existing or else the defaultConfig
     * object
     */
    public static long getConfigValueOrDefault(JsonNode clientConfig, String key, long defaultConfig) {
        return valueOrDefault(clientConfig, key, defaultConfig, JsonNode::asLong);
    }

    /**
     * Tries to look up the value specified under the key in the clientConfig
     * object. If the clientConfig object is no json object or no entry exists under
     * the key then the default value will be returned.
     *
     * @param clientConfig the object to look up the referenced value
     * @param key the key to look up the value in the json object
     * @param defaultConfig the value returned if the referenced object does not
     * exist
     * @return returns the referenced value if existing or else the defaultConfig
     * object
     */
    public static boolean getConfigValueOrDefault(JsonNode clientConfig, String key, boolean defaultConfig) {
        return valueOrDefault(clientConfig, key, defaultConfig, JsonNode::asBoolean);
    }

    /**
     * Looks up the referenced value in the clientConfig object. If no value exists
     * or the clientConfig object is no json object then null will be returned.
     *
     * @param clientConfig the object to look up the referenced value
     * @param key the key referencing the searched value
     * @return the referenced value or null
     */
    public static JsonNode getConfigValue(JsonNode clientConfig, String key) {
        if (clientConfig == null) {
            return null;
        }
        return clientConfig.get(key);
    }

    private static <T> T valueOrDefault(JsonNode clientConfig, String key, T defaultConfig,
            BiFunction<JsonNode, T, T> reader) {
        val configValue = getConfigValue(clientConfig, key);
        if (configValue == null) {
            return defaultConfig;
        }
        return reader.apply(configValue, defaultConfig);
    }

    /**
     * Tells whether a server is the default server. That is the single server of
     * the configuration, or of several servers the one whose name is the default
     * server name.
     *
     * @param pipMqttClientConfig the configuration of the policy information point
     * @param server the configuration of the server
     * @return true if the server is the default server
     */
    public static boolean isDefaultServer(JsonNode pipMqttClientConfig, JsonNode server) {
        val servers = getConfigValue(pipMqttClientConfig, ENVIRONMENT_SERVERS);
        if (servers != null && servers.isObject()) {
            return true;
        }
        val name = server.get(ENVIRONMENT_SERVER_NAME);
        return name != null && name.asString().equals(
                getConfigValueOrDefault(pipMqttClientConfig, ENVIRONMENT_DEFAULT_SERVER_NAME, DEFAULT_SERVER_NAME));
    }

    /**
     * Resolves the mqtt broker configuration to use. The policy-supplied attribute
     * finder parameter may only select a broker by name (a
     * {@link TextValue}) or be absent for the default. Inline
     * broker configuration objects from a policy are rejected earlier, at the
     * attribute boundary, so they never reach this method.
     *
     * @param pipMqttClientConfig the operator pdp configuration
     * @param pipMqttClientConfigVal the policy-supplied broker selector
     * @return the resolved broker configuration object
     * @throws NoSuchElementException if no matching broker configuration is found
     */
    public static ObjectNode getMqttBrokerConfig(JsonNode pipMqttClientConfig, Value pipMqttClientConfigVal) {
        // Inline broker objects are rejected at the attribute boundary. Only
        // name/default reach here.
        val mqttPipBrokerConfig = getBrokerConfigFromPdpConfig(pipMqttClientConfig, pipMqttClientConfigVal);

        if (mqttPipBrokerConfig == null) {
            throw new NoSuchElementException(ERROR_NO_VALID_MQTT_PIP_CONFIG);
        }
        return mqttPipBrokerConfig;
    }

    private static ObjectNode getBrokerConfigFromPdpConfig(JsonNode pipMqttClientConfig, Value pipMqttClientConfigVal) {
        val brokerConfig = getConfigValue(pipMqttClientConfig, ENVIRONMENT_SERVERS);
        if (brokerConfig == null) {
            return null;
        }
        if (pipMqttClientConfigVal instanceof UndefinedValue) {
            return getBrokerConfigIfNoConfigInAttributeFinder(pipMqttClientConfig, brokerConfig);
        }
        if (pipMqttClientConfigVal instanceof TextValue(var configName)) {
            return getBrokerConfigViaReference(configName, brokerConfig);
        }
        return null;
    }

    private static ObjectNode getBrokerConfigIfNoConfigInAttributeFinder(JsonNode pipMqttClientConfig,
            JsonNode brokerConfig) {
        if (brokerConfig.isArray()) {
            val defaultServerName = getConfigValueOrDefault(pipMqttClientConfig, ENVIRONMENT_DEFAULT_SERVER_NAME,
                    DEFAULT_SERVER_NAME);
            return getBrokerConfig(brokerConfig, defaultServerName);
        }
        if (brokerConfig instanceof ObjectNode singleBroker) {
            return singleBroker;
        }
        return null;
    }

    private static ObjectNode getBrokerConfigViaReference(String configName, JsonNode brokerConfig) {
        if (brokerConfig.isArray()) {
            return getBrokerConfig(brokerConfig, configName);
        }
        if (brokerConfig instanceof ObjectNode singleBroker && isNamed(singleBroker, configName)) {
            return singleBroker;
        }
        return null;
    }

    private static ObjectNode getBrokerConfig(JsonNode brokerConfigs, String brokerConfigName) {
        for (val brokerConfig : brokerConfigs) {
            if (brokerConfig instanceof ObjectNode named && isNamed(named, brokerConfigName)) {
                return named;
            }
        }
        return null;
    }

    private static boolean isNamed(JsonNode brokerConfig, String name) {
        val configDescription = brokerConfig.get(ENVIRONMENT_SERVER_NAME);
        return configDescription != null && configDescription.asString().equals(name);
    }

    /**
     * Convert the provided parameter to the mqtt quality of service level.
     *
     * @param qosVal the provided qos level as a {@link Value}
     * @return returns the mqtt quality of service level
     */
    public static MqttQos getQos(Value qosVal) {
        if (qosVal instanceof NumberValue(var number)) {
            return MqttQos.fromCode(number.intValueExact());
        }
        throw new IllegalArgumentException(ERROR_INVALID_QOS);
    }

}
