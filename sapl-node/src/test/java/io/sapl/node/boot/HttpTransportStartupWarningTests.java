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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.Ssl;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.server.servlet.context.ServletWebServerInitializedEvent;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import lombok.val;

import static io.sapl.node.boot.HttpTransportStartupWarning.WARN_HTTP_WITHOUT_TLS;

/**
 * Specifications for {@link HttpTransportStartupWarning}.
 * <p>
 * The warning's contract is operator-facing: when the HTTP server boots
 * without TLS, a single factual WARN naming the port and the cleartext
 * implication must appear in the boot log so the configuration mistake is
 * visible without grepping the YAML file. When TLS is enabled, the
 * warning must be silent so the boot log does not carry false alarms.
 */
@DisplayName("HttpTransportStartupWarning")
@ExtendWith(MockitoExtension.class)
class HttpTransportStartupWarningTests {

    @Mock
    private WebServer webServer;

    @Mock
    private ServletWebServerApplicationContext applicationContext;

    private final ServerProperties server = new ServerProperties();

    private HttpTransportStartupWarning sut;
    private ListAppender<ILoggingEvent> appender;
    private Logger                      logger;

    private Level originalLevel;

    @BeforeEach
    void setUp() {
        sut           = new HttpTransportStartupWarning(server);
        logger        = (Logger) LoggerFactory.getLogger(HttpTransportStartupWarning.class);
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

    private void setSslEnabled(boolean enabled) {
        val ssl = new Ssl();
        ssl.setEnabled(enabled);
        server.setSsl(ssl);
    }

    @Nested
    @DisplayName("when TLS is disabled")
    class TlsDisabled {

        @Test
        @DisplayName("logs a single factual WARN naming the port and the cleartext implication")
        void whenSslDisabledThenWarnFiresWithPortAndCleartextWording() throws Exception {
            setSslEnabled(false);
            when(webServer.getPort()).thenReturn(8080);

            sut.onWebServerInitialized(new ServletWebServerInitializedEvent(webServer, applicationContext));

            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getMessage()).isEqualTo(WARN_HTTP_WITHOUT_TLS);
                assertThat(event.getArgumentArray()).containsExactly(8080);
            });
        }

        @Test
        @DisplayName("warns as well when no TLS setting is present at all")
        void whenNoSslSettingsThenWarn() {
            when(webServer.getPort()).thenReturn(8080);

            sut.onWebServerInitialized(new ServletWebServerInitializedEvent(webServer, applicationContext));

            assertThat(appender.list).singleElement()
                    .satisfies(event -> assertThat(event.getMessage()).isEqualTo(WARN_HTTP_WITHOUT_TLS));
        }
    }

    @Nested
    @DisplayName("when TLS is enabled")
    class TlsEnabled {

        @Test
        @DisplayName("does not log so the boot log carries no false cleartext alarm")
        void whenSslEnabledThenNoWarn() throws Exception {
            setSslEnabled(true);

            sut.onWebServerInitialized(new ServletWebServerInitializedEvent(webServer, applicationContext));

            assertThat(appender.list).isEmpty();
        }
    }
}
