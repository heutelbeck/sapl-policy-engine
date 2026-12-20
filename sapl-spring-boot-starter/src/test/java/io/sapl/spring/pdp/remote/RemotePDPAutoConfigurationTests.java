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
package io.sapl.spring.pdp.remote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint;
import io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.spring.pdp.embedded.InterceptorAutoConfiguration;
import io.sapl.spring.pdp.embedded.PDPAutoConfiguration;
import io.sapl.spring.pdp.embedded.PdpObjectMapperAutoConfiguration;
import lombok.val;

class RemotePDPAutoConfigurationTests {

    // The starter wraps the client to explain its refusals in properties.
    private static final String CLIENT         = "client";
    private static final String ENABLED        = "io.sapl.pdp.remote.enabled=true";
    private static final String HTTP           = "io.sapl.pdp.remote.type=http";
    private static final String HTTPS_HOST     = "io.sapl.pdp.remote.host=https://localhost:8443";
    private static final String RSOCKET        = "io.sapl.pdp.remote.type=rsocket";
    private static final String RSOCKET_HOST   = "io.sapl.pdp.remote.host=localhost";
    private static final String RSOCKET_PORT   = "io.sapl.pdp.remote.port=7000";
    private static final String SOCKET_PATH    = "io.sapl.pdp.remote.socket-path=/tmp/sapl-pdp.sock";
    private static final String BEARER_TOKEN   = "io.sapl.pdp.remote.bearerToken=anApiKey";
    private static final String NO_TLS         = "io.sapl.pdp.remote.tls=false";
    private static final String ALLOW_INSECURE = "io.sapl.pdp.remote.allow-insecure-transport=true";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RemotePDPAutoConfiguration.class));

    @Configuration
    static class StubClientRegistrationRepositoryConfiguration {

        @Bean
        ReactiveClientRegistrationRepository clientRegistrationRepository() {
            val registration = ClientRegistration.withRegistrationId("sapl-pdp").clientId("sapl-pdp-client")
                    .clientSecret("secret").authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .tokenUri("https://example.invalid/token").build();
            return new InMemoryReactiveClientRegistrationRepository(registration);
        }
    }

    static Stream<Arguments> validConfigurations() {
        return Stream.of(
                arguments("http basic", RemoteHttpReactivePolicyDecisionPoint.class, false,
                        new String[] { HTTP, HTTPS_HOST, "io.sapl.pdp.remote.key=aKey",
                                "io.sapl.pdp.remote.secret=aSecret", ENABLED }),
                arguments("http api key", RemoteHttpReactivePolicyDecisionPoint.class, false,
                        new String[] { HTTP, ENABLED, HTTPS_HOST, BEARER_TOKEN }),
                arguments("http ignoring certificates", RemoteHttpReactivePolicyDecisionPoint.class, false,
                        new String[] { HTTP, ENABLED, HTTPS_HOST, "io.sapl.pdp.remote.key=aKey",
                                "io.sapl.pdp.remote.secret=aSecret", "io.sapl.pdp.remote.ignoreCertificates=true" }),
                arguments("rsocket basic", RSocketRemotePolicyDecisionPoint.class, false,
                        new String[] { RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT, "io.sapl.pdp.remote.key=aKey",
                                "io.sapl.pdp.remote.secret=aSecret" }),
                arguments("rsocket tls", RSocketRemotePolicyDecisionPoint.class, false,
                        new String[] { RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN,
                                "io.sapl.pdp.remote.tls=true" }),
                arguments("rsocket ignoring certificates", RSocketRemotePolicyDecisionPoint.class, false,
                        new String[] { RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN,
                                "io.sapl.pdp.remote.ignoreCertificates=true" }),
                arguments("http oauth2 with registration bean", RemoteHttpReactivePolicyDecisionPoint.class, true,
                        new String[] { HTTP, ENABLED, HTTPS_HOST,
                                "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp" }),
                arguments("rsocket oauth2 with registration bean", RSocketRemotePolicyDecisionPoint.class, true,
                        new String[] { RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT,
                                "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp" }),
                arguments("http credentials over plaintext explicitly allowed",
                        RemoteHttpReactivePolicyDecisionPoint.class, false,
                        new String[] { HTTP, ENABLED, "io.sapl.pdp.remote.host=http://localhost:8080",
                                "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret", ALLOW_INSECURE }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validConfigurations")
    @DisplayName("when the configuration is valid then the remote pdp is present")
    void whenConfigurationIsValidThenTheRemotePdpIsPresent(String description, Class<?> expectedPdp,
            boolean withClientRegistrations, String[] properties) {
        val runner           = contextRunner.withPropertyValues(properties);
        val configuredRunner = withClientRegistrations
                ? runner.withUserConfiguration(StubClientRegistrationRepositoryConfiguration.class)
                : runner;
        configuredRunner.run(context -> assertThat(context).hasNotFailed().getBean(ReactivePolicyDecisionPoint.class)
                .extracting(CLIENT).isInstanceOf(expectedPdp));
    }

    @Test
    @DisplayName("an enabled remote PDP replaces the embedded PDP without disabling it separately")
    void whenRemotePdpEnabledThenTheEmbeddedPdpStaysOff() {
        new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(PdpObjectMapperAutoConfiguration.class, PDPAutoConfiguration.class,
                                InterceptorAutoConfiguration.class, RemotePDPAutoConfiguration.class))
                .withPropertyValues(ENABLED, RSOCKET_HOST, BEARER_TOKEN)
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(PDPAutoConfiguration.class)
                        .doesNotHaveBean(InterceptorAutoConfiguration.class).getBean(ReactivePolicyDecisionPoint.class)
                        .extracting(CLIENT).isInstanceOf(RSocketRemotePolicyDecisionPoint.class));
    }

    static Stream<Arguments> rsocketSecurity() {
        return Stream.of(arguments("TCP defaults to RSocket with TLS", true, new String[] { RSOCKET_HOST }),
                arguments("allowing plaintext does not disable TLS", true,
                        new String[] { RSOCKET, RSOCKET_HOST, ALLOW_INSECURE }),
                arguments("plaintext TCP requires an explicit opt-in", false,
                        new String[] { RSOCKET, RSOCKET_HOST, NO_TLS, ALLOW_INSECURE }),
                arguments("a Unix domain socket defaults to plaintext", false, new String[] { RSOCKET, SOCKET_PATH }),
                arguments("a Unix domain socket accepts TLS", true,
                        new String[] { RSOCKET, SOCKET_PATH, "io.sapl.pdp.remote.tls=true" }),
                arguments("a Unix domain socket accepts explicit plaintext", false,
                        new String[] { RSOCKET, SOCKET_PATH, NO_TLS }));
    }

    @MethodSource("rsocketSecurity")
    @ParameterizedTest(name = "{0}")
    @DisplayName("RSocket uses the TLS setting or the default for the endpoint")
    void whenRSocketIsConfiguredThenTlsMatchesTheEndpoint(String description, boolean tls, String[] properties) {
        contextRunner.withPropertyValues(ENABLED, BEARER_TOKEN).withPropertyValues(properties).run(context -> {
            assertThat(context).hasNotFailed().getBean(ReactivePolicyDecisionPoint.class).extracting(CLIENT)
                    .isInstanceOf(RSocketRemotePolicyDecisionPoint.class);
            assertThat(context.getBean(RemotePDPProperties.class).useRSocketTls()).isEqualTo(tls);
        });
    }

    @Test
    @DisplayName("an rsocket connection over a unix domain socket starts without allow-insecure-transport and without a warning")
    void whenSocketPathThenRemotePdpStartsWithoutOptInAndWithoutWarning() {
        val appender = new ListAppender<ILoggingEvent>();
        val loggers  = List.of((Logger) LoggerFactory.getLogger(RemotePDPAutoConfiguration.class),
                (Logger) LoggerFactory.getLogger(RSocketRemotePolicyDecisionPoint.class));
        appender.start();
        loggers.forEach(logger -> {
            logger.addAppender(appender);
            logger.setLevel(Level.WARN);
            logger.setAdditive(false);
        });
        try {
            contextRunner.withPropertyValues(RSOCKET, ENABLED, SOCKET_PATH, BEARER_TOKEN)
                    .run(context -> assertThat(context).hasNotFailed().getBean(ReactivePolicyDecisionPoint.class)
                            .extracting(CLIENT).isInstanceOf(RSocketRemotePolicyDecisionPoint.class));
            assertThat(List.copyOf(appender.list)).isEmpty();
        } finally {
            loggers.forEach(logger -> {
                logger.detachAppender(appender);
                logger.setLevel(null);
                logger.setAdditive(true);
            });
            appender.stop();
        }
    }

    static Stream<Arguments> remoteTimings() {
        val http    = List.of(HTTP, ENABLED, HTTPS_HOST, BEARER_TOKEN);
        val rsocket = List.of(RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN,
                "io.sapl.pdp.remote.tls=true");
        return Stream.of(arguments("http", http, 250, 30_000), arguments("http", http, 61_000, 90_000),
                arguments("rsocket", rsocket, 250, 30_000));
    }

    @MethodSource("remoteTimings")
    @ParameterizedTest(name = "{0} with backoff from {2} to {3} ms")
    @DisplayName("the configured backoff and timeout are the ones the remote pdp uses")
    void whenBackoffAndTimeoutAreConfiguredThenTheRemotePdpUsesThem(String transport, List<String> properties,
            int first, int max) {
        contextRunner.withPropertyValues(properties.toArray(String[]::new))
                .withPropertyValues("io.sapl.pdp.remote.first-backoff=" + first + "ms",
                        "io.sapl.pdp.remote.max-backoff=" + max + "ms", "io.sapl.pdp.remote.timeout=2s")
                .run(context -> assertThat(context).hasNotFailed().getBean(ReactivePolicyDecisionPoint.class)
                        .extracting(CLIENT).extracting("firstBackoffMillis", "maxBackOffMillis", "timeoutMillis")
                        .containsExactly(first, max, 2_000));
    }

    static Stream<Arguments> rejectedConfigurations() {
        return Stream.of(
                arguments("http credentials over plaintext not allowed",
                        new String[] { HTTP, ENABLED, "io.sapl.pdp.remote.host=http://localhost:8080",
                                "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret" }),
                arguments("rsocket credentials without tls not allowed",
                        new String[] { RSOCKET, ENABLED, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN, NO_TLS }),
                arguments("oauth2 registration id set but no repository bean", new String[] { HTTP, ENABLED, HTTPS_HOST,
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp" }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedConfigurations")
    @DisplayName("when the configuration is rejected then the context fails")
    void whenConfigurationIsRejectedThenContextFails(String description, String[] properties) {
        contextRunner.withPropertyValues(properties).run(context -> assertThat(context).hasFailed());
    }

}
