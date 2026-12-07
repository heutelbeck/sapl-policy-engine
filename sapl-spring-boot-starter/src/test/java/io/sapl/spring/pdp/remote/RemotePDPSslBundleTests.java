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

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.netty.handler.ssl.SslContextBuilder;
import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import reactor.netty.tcp.TcpServer;

@DisplayName("Remote PDP trusting the node through an SSL bundle")
class RemotePDPSslBundleTests {

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("subject", "action",
            "resource");
    private static final Duration                  PATIENCE     = Duration.ofSeconds(10);
    private static final String                    PERMIT_JSON  = """
            {"decision":"PERMIT"}""";

    @TempDir
    static Path tlsDirectory;

    private static TestTlsMaterial  nodeTls;
    private static CloseableChannel rsocketNode;
    private static DisposableServer httpNode;

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RemotePDPAutoConfiguration.class, SslAutoConfiguration.class))
            .withPropertyValues("io.sapl.pdp.remote.enabled=true", "io.sapl.pdp.remote.bearer-token=anApiKey",
                    "spring.ssl.bundle.pem.node.truststore.certificate=file:" + nodeTls.certificateFile());

    @BeforeAll
    static void startNodes() throws IOException {
        nodeTls = TestTlsMaterial.generate(tlsDirectory);
        val sslContext = SslContextBuilder.forServer(nodeTls.keyManagerFactory()).build();
        val decision   = SaplProtobufCodec.writeAuthorizationDecision(AuthorizationDecision.PERMIT);
        rsocketNode = RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
                        @Override
                        public Mono<Payload> requestResponse(Payload payload) {
                            payload.release();
                            return Mono.just(DefaultPayload.create(decision));
                        }
                    }))
                .bind(TcpServerTransport.create(
                        TcpServer.create().host("localhost").port(0).secure(spec -> spec.sslContext(sslContext))))
                .blockOptional(PATIENCE).orElseThrow();
        httpNode    = HttpServer.create().host("localhost").port(0).secure(spec -> spec.sslContext(sslContext))
                .route(routes -> routes.post("/api/pdp/decide-once", (request, response) -> response
                        .header("Content-Type", "application/json").sendString(Mono.just(PERMIT_JSON))))
                .bindNow(PATIENCE);
    }

    @AfterAll
    static void stopNodes() {
        rsocketNode.dispose();
        httpNode.disposeNow(PATIENCE);
    }

    static Stream<Arguments> transports() {
        return Stream.of(
                arguments("rsocket",
                        (IntFunction<String[]>) port -> new String[] { "io.sapl.pdp.remote.type=rsocket",
                                "io.sapl.pdp.remote.host=localhost", "io.sapl.pdp.remote.port=" + port,
                                "io.sapl.pdp.remote.format=protobuf", "io.sapl.pdp.remote.tls=true" },
                        true),
                arguments("http", (IntFunction<String[]>) port -> new String[] { "io.sapl.pdp.remote.type=http",
                        "io.sapl.pdp.remote.host=https://localhost:" + port }, false));
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A node whose certificate the SSL bundle trusts answers with its decision")
    void whenBundleTrustsNodeThenDecisionArrives(String transport, IntFunction<String[]> endpoint, boolean rsocket) {
        contextRunner.withPropertyValues(endpoint.apply(port(rsocket)))
                .withPropertyValues("io.sapl.pdp.remote.ssl-bundle=node")
                .run(context -> assertThat(
                        context.getBean(ReactivePolicyDecisionPoint.class).decideOnce(SUBSCRIPTION).block(PATIENCE))
                        .isEqualTo(AuthorizationDecision.PERMIT));
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A node whose certificate nothing trusts is not spoken to")
    void whenNothingTrustsNodeThenDecisionIsIndeterminate(String transport, IntFunction<String[]> endpoint,
            boolean rsocket) {
        contextRunner.withPropertyValues(endpoint.apply(port(rsocket)))
                .withPropertyValues("io.sapl.pdp.remote.timeout=1s")
                .run(context -> assertThat(
                        context.getBean(ReactivePolicyDecisionPoint.class).decideOnce(SUBSCRIPTION).block(PATIENCE))
                        .isEqualTo(AuthorizationDecision.INDETERMINATE));
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("An SSL bundle that does not exist stops the application from starting")
    void whenBundleDoesNotExistThenContextFails(String transport, IntFunction<String[]> endpoint, boolean rsocket) {
        contextRunner.withPropertyValues(endpoint.apply(port(rsocket)))
                .withPropertyValues("io.sapl.pdp.remote.ssl-bundle=missing")
                .run(context -> assertThat(context).hasFailed());
    }

    private static int port(boolean rsocket) {
        if (rsocket) {
            return rsocketNode.address().getPort();
        }
        return httpNode.port();
    }
}
