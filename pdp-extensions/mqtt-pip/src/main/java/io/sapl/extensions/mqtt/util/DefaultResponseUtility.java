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
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.extensions.mqtt.util.ConfigUtility.getConfigValueOrDefault;
import static io.sapl.extensions.mqtt.util.ConfigUtility.getMqttBrokerConfig;

/**
 * This utility class provides functions to build the
 * {@link DefaultResponseConfig} and the default response.
 */
@Slf4j
@UtilityClass
public class DefaultResponseUtility {

    /**
     * The reference for the default response setting in configurations.
     */
    public static final String  ENVIRONMENT_DEFAULT_RESPONSE                = "defaultResponse";
    /**
     * The reference for the default response timeout in configurations. The
     * initial value is published after this timeout.
     */
    public static final String  ENVIRONMENT_DEFAULT_RESPONSE_TIMEOUT_MILLIS = "defaultResponseTimeoutMillis";
    private static final String DEFAULT_RESPONSE_TYPE                       = "undefined";
    private static final String RESPONSE_TYPE_ERROR                         = "error";
    private static final long   DEFAULT_RESPONSE_TIMEOUT_MILLIS             = 2000;

    static final String ERROR_NO_MQTT_MESSAGE_RECEIVED_YET = "The sapl mqtt pip has not received any mqtt message yet.";

    /**
     * Build the {@link DefaultResponseConfig} of the provided configuration.
     *
     * @param pipMqttClientConfig the pdp configuration
     * @param pipConfigParams the configuration provided in the attribute finder
     * @return returns the build {@link DefaultResponseConfig}
     */
    public static DefaultResponseConfig getDefaultResponseConfig(JsonNode pipMqttClientConfig, Value pipConfigParams) {
        val mqttBrokerConfig             = getMqttBrokerConfig(pipMqttClientConfig, pipConfigParams);
        val defaultResponseType          = getDefaultResponseType(pipMqttClientConfig, mqttBrokerConfig);
        val defaultResponseTimeoutMillis = getDefaultResponseTimeoutMillis(pipMqttClientConfig, mqttBrokerConfig);

        return new DefaultResponseConfig(defaultResponseTimeoutMillis, defaultResponseType);
    }

    /**
     * Build the {@link Value} for the default response.
     *
     * @param defaultResponseConfig the provided configuration
     * @return returns the {@link Value} for the default response
     */
    public static Value getDefaultValue(DefaultResponseConfig defaultResponseConfig) {
        String defaultResponseType = defaultResponseConfig.getDefaultResponseType();

        if (!(DEFAULT_RESPONSE_TYPE.equals(defaultResponseType) || RESPONSE_TYPE_ERROR.equals(defaultResponseType))) {
            log.debug(
                    "The specified default response type '{}' is illegal. The default configuration will be used: '{}'",
                    defaultResponseType, DEFAULT_RESPONSE_TYPE);
            defaultResponseType = DEFAULT_RESPONSE_TYPE;
        }

        if (DEFAULT_RESPONSE_TYPE.equals(defaultResponseType)) {
            return Value.UNDEFINED;
        } else {
            return Value.error(ERROR_NO_MQTT_MESSAGE_RECEIVED_YET);
        }
    }

    private static String getDefaultResponseType(JsonNode pipMqttClientConfig, ObjectNode mqttBrokerConfig) {
        String defaultResponseType;
        if (mqttBrokerConfig.has(ENVIRONMENT_DEFAULT_RESPONSE)) {
            defaultResponseType = mqttBrokerConfig.get(ENVIRONMENT_DEFAULT_RESPONSE).asString(DEFAULT_RESPONSE_TYPE);
        } else {
            defaultResponseType = getConfigValueOrDefault(pipMqttClientConfig, ENVIRONMENT_DEFAULT_RESPONSE,
                    DEFAULT_RESPONSE_TYPE);
        }
        return defaultResponseType;
    }

    private static long getDefaultResponseTimeoutMillis(JsonNode pipMqttClientConfig, ObjectNode mqttBrokerConfig) {
        long defaultResponseTimeoutMillis;
        if (mqttBrokerConfig.has(ENVIRONMENT_DEFAULT_RESPONSE_TIMEOUT_MILLIS)) {
            defaultResponseTimeoutMillis = mqttBrokerConfig.get(ENVIRONMENT_DEFAULT_RESPONSE_TIMEOUT_MILLIS)
                    .asLong(DEFAULT_RESPONSE_TIMEOUT_MILLIS);
        } else {
            defaultResponseTimeoutMillis = getConfigValueOrDefault(pipMqttClientConfig,
                    ENVIRONMENT_DEFAULT_RESPONSE_TIMEOUT_MILLIS, DEFAULT_RESPONSE_TIMEOUT_MILLIS);
        }
        return defaultResponseTimeoutMillis;
    }
}
