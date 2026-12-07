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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("The APIs a node offers")
class NodeApisTests {

    @MethodSource("switches")
    @ParameterizedTest(name = "PDP API {0}, OpenID {1}, RSocket {2}, Attribute API {3}: offers {4}")
    @DisplayName("follow the switches, and nothing answers authorization subscriptions without the PDP API")
    void whenSwitchesSetThenOnlyTheirApisAreOffered(boolean pdpApi, boolean openIdAuthzApi, boolean rsocket,
            boolean attributeApi, NodeApis expected) {
        val properties = new SaplNodeProperties();
        properties.getPdpApi().setEnabled(pdpApi);
        properties.getOpenidAuthzApi().setEnabled(openIdAuthzApi);
        properties.getRsocket().setEnabled(rsocket);
        properties.getAttributeApi().setEnabled(attributeApi);

        assertThat(NodeApis.of(properties)).isEqualTo(expected);
    }

    static Stream<Arguments> switches() {
        return Stream.of(arguments(true, true, true, true, new NodeApis(true, true, true, true)),
                arguments(true, false, true, true, new NodeApis(true, false, true, true)),
                arguments(true, true, false, true, new NodeApis(true, true, false, true)),
                arguments(true, true, true, false, new NodeApis(true, true, true, false)),
                arguments(false, true, true, true, new NodeApis(false, false, false, true)),
                arguments(false, true, true, false, new NodeApis(false, false, false, false)));
    }

    @Test
    @DisplayName("are all on in a node without settings")
    void whenNoSettingsThenEveryApiIsOffered() {
        assertThat(NodeApis.of(new SaplNodeProperties())).isEqualTo(new NodeApis(true, true, true, true));
    }
}
