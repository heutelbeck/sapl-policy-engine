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
package io.sapl.node.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.sapl.node.SaplNodeProperties;
import io.sapl.node.auth.apikey.ApiKeyService;
import lombok.val;

/**
 * Accepting tokens that never expire is an insecure choice of the operator.
 * The node still starts, and says so once in its log at start, not with
 * every token.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("SecurityConfiguration warning about tokens without an expiry")
class SecurityConfigurationExpiryWarningTests {

    @Mock
    private ApiKeyService apiKeyService;

    @Mock
    private UserLookupService userLookupService;

    private ListAppender<ILoggingEvent> appender;
    private Logger                      logger;
    private Level                       originalLevel;

    @BeforeEach
    void setUp() {
        logger        = (Logger) LoggerFactory.getLogger(SecurityConfiguration.class);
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

    @CsvSource({ "true, 1", "false, 0" })
    @ParameterizedTest(name = "allow-jwt-without-expiry={0} warns {1} time(s)")
    @DisplayName("the node warns at start exactly when it accepts tokens without an expiry")
    void whenDecoderIsBuiltThenWarnedOnlyIfTokensWithoutExpiryAreAccepted(boolean allowJwtWithoutExpiry, int warnings) {
        val properties = new SaplNodeProperties();
        properties.setAllowOauth2Auth(true);
        properties.getOauth().setAllowJwtWithoutExpiry(allowJwtWithoutExpiry);
        val sut = new SecurityConfiguration(apiKeyService, properties, userLookupService);

        sut.jwtDecoder();

        assertThat(appender.list).filteredOn(event -> event.getLevel() == Level.WARN)
                .extracting(ILoggingEvent::getFormattedMessage)
                .filteredOn(SecurityConfiguration.WARN_JWT_WITHOUT_EXPIRY::equals).hasSize(warnings);
    }
}
