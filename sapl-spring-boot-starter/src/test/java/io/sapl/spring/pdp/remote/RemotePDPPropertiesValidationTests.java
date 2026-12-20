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

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import lombok.val;

class RemotePDPPropertiesValidationTests {

    private static final String HTTP           = "io.sapl.pdp.remote.type=http";
    private static final String HTTPS_HOST     = "io.sapl.pdp.remote.host=https://localhost:8443";
    private static final String PLAIN_HOST     = "io.sapl.pdp.remote.host=http://localhost:8080";
    private static final String RSOCKET        = "io.sapl.pdp.remote.type=rsocket";
    private static final String RSOCKET_HOST   = "io.sapl.pdp.remote.host=localhost";
    private static final String RSOCKET_PORT   = "io.sapl.pdp.remote.port=7000";
    private static final String KEY            = "io.sapl.pdp.remote.key=aKey";
    private static final String SECRET         = "io.sapl.pdp.remote.secret=aSecret";
    private static final String BEARER_TOKEN   = "io.sapl.pdp.remote.bearerToken=aApiKey";
    private static final String TLS            = "io.sapl.pdp.remote.tls=true";
    private static final String NO_TLS         = "io.sapl.pdp.remote.tls=false";
    private static final String OAUTH2         = "io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp";
    private static final String TOKEN_RELAY    = "io.sapl.pdp.remote.tokenRelay=true";
    private static final String ALLOW_INSECURE = "io.sapl.pdp.remote.allowInsecureTransport=true";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(EnablePropertiesInApplicationTestRunnerConfiguration.class);

    @EnableConfigurationProperties(RemotePDPProperties.class)
    static class EnablePropertiesInApplicationTestRunnerConfiguration {

    }

