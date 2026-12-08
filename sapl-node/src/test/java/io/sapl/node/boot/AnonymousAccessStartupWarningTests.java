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
package io.sapl.node.boot;

import static io.sapl.node.boot.AnonymousAccessStartupWarning.ATTRIBUTE_ACCESS;
import static io.sapl.node.boot.AnonymousAccessStartupWarning.DECISIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.sapl.node.NodeApis;
import io.sapl.node.SaplNodeProperties;
import lombok.val;

/**
 * Specifications for {@link AnonymousAccessStartupWarning}.
 * <p>
 * The warning's contract is operator-facing: anonymous access on a
 * non-loopback transport is a legitimate deployment choice, so the node must
 * still start, but a single factual WARN naming the transport and the address
 * must make the exposure visible in the boot log. On loopback, when an
 * authentication mode is required, or when the RSocket transport is a unix
 * socket or disabled, the warning stays silent so the boot log carries no
 * false alarm.
 */
@DisplayName("AnonymousAccessStartupWarning")
class AnonymousAccessStartupWarningTests {

    private ListAppender<ILoggingEvent> appender;
    private Logger                      logger;
    private Level                       originalLevel;

    @BeforeEach
    void setUp() {
        logger        = (Logger) LoggerFactory.getLogger(AnonymousAccessStartupWarning.class);
        originalLevel = logger.getLevel();
        logger.setLevel(Level.WARN);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(originalLevel);
    }

    private static AnonymousAccessStartupWarning warning(boolean allowNoAuth, String httpAddress,
            boolean rsocketEnabled, String rsocketAddress, String rsocketSocketPath) throws UnknownHostException {
        return warning(allowNoAuth, httpAddress, rsocketEnabled, rsocketAddress, rsocketSocketPath, true, true);
    }

    private static AnonymousAccessStartupWarning warning(boolean allowNoAuth, String httpAddress,
            boolean rsocketEnabled, String rsocketAddress, String rsocketSocketPath, boolean pdpApi,
            boolean attributeApi) throws UnknownHostException {
        val properties = new SaplNodeProperties();
        properties.setAllowNoAuth(allowNoAuth);
        properties.getPdpApi().setEnabled(pdpApi);
        properties.getAttributeApi().setEnabled(attributeApi);
        properties.getRsocket().setEnabled(rsocketEnabled);
        properties.getRsocket().setAddress(rsocketAddress);
        properties.getRsocket().setSocketPath(rsocketSocketPath);
        val server = new ServerProperties();
        server.setAddress(InetAddress.getByName(httpAddress));
        return new AnonymousAccessStartupWarning(properties, NodeApis.of(properties), server);
    }

    @Nested
    @DisplayName("when anonymous access is enabled")
    class AnonymousEnabled {

        @ParameterizedTest(name = "{3}")
        @MethodSource("io.sapl.node.boot.AnonymousAccessStartupWarningTests#exposedTransports")
        @DisplayName("a non-loopback bind logs a factual WARN naming the transport, the address, and allow-no-auth")
        void whenTransportBindsNonLoopbackThenWarnNamesTransportAndAddress(String httpAddress, boolean rsocketEnabled,
                String rsocketAddress, String transport) throws Exception {
            val sut = warning(true, httpAddress, rsocketEnabled, rsocketAddress, null);

            sut.warnIfAnonymousAndNetworkExposed();

            assertThat(appender.list).hasSize(1).first().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).contains(transport).contains("0.0.0.0")
                        .contains("allow-no-auth");
            });
        }

        @Test
        @DisplayName("both transports exposed logs one WARN per transport")
        void whenBothTransportsExposedThenOneWarnEach() throws Exception {
            val sut = warning(true, "0.0.0.0", true, "0.0.0.0", null);

            sut.warnIfAnonymousAndNetworkExposed();

            assertThat(appender.list).hasSize(2);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.boot.AnonymousAccessStartupWarningTests#silentBinds")
        @DisplayName("a bind that offers no anonymous access over the network stays silent")
        void whenNoAnonymousAccessOverTheNetworkThenSilent(String description, String httpAddress,
                boolean rsocketEnabled, String rsocketAddress, String rsocketSocketPath, boolean pdpApi,
                boolean attributeApi) throws Exception {
            val sut = warning(true, httpAddress, rsocketEnabled, rsocketAddress, rsocketSocketPath, pdpApi,
                    attributeApi);

            sut.warnIfAnonymousAndNetworkExposed();

            assertThat(appender.list).isEmpty();
        }

        @ParameterizedTest(name = "PDP API {0}, Attribute API {1}")
        @MethodSource("io.sapl.node.boot.AnonymousAccessStartupWarningTests#apisOverHttp")
        @DisplayName("a non-loopback HTTP bind names what anonymous clients may do over the APIs that are on")
        void whenHttpExposedThenWarnNamesTheAccessOfEnabledApis(boolean pdpApi, boolean attributeApi, boolean decisions,
                boolean attributes) throws Exception {
            val sut = warning(true, "0.0.0.0", false, "127.0.0.1", null, pdpApi, attributeApi);

            sut.warnIfAnonymousAndNetworkExposed();

            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getFormattedMessage().contains(DECISIONS)).isEqualTo(decisions);
                assertThat(event.getFormattedMessage().contains(ATTRIBUTE_ACCESS)).isEqualTo(attributes);
            });
        }
    }

    static Stream<Arguments> apisOverHttp() {
        return Stream.of(arguments(true, true, true, true), arguments(true, false, true, false),
                arguments(false, true, false, true));
    }

    static Stream<Arguments> exposedTransports() {
        return Stream.of(arguments("0.0.0.0", false, "127.0.0.1", "HTTP server"),
                arguments("127.0.0.1", true, "0.0.0.0", "RSocket server"));
    }

    static Stream<Arguments> silentBinds() {
        return Stream.of(
                arguments("loopback binds on both transports stay silent", "127.0.0.1", true, "127.0.0.1", null, true,
                        true),
                arguments(
                        "an RSocket unix socket is not a network bind, so it stays silent even with a non-loopback address",
                        "127.0.0.1", true, "0.0.0.0", "/run/sapl/pdp.sock", true, true),
                arguments("a disabled RSocket transport stays silent even with a non-loopback address", "127.0.0.1",
                        false, "0.0.0.0", null, true, true),
                arguments("a non-loopback HTTP bind stays silent when neither the PDP API nor the Attribute API is on",
                        "0.0.0.0", false, "127.0.0.1", null, false, false),
                arguments("a disabled PDP API stays silent for RSocket, since RSocket does not start without it",
                        "127.0.0.1", true, "0.0.0.0", null, false, true));
    }

    @Nested
    @DisplayName("when anonymous access is disabled")
    class AnonymousDisabled {

        @Test
        @DisplayName("a non-loopback bind on both transports stays silent because no anonymous path exists")
        void whenAllowNoAuthFalseThenSilentEvenWhenExposed() throws Exception {
            val sut = warning(false, "0.0.0.0", true, "0.0.0.0", null);

            sut.warnIfAnonymousAndNetworkExposed();

            assertThat(appender.list).isEmpty();
        }
    }
}
