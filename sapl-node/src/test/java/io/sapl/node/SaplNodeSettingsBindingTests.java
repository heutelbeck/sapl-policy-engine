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
package io.sapl.node;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("The documented settings of SAPL Node")
class SaplNodeSettingsBindingTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(NodeSettings.class);

    @EnableConfigurationProperties(SaplNodeProperties.class)
    static class NodeSettings {
    }

    @MethodSource("settings")
    @ParameterizedTest(name = "{0}={1}")
    @DisplayName("take effect under their documented names")
    void whenSettingIsConfiguredThenNodeUsesIt(String name, String value, Function<SaplNodeProperties, Object> setting,
            Object expected) {
        contextRunner.withPropertyValues(name + "=" + value).run(
                context -> assertThat(setting.apply(context.getBean(SaplNodeProperties.class))).isEqualTo(expected));
    }

    static Stream<Arguments> settings() {
        return Stream.of(setting("io.sapl.node.pdp-api.enabled", "false", p -> p.getPdpApi().isEnabled(), false),
                setting("io.sapl.node.openid-authz-api.enabled", "false", p -> p.getOpenidAuthzApi().isEnabled(),
                        false),
                setting("io.sapl.node.attribute-api.enabled", "false", p -> p.getAttributeApi().isEnabled(), false),
                setting("io.sapl.node.attribute-api.max-arguments", "5", p -> p.getAttributeApi().getMaxArguments(), 5),
                setting("io.sapl.node.attribute-api.max-limit", "10", p -> p.getAttributeApi().getMaxLimit(), 10),
                setting("io.sapl.node.attribute-api.max-request-body-bytes", "2048",
                        p -> p.getAttributeApi().getMaxRequestBodyBytes(), 2048L),
                setting("io.sapl.node.keep-alive", "30", SaplNodeProperties::getKeepAlive, 30L),
                setting("io.sapl.node.max-multi-subscription-count", "8",
                        SaplNodeProperties::getMaxMultiSubscriptionCount, 8),
                setting("io.sapl.node.http.max-request-body-bytes", "1024", p -> p.getHttp().getMaxRequestBodyBytes(),
                        1024L),
                setting("io.sapl.node.http.sse.keep-alive-pool-size", "4",
                        p -> p.getHttp().getSse().getKeepAlivePoolSize(), 4),
                setting("io.sapl.node.http.auth-cache.positive-ttl", "1m",
                        p -> p.getHttp().getAuthCache().getPositiveTtl(), Duration.ofMinutes(1)),
                setting("io.sapl.node.http.auth-cache.negative-ttl", "2s",
                        p -> p.getHttp().getAuthCache().getNegativeTtl(), Duration.ofSeconds(2)),
                setting("io.sapl.node.http.auth-cache.max-size", "7", p -> p.getHttp().getAuthCache().getMaxSize(), 7L),
                setting("io.sapl.node.limits.http.sse.max-concurrent-streams", "100",
                        p -> p.getLimits().getHttp().getSse().getMaxConcurrentStreams(), 100),
                setting("io.sapl.node.limits.http.requests-per-second", "200",
                        p -> p.getLimits().getHttp().getRequestsPerSecond(), 200),
                setting("io.sapl.node.limits.rsocket.max-connections", "300",
                        p -> p.getLimits().getRsocket().getMaxConnections(), 300),
                setting("io.sapl.node.limits.rsocket.max-streams-per-connection", "400",
                        p -> p.getLimits().getRsocket().getMaxStreamsPerConnection(), 400),
                setting("io.sapl.node.limits.rsocket.requests-per-second", "500",
                        p -> p.getLimits().getRsocket().getRequestsPerSecond(), 500),
                setting("io.sapl.node.rsocket.enabled", "false", p -> p.getRsocket().isEnabled(), false),
                setting("io.sapl.node.rsocket.address", "0.0.0.0", p -> p.getRsocket().getAddress(), "0.0.0.0"),
                setting("io.sapl.node.rsocket.port", "7001", p -> p.getRsocket().getPort(), 7001),
                setting("io.sapl.node.rsocket.socket-path", "/run/sapl.sock", p -> p.getRsocket().getSocketPath(),
                        "/run/sapl.sock"),
                setting("io.sapl.node.rsocket.max-inbound-payload-size", "33554432",
                        p -> p.getRsocket().getMaxInboundPayloadSize(), 33554432),
                setting("io.sapl.node.rsocket.ssl.bundle", "sapl-bundle", p -> p.getRsocket().getSsl().getBundle(),
                        "sapl-bundle"),
                setting("io.sapl.node.scalar.oauth-client-id", "sapl-node-scalar",
                        p -> p.getScalar().getOauthClientId(), "sapl-node-scalar"),
                setting("io.sapl.node.scalar.oauth-redirect-uri", "https://pdp.example.com/scalar",
                        p -> p.getScalar().getOauthRedirectUri(), "https://pdp.example.com/scalar"));
    }

    private static Arguments setting(String name, String value, Function<SaplNodeProperties, Object> setting,
            Object expected) {
        return arguments(name, value, setting, expected);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("keep their defaults when a section is left empty")
    @ValueSource(strings = { "io.sapl.node.pdp-api", "io.sapl.node.openid-authz-api", "io.sapl.node.attribute-api",
            "io.sapl.node.http", "io.sapl.node.http.sse", "io.sapl.node.http.auth-cache", "io.sapl.node.limits",
            "io.sapl.node.limits.http", "io.sapl.node.limits.http.sse", "io.sapl.node.limits.rsocket",
            "io.sapl.node.rsocket", "io.sapl.node.rsocket.ssl", "io.sapl.node.scalar" })
    void whenSectionIsEmptyThenDefaultsApply(String section) {
        contextRunner.withPropertyValues(section + "=").run(context -> assertThat(context).hasNotFailed()
                .getBean(SaplNodeProperties.class).usingRecursiveComparison().isEqualTo(new SaplNodeProperties()));
    }

    @Test
    @DisplayName("default to both APIs on, RSocket on loopback, and no admission limit")
    void whenNothingIsConfiguredThenDocumentedDefaultsApply() {
        contextRunner.run(context -> assertThat(context.getBean(SaplNodeProperties.class)).satisfies(properties -> {
            assertThat(NodeApis.of(properties)).isEqualTo(new NodeApis(true, true, true, true));
            assertThat(properties.getRsocket()).returns("127.0.0.1", SaplNodeProperties.RSocket::getAddress)
                    .returns(7000, SaplNodeProperties.RSocket::getPort)
                    .returns(false, SaplNodeProperties.RSocket::usesUnixSocket)
                    .returns(false, SaplNodeProperties.RSocket::usesTls);
            assertThat(properties.getLimits().getHttp().getRequestsPerSecond()).isZero();
            assertThat(properties.getHttp().getMaxRequestBodyBytes()).isEqualTo(65536L);
        }));
    }
}
