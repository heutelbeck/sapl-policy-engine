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
package io.sapl.pdp.remote;

import static io.sapl.pdp.remote.ProtobufRemoteReactivePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.pdp.remote.ProtobufRemoteReactivePolicyDecisionPoint.Builder;
import lombok.val;

@DisplayName("RSocket remote PDP builder transport security")
class ProtobufRemoteBuilderSecurityTests {

    @Test
    @DisplayName("credentials over plaintext are refused by default (fail closed)")
    void whenCredentialsWithoutTlsThenBuildFailsClosed() {
        val builder = ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000).basicAuth("user",
                "secret");

        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                .hasMessage(ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("allowedTransports")
    @DisplayName("The builder accepts credentials only on TLS or with explicit plaintext consent")
    void whenTransportIsAllowedThenClientCanBeBuilt(String scenario, Builder builder) {
        val client = builder.build();
        assertThat(client).isNotNull();
        client.dispose();
    }

    private static Stream<Arguments> allowedTransports() {
        return Stream.of(
                arguments("Credentials over TLS",
                        RemotePolicyDecisionPoint.builder().rsocket().host("localhost").port(7001).secure()
                                .basicAuth("clientKey", "clientSecret")),
                arguments("Plaintext credentials with opt-in",
                        ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000)
                                .basicAuth("user", "secret").allowInsecureTransport()),
                arguments("Anonymous plaintext connection",
                        ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000)));
    }
}
