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
package io.sapl.node.rsocket.pdp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.sapl.node.SaplNodeApplication;
import lombok.val;

@DisplayName("RSocket ready banner")
class RSocketReadyBannerTests {

    @Test
    @Timeout(60)
    @DisplayName("The banner advertises the TCP port assigned to the listener")
    void whenPortIsZeroThenShowsBoundPort(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("allow.sapl"), """
                policy "allow" permit
                """);
        val messages = new ListAppender<ILoggingEvent>();
        messages.start();
        val                                          logger  = (Logger) LoggerFactory
                .getLogger("io.sapl.node.boot.SaplNodeReadyBanner");
        val                                          level   = logger.getLevel();
        ApplicationListener<ApplicationStartedEvent> capture = event -> {
                                                                 logger.setLevel(Level.INFO);
                                                                 logger.addAppender(messages);
                                                             };
        val                                          app     = new SpringApplicationBuilder(SaplNodeApplication.class)
                .bannerMode(Banner.Mode.OFF).listeners(capture);
        try (val context = app.run("--server.port=0", "--server.address=127.0.0.1", "--io.sapl.node.allowNoAuth=true",
                "--io.sapl.node.rsocket.port=0", "--io.sapl.pdp.embedded.configPath=" + directory,
                "--io.sapl.pdp.embedded.policiesPath=" + directory)) {
            val port = context.getBean(RSocketPdpServerLifecycle.class).boundPort();
            assertThat(messages.list).extracting(ILoggingEvent::getFormattedMessage)
                    .contains("RSocket tcp://localhost:" + port);
        } finally {
            logger.detachAppender(messages);
            logger.setLevel(level);
            messages.stop();
        }
    }
}
