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

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import lombok.val;

@DisplayName("RSocket remote PDP builder transport security")
class RSocketRemoteBuilderSecurityTests {

    private final ListAppender<ILoggingEvent> pdpLog    = new ListAppender<>();
    private final Logger                      pdpLogger = (Logger) LoggerFactory
            .getLogger(RSocketRemotePolicyDecisionPoint.class);

    private RSocketRemotePolicyDecisionPoint remotePdp;

    @BeforeEach
    void capturePdpLog() {
        pdpLog.start();
        pdpLogger.addAppender(pdpLog);
        pdpLogger.setLevel(Level.WARN);
        pdpLogger.setAdditive(false);
    }

    @AfterEach
    void disposeClient() {
        if (remotePdp != null) {
            remotePdp.dispose();
        }
        pdpLogger.setAdditive(true);
        pdpLogger.setLevel(null);
        pdpLogger.detachAppender(pdpLog);
        pdpLog.stop();
    }

    private List<String> warnings() {
        return List.copyOf(pdpLog.list).stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    @DisplayName("credentials over plaintext are refused by default (fail closed)")
    void whenCredentialsWithoutTlsThenBuildFailsClosed() {
        val builder = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000).basicAuth("user",
                "secret");

        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                .hasMessage(RSocketRemotePolicyDecisionPoint.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @Test
    @DisplayName("credentials over TLS build successfully")
    void whenCredentialsWithTlsThenBuildSucceeds() {
        remotePdp = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000).basicAuth("user", "secret")
                .secure().build();

        assertThat(remotePdp).isNotNull();
    }

    @Test
    @DisplayName("credentials over plaintext build only with the explicit insecure opt-in")
    void whenCredentialsPlaintextWithOptInThenBuildSucceeds() {
        remotePdp = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000).basicAuth("user", "secret")
                .allowInsecureTransport().build();

        assertThat(remotePdp).isNotNull();
        assertThat(warnings()).containsExactly(RSocketRemotePolicyDecisionPoint.WARN_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @Test
    @DisplayName("a connection without credentials does not require TLS")
    void whenNoCredentialsThenBuildSucceedsWithoutTls() {
        remotePdp = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(7000).build();

        assertThat(remotePdp).isNotNull();
    }
}
