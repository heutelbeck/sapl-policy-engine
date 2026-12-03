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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RemotePDPPropertiesValidationTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(EnablePropertiesInApplicationTestRunnerConfiguration.class);

    @EnableConfigurationProperties(RemotePDPProperties.class)
    static class EnablePropertiesInApplicationTestRunnerConfiguration {

    }

    @Test
    void whenValidHttpPropertiesPresent_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=http",
                "io.sapl.pdp.remote.host=https://localhost:8443", "io.sapl.pdp.remote.bearerToken=aApiKey")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenInvalidHostPropertyPresent_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=ht tps://loc alhost:8443",
                        "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenHostPropertyMissing_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=",
                        "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenKeyPropertyMissing_thenConfigurationFails() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.host=https://localhost:8443", "io.sapl.pdp.remote.key=",
                "io.sapl.pdp.remote.secret=aSecret").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenSecretPropertyMissing_thenConfigurationFails() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.host=https://localhost:8443",
                "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenInvalidTypePropertyPresent_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=other", "io.sapl.pdp.remote.host=https://localhost:8443",
                        "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenValidRSocketPropertiesPresent_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.bearerToken=aApiKey", "io.sapl.pdp.remote.tls=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenValidRSocketSocketPathPropertiesPresent_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket",
                "io.sapl.pdp.remote.socketPath=/tmp/sapl.sock", "io.sapl.pdp.remote.bearerToken=aApiKey")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenRSocketHostMissing_thenConfigurationFails() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=",
                "io.sapl.pdp.remote.bearerToken=aApiKey").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenRSocketPortOutOfRange_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                        "io.sapl.pdp.remote.port=0", "io.sapl.pdp.remote.bearerToken=aApiKey")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenRSocketWithTokenRelay_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                        "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.tokenRelay=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenHttpOauth2RegistrationPresent_thenConfigurationBeanIsPresent() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=https://localhost:8443",
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenRSocketOauth2RegistrationPresent_thenConfigurationBeanIsPresent() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                        "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.tls=true",
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenOauth2CombinedWithBasic_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=https://localhost:8443",
                        "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret",
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenOauth2CombinedWithBearerToken_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=https://localhost:8443",
                        "io.sapl.pdp.remote.bearer-token=aToken",
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenOauth2CombinedWithTokenRelay_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=https://localhost:8443",
                        "io.sapl.pdp.remote.tokenRelay=true",
                        "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenHttpCredentialsOverPlaintext_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=http", "io.sapl.pdp.remote.host=http://localhost:8080",
                        "io.sapl.pdp.remote.key=aKey", "io.sapl.pdp.remote.secret=aSecret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenHttpCredentialsOverPlaintextWithAllowInsecure_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=http",
                "io.sapl.pdp.remote.host=http://localhost:8080", "io.sapl.pdp.remote.key=aKey",
                "io.sapl.pdp.remote.secret=aSecret", "io.sapl.pdp.remote.allowInsecureHttp=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenRSocketCredentialsWithoutTls_thenConfigurationFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                        "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.bearerToken=aApiKey")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void whenRSocketCredentialsWithTls_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.bearerToken=aApiKey", "io.sapl.pdp.remote.tls=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void whenRSocketCredentialsWithoutTlsButAllowInsecure_thenConfigurationBeanIsPresent() {
        contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.bearerToken=aApiKey",
                "io.sapl.pdp.remote.allowInsecureHttp=true").run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("the rsocket transport keeps one connection and chooses the payload format itself unless configured")
    void whenRSocketPoolAndFormatAreNotConfiguredThenOneConnectionAndAutomaticFormat() {
        rsocket().run(context -> assertThat(context.getBean(RemotePDPProperties.class)).satisfies(properties -> {
            assertThat(properties.getConnections()).isEqualTo(1);
            assertThat(properties.getFormat()).isEqualTo(RemotePDPProperties.FORMAT_AUTO);
        }));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { RemotePDPProperties.FORMAT_AUTO, RemotePDPProperties.FORMAT_BINARY,
            RemotePDPProperties.FORMAT_PROTOBUF })
    @DisplayName("the rsocket transport accepts each payload format and a pool of connections")
    void whenRSocketFormatIsKnownThenConfigurationIsAccepted(String format) {
        rsocket("io.sapl.pdp.remote.format=" + format, "io.sapl.pdp.remote.connections=4")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "io.sapl.pdp.remote.format=json", "io.sapl.pdp.remote.format=BINARY",
            "io.sapl.pdp.remote.format=", "io.sapl.pdp.remote.connections=0", "io.sapl.pdp.remote.connections=-1" })
    @DisplayName("the rsocket transport refuses an unknown payload format and a pool without connections")
    void whenRSocketFormatOrPoolIsInvalidThenConfigurationFails(String property) {
        rsocket(property).run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner rsocket(String... properties) {
        return contextRunner.withPropertyValues("io.sapl.pdp.remote.type=rsocket", "io.sapl.pdp.remote.host=localhost",
                "io.sapl.pdp.remote.port=7000", "io.sapl.pdp.remote.bearerToken=aApiKey", "io.sapl.pdp.remote.tls=true")
                .withPropertyValues(properties);
    }
}