    static Stream<Arguments> validConfigurations() {
        return Stream.of(arguments("http with bearer token", new String[] { HTTP, HTTPS_HOST, BEARER_TOKEN }),
                arguments("rsocket with tls", new String[] { RSOCKET, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN, TLS }),
                arguments("rsocket over a socket path",
                        new String[] { RSOCKET, "io.sapl.pdp.remote.socketPath=/tmp/sapl.sock", BEARER_TOKEN }),
                arguments("http with oauth2 registration", new String[] { HTTP, HTTPS_HOST, OAUTH2 }),
                arguments("rsocket with oauth2 registration",
                        new String[] { RSOCKET, RSOCKET_HOST, RSOCKET_PORT, TLS, OAUTH2 }),
                arguments("http credentials over plaintext with allow insecure",
                        new String[] { HTTP, PLAIN_HOST, KEY, SECRET, ALLOW_INSECURE }),
                arguments("rsocket with default tls", new String[] { RSOCKET, RSOCKET_HOST, BEARER_TOKEN }),
                arguments("rsocket credentials without tls but allow insecure",
                        new String[] { RSOCKET, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN, NO_TLS, ALLOW_INSECURE }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validConfigurations")
    @DisplayName("when the properties are valid then the configuration bean is present")
    void whenPropertiesAreValidThenConfigurationBeanIsPresent(String description, String[] properties) {
        contextRunner.withPropertyValues(properties).run(context -> assertThat(context).hasNotFailed());
    }

    static Stream<Arguments> invalidConfigurations() {
        return Stream.of(
                arguments("invalid host",
                        new String[] { HTTP, "io.sapl.pdp.remote.host=ht tps://loc alhost:8443", KEY, SECRET }),
                arguments("host missing", new String[] { HTTP, "io.sapl.pdp.remote.host=", KEY, SECRET }),
                arguments("key missing", new String[] { HTTP, HTTPS_HOST, "io.sapl.pdp.remote.key=", SECRET }),
                arguments("secret missing", new String[] { HTTP, HTTPS_HOST, KEY, "io.sapl.pdp.remote.secret=" }),
                arguments("invalid type", new String[] { "io.sapl.pdp.remote.type=other", HTTPS_HOST, KEY, SECRET }),
                arguments("rsocket host missing", new String[] { RSOCKET, "io.sapl.pdp.remote.host=", BEARER_TOKEN }),
                arguments("rsocket port out of range",
                        new String[] { RSOCKET, RSOCKET_HOST, "io.sapl.pdp.remote.port=0", BEARER_TOKEN }),
                arguments("rsocket with token relay",
                        new String[] { RSOCKET, RSOCKET_HOST, RSOCKET_PORT, TOKEN_RELAY }),
                arguments("oauth2 combined with basic", new String[] { HTTP, HTTPS_HOST, KEY, SECRET, OAUTH2 }),
                arguments("oauth2 combined with bearer token",
                        new String[] { HTTP, HTTPS_HOST, "io.sapl.pdp.remote.bearer-token=aToken", OAUTH2 }),
                arguments("oauth2 combined with token relay", new String[] { HTTP, HTTPS_HOST, TOKEN_RELAY, OAUTH2 }),
                arguments("http credentials over plaintext", new String[] { HTTP, PLAIN_HOST, KEY, SECRET }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidConfigurations")
    @DisplayName("when the properties are invalid then the configuration fails")
    void whenPropertiesAreInvalidThenConfigurationFails(String description, String[] properties) {
        contextRunner.withPropertyValues(properties).run(context -> assertThat(context).hasFailed());
    }

    static Stream<Arguments> invalidRSocketEndpoints() {
        return Stream.of(
                arguments("plaintext TCP without permission", RemotePDPProperties.ERROR_INSECURE_TRANSPORT,
                        new String[] { RSOCKET, RSOCKET_HOST, NO_TLS }),
                arguments("HTTPS URL without an explicit type", RemotePDPProperties.ERROR_HOST_URL_RSOCKET,
                        new String[] { HTTPS_HOST }),
                arguments("HTTP URL with RSocket", RemotePDPProperties.ERROR_HOST_URL_RSOCKET,
                        new String[] { RSOCKET, PLAIN_HOST }),
                arguments("RSocket URL instead of a hostname", RemotePDPProperties.ERROR_HOST_URL_RSOCKET,
                        new String[] { RSOCKET, "io.sapl.pdp.remote.host=rsocket://localhost" }),
                arguments("URL alongside a Unix domain socket", RemotePDPProperties.ERROR_HOST_URL_RSOCKET,
                        new String[] { RSOCKET, HTTPS_HOST, "io.sapl.pdp.remote.socket-path=/tmp/sapl.sock" }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRSocketEndpoints")
    @DisplayName("An invalid RSocket endpoint stops startup with the configuration error")
    void whenRSocketEndpointIsInvalidThenStartupFails(String description, String error, String[] properties) {
        contextRunner.withPropertyValues(BEARER_TOKEN).withPropertyValues(properties)
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .isInstanceOf(BindValidationException.class).hasMessageContaining(error));
    }

    @Test
    @DisplayName("the rsocket transport keeps one connection and chooses the payload format itself unless configured")
    void whenRSocketPoolAndFormatAreNotConfiguredThenOneConnectionAndAutomaticFormat() {
        rsocket().run(context -> assertThat(context.getBean(RemotePDPProperties.class)).satisfies(
                properties -> assertThat(properties.getConnections()).isEqualTo(1),
                properties -> assertThat(properties.getFormat()).isEqualTo(RemotePDPProperties.FORMAT_AUTO)));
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

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { HTTP, RSOCKET })
    @DisplayName("a backoff set in both bounds and a timeout are accepted on either transport")
    void whenBackoffAndTimeoutAreValidThenConfigurationIsAccepted(String transport) {
        contextRunner.withPropertyValues(transport, HTTP.equals(transport) ? HTTPS_HOST : RSOCKET_HOST, BEARER_TOKEN,
                TLS, "io.sapl.pdp.remote.first-backoff=1ms", "io.sapl.pdp.remote.max-backoff=1ms",
                "io.sapl.pdp.remote.timeout=1ms").run(context -> assertThat(context).hasNotFailed());
    }

    static Stream<Arguments> invalidTimings() {
        return Stream.of(arguments("first backoff without maximum", new String[] { "first-backoff=1s" }),
                arguments("maximum backoff without first", new String[] { "max-backoff=1s" }),
                arguments("zero first backoff", new String[] { "first-backoff=0ms", "max-backoff=1s" }),
                arguments("negative first backoff", new String[] { "first-backoff=-1ms", "max-backoff=1s" }),
                arguments("maximum below first backoff", new String[] { "first-backoff=2s", "max-backoff=1s" }),
                arguments("maximum backoff beyond the range", new String[] { "first-backoff=1s", "max-backoff=30d" }),
                arguments("zero timeout", new String[] { "timeout=0ms" }),
                arguments("negative timeout", new String[] { "timeout=-1ms" }),
                arguments("timeout beyond the range", new String[] { "timeout=30d" }));
    }

    @MethodSource("invalidTimings")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a backoff or timeout the client cannot use stops the configuration")
    void whenBackoffOrTimeoutIsInvalidThenConfigurationFails(String description, String[] timings) {
        val properties = Stream.of(timings).map(timing -> "io.sapl.pdp.remote." + timing).toArray(String[]::new);
        rsocket(properties).run(context -> assertThat(context).hasFailed());
    }

    static Stream<Arguments> invalidSslBundles() {
        return Stream.of(
                arguments("ssl bundle with ignored certificates",
                        new String[] { HTTP, HTTPS_HOST, BEARER_TOKEN, "io.sapl.pdp.remote.ssl-bundle=node",
                                "io.sapl.pdp.remote.ignore-certificates=true" }),
                arguments("ssl bundle with a plaintext http host", new String[] { HTTP, PLAIN_HOST, BEARER_TOKEN,
                        ALLOW_INSECURE, "io.sapl.pdp.remote.ssl-bundle=node" }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSslBundles")
    @DisplayName("an ssl bundle that cannot take effect stops the configuration")
    void whenSslBundleCannotTakeEffectThenConfigurationFails(String description, String[] properties) {
        contextRunner.withPropertyValues(properties).run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("an ssl bundle secures rsocket credentials without the tls flag")
    void whenRSocketHasSslBundleThenCredentialsNeedNoInsecureOptIn() {
        contextRunner.withPropertyValues(RSOCKET, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN,
                "io.sapl.pdp.remote.ssl-bundle=node").run(context -> assertThat(context).hasNotFailed());
    }

    private ApplicationContextRunner rsocket(String... properties) {
        return contextRunner.withPropertyValues(RSOCKET, RSOCKET_HOST, RSOCKET_PORT, BEARER_TOKEN, TLS)
                .withPropertyValues(properties);
    }
}
