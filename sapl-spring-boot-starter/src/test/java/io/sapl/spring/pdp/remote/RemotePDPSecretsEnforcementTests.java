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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.NestedTestConfiguration;
import org.springframework.test.context.NestedTestConfiguration.EnclosingConfiguration;

import com.sun.net.httpserver.HttpServer;

import io.sapl.spring.config.EnableReactiveSaplMethodSecurity;
import io.sapl.spring.config.EnableSaplMethodSecurity;
import io.sapl.spring.method.metadata.PreEnforce;
import io.sapl.spring.testsupport.SaplPepTestApp;
import lombok.val;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * A method secured with {@code @PreEnforce} whose subscription holds secrets,
 * enforced against a remote PDP that has neither the key of the PDP nor the
 * opt-in for unsealed secrets.
 */
@DisplayName("Secrets of subscriptions at a remote PDP without a key")
class RemotePDPSecretsEnforcementTests {

    private static final String   DISTINCT_SECRET = "distinct-secret-7c21e4";
    private static final String   SECRETS         = "{'apiKey':'" + DISTINCT_SECRET + "'}";
    private static final Duration WAIT            = Duration.ofSeconds(5);

    private static final AtomicInteger OPENINGS        = new AtomicInteger();
    private static final AtomicInteger REQUESTS_AT_PDP = new AtomicInteger();
    private static final HttpServer    PDP             = startPdp();

    private static HttpServer startPdp() {
        try {
            val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                REQUESTS_AT_PDP.incrementAndGet();
                val answer = "{\"decision\":\"PERMIT\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, answer.length);
                exchange.getResponseBody().write(answer);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopPdp() {
        PDP.stop(0);
    }

    private static void remotePdpWithoutKey(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.remote.enabled", () -> "true");
        registry.add("io.sapl.pdp.remote.type", () -> "http");
        registry.add("io.sapl.pdp.remote.host", () -> "http://127.0.0.1:" + PDP.getAddress().getPort());
        registry.add("io.sapl.pdp.remote.bearer-token", () -> "aToken");
        registry.add("io.sapl.pdp.remote.allow-insecure-transport", () -> "true");
    }

    @Nested
    @WithMockUser("armitage")
    @DisplayName("on the blocking path")
    @SpringBootTest(classes = BlockingApp.class)
    @NestedTestConfiguration(EnclosingConfiguration.OVERRIDE)
    class Blocking {

        @Autowired
        Vault vault;

        @DynamicPropertySource
        static void remotePdp(DynamicPropertyRegistry registry) {
            remotePdpWithoutKey(registry);
        }

        @BeforeEach
        void reset() {
            REQUESTS_AT_PDP.set(0);
            OPENINGS.set(0);
        }

        @Test
        @DisplayName("the call fails with an explanation in properties before the PDP is asked, the method is not invoked and nothing leaks")
        void whenSecretsWithoutKeyThenCallFailsAndNothingLeaks() {
            assertThatThrownBy(vault::open).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RemotePDPAutoConfiguration.ERROR_SECRETS_WITHOUT_SEAL_TO);
            assertThat(new int[] { OPENINGS.get(), REQUESTS_AT_PDP.get() }).containsExactly(0, 0);
        }
    }

    @Nested
    @WithMockUser("armitage")
    @DisplayName("on the reactive path")
    @SpringBootTest(classes = ReactiveApp.class)
    @NestedTestConfiguration(EnclosingConfiguration.OVERRIDE)
    class Reactive {

        @Autowired
        ReactiveVault vault;

        @DynamicPropertySource
        static void remotePdp(DynamicPropertyRegistry registry) {
            remotePdpWithoutKey(registry);
        }

        @BeforeEach
        void reset() {
            REQUESTS_AT_PDP.set(0);
            OPENINGS.set(0);
        }

        @Test
        @DisplayName("the call fails with an explanation in properties before the PDP is asked, the method is not invoked and nothing leaks")
        void whenSecretsWithoutKeyThenCallFailsAndNothingLeaks() {
            StepVerifier.create(vault.open())
                    .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalStateException.class)
                            .hasMessage(RemotePDPAutoConfiguration.ERROR_SECRETS_WITHOUT_SEAL_TO))
                    .verify(WAIT);
            assertThat(new int[] { OPENINGS.get(), REQUESTS_AT_PDP.get() }).containsExactly(0, 0);
        }
    }

    static class Vault {

        @PreEnforce(action = "'open'", secrets = SECRETS)
        public String open() {
            OPENINGS.incrementAndGet();
            return DISTINCT_SECRET;
        }
    }

    static class ReactiveVault {

        @PreEnforce(action = "'open'", secrets = SECRETS)
        public Mono<String> open() {
            OPENINGS.incrementAndGet();
            return Mono.just(DISTINCT_SECRET);
        }
    }

    @SaplPepTestApp
    @EnableSaplMethodSecurity
    static class BlockingApp {

        @Bean
        Vault vault() {
            return new Vault();
        }
    }

    @SaplPepTestApp
    @EnableReactiveSaplMethodSecurity
    static class ReactiveApp {

        @Bean
        ReactiveVault reactiveVault() {
            return new ReactiveVault();
        }
    }
}
