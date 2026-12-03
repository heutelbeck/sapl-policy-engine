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
package io.sapl.node;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.extensions.mqtt.MqttFunctionLibrary;
import io.sapl.extensions.mqtt.MqttPolicyInformationPoint;
import io.sapl.extensions.mqtt.SaplMqttClient;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import io.sapl.functions.geo.traccar.TraccarFunctionLibrary;
import io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * The extensions SAPL Node adds to the defaults of a PDP, for the server and
 * for local commands.
 */
@UtilityClass
public class SaplExtensions {

    // 5 second TCP connect cap so a stalled remote PIP host does not hang the
    // calling decision indefinitely. Per-request read timeouts are applied at
    // the HttpRequest level inside the PIPs themselves.
    private static final Duration HTTP_CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /**
     * @return the function libraries
     */
    public static List<Object> functionLibraries() {
        return List.of(new GeographicFunctionLibrary(), new TraccarFunctionLibrary(), new MqttFunctionLibrary());
    }

    /**
     * @param mapper the mapper for JSON of remote services
     * @return the policy information points, on the system clock
     */
    public static List<Object> policyInformationPoints(JsonMapper mapper) {
        val clock = Clock.systemUTC();
        return List.of(new TraccarPolicyInformationPoint(webClient(mapper)),
                new MqttPolicyInformationPoint(new SaplMqttClient(clock, new RealTimeScheduler(clock))));
    }

    static BlockingWebClient webClient(JsonMapper mapper) {
        return new BlockingWebClient(mapper, HttpClient.newBuilder().connectTimeout(HTTP_CONNECT_TIMEOUT).build());
    }
}
