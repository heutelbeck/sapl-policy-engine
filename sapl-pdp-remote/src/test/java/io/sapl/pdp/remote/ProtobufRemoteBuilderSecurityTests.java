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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.val;

@DisplayName("RSocket remote PDP builder transport security")
class ProtobufRemoteBuilderSecurityTests {

    @Test
    @DisplayName("credentials over plaintext are refused by default (fail closed)")
    void whenCredentialsWithoutTlsThenBuildFailsClosed() {
        val builder = ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000).basicAuth("user",
                "secret");

        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class).hasMessageContaining("plaintext");
    }

    @Test
    @DisplayName("credentials over TLS build successfully")
    void whenCredentialsWithTlsThenBuildSucceeds() {
        val pdp = RemotePolicyDecisionPoint.builder().rsocket().host("localhost").port(7001).secure()
                .basicAuth("clientKey", "clientSecret").build();

        assertThat(pdp).isNotNull();
    }

    @Test
    @DisplayName("credentials over plaintext build only with the explicit insecure opt-in")
    void whenCredentialsPlaintextWithOptInThenBuildSucceeds() {
        val pdp = ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000)
                .basicAuth("user", "secret").allowInsecureTransport().build();

        assertThat(pdp).isNotNull();
    }

    @Test
    @DisplayName("a connection without credentials does not require TLS")
    void whenNoCredentialsThenBuildSucceedsWithoutTls() {
        val pdp = ProtobufRemoteReactivePolicyDecisionPoint.builder().host("localhost").port(7000).build();

        assertThat(pdp).isNotNull();
    }
}
