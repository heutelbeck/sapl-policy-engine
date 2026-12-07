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

import static io.sapl.node.boot.AttributesWithoutPdpStartupWarning.WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.sapl.node.NodeApis;

@DisplayName("AttributesWithoutPdpStartupWarning")
class AttributesWithoutPdpStartupWarningTests {

    private ListAppender<ILoggingEvent> appender;
    private Logger                      logger;
    private Level                       originalLevel;

    @BeforeEach
    void setUp() {
        logger        = (Logger) LoggerFactory.getLogger(AttributesWithoutPdpStartupWarning.class);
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

    @MethodSource("switches")
    @ParameterizedTest(name = "PDP API {0}, Attribute API {1}: warns {2}")
    @DisplayName("warns only when attribute values can be changed but no client gets a decision from them")
    void whenAttributeApiWithoutPdpApiThenWarn(boolean pdpApiEnabled, boolean attributeApiEnabled, boolean warns) {
        new AttributesWithoutPdpStartupWarning(
                new NodeApis(pdpApiEnabled, pdpApiEnabled, pdpApiEnabled, attributeApiEnabled))
                .warnIfAttributesInMemoryWithoutPdp();

        if (warns) {
            assertThat(appender.list).singleElement()
                    .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN))
                    .extracting(ILoggingEvent::getFormattedMessage).isEqualTo(WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP);
        } else {
            assertThat(appender.list).isEmpty();
        }
    }

    static Stream<Arguments> switches() {
        return Stream.of(arguments(false, true, true), arguments(true, true, false), arguments(true, false, false),
                arguments(false, false, false));
    }
}
