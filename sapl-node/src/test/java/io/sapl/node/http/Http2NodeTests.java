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
package io.sapl.node.http;

import static io.sapl.node.http.ApiSwitchTestSupport.DECIDE_ONCE;
import static io.sapl.node.http.ApiSwitchTestSupport.SUBSCRIPTION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Version;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.Banner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.node.SaplNodeApplication;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@Timeout(60)
@DisplayName("HTTP/2 decisions from SAPL Node")
class Http2NodeTests {

    private static Stream<Arguments> protocols() {
        return Stream.of(arguments("h2c", false), arguments("h2", true));
    }

    @MethodSource("protocols")
    @ParameterizedTest(name = "{0}")
    @DisplayName("The node negotiates HTTP/2 and answers a decision request")
    void whenHttp2IsEnabledThenNodeAnswersOverHttp2(String protocol, boolean tls, @TempDir Path directory)
            throws Exception {
        Files.writeString(directory.resolve("allow.sapl"), """
                policy "allow"
                permit true;
                """);
        val identity    = TestTlsMaterial.generate(directory);
        val application = new SpringApplicationBuilder(SaplNodeApplication.class).bannerMode(Banner.Mode.OFF);
        try (val context = (ServletWebServerApplicationContext) application.run("--server.port=0",
                "--server.address=127.0.0.1", "--io.sapl.node.allowNoAuth=true", "--io.sapl.node.rsocket.port=0",
                "--io.sapl.pdp.embedded.configPath=" + directory, "--io.sapl.pdp.embedded.policiesPath=" + directory,
                "--server.http2.enabled=true", "--server.ssl.enabled=" + tls,
                "--server.ssl.key-store=" + identity.keyStoreFile().toUri(),
                "--server.ssl.key-store-password=" + TestTlsMaterial.PASSWORD, "--server.ssl.key-store-type=PKCS12");
                val client = HttpClient.newBuilder().sslContext(identity.clientSslContext()).version(Version.HTTP_2)
                        .build()) {
            val scheme = tls ? "https" : "http";
            val uri    = URI.create(scheme + "://127.0.0.1:" + context.getWebServer().getPort() + DECIDE_ONCE);
            if (!tls) {
                // Negotiate h2c with a bodyless request before sending the subscription.
                val upgrade = HttpRequest.newBuilder(uri.resolve("/actuator/health")).timeout(Duration.ofSeconds(10))
                        .GET().build();
                client.send(upgrade, BodyHandlers.discarding());
            }
            val request  = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(BodyPublishers.ofString(SUBSCRIPTION)).build();
            val response = client.send(request, BodyHandlers.ofString());
            assertThat(response).satisfies(answer -> {
                assertThat(answer.version()).isEqualTo(Version.HTTP_2);
                assertThat(answer.statusCode()).isEqualTo(200);
                assertThat(JsonMapper.builder().build().readTree(answer.body()).path("decision").asString())
                        .isEqualTo("PERMIT");
            });
        }
    }
}
