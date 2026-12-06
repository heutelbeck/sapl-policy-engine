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
package io.sapl.pdp.remote;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.gen.OctetKeyPairGenerator;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.tcp.TcpServer;
import tools.jackson.databind.json.JsonMapper;

@Timeout(30)
@DisplayName("Secrets of subscriptions sealed by the remote PDP clients")
class SubscriptionSecretsSealingTests {

    private static final OctetKeyPair KEY     = SecretSealing.generateRecipientKey();
    private static final ObjectValue  SECRETS = ObjectValue.builder().put("apiKey", Value.of("x"))
            .put("nested", ObjectValue.builder().put("port", Value.of(1)).build()).build();
    private static final Duration     WAIT    = Duration.ofSeconds(5);

    static Stream<Arguments> transports() {
        return Stream.of(arguments("HTTP", (Function<@Nullable OctetKeyPair, Transport>) HttpTransport::new),
                arguments("RSocket", (Function<@Nullable OctetKeyPair, Transport>) RSocketTransport::new));
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("With sealSecretsWith the secrets of a subscription leave the client sealed to the key of the PDP")
    void whenSealingThenSentSecretsAreSealedToTheKey(String name, Function<@Nullable OctetKeyPair, Transport> open)
            throws Exception {
        try (val transport = open.apply(KEY.toPublicJWK())) {
            val sent = transport.decideOnce(subscription(SECRETS)).secrets().expose();
            assertThat(ValueSealer.hasSealedShape(sent)).isTrue();
            assertThat(ValueSealer.unseal(KEY, sent)).isEqualTo(SECRETS);
        }
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("With sealSecretsWith the secrets of every subscription of a multi-subscription leave the client sealed")
    void whenSealingThenEverySubscriptionOfMultiIsSealed(String name, Function<@Nullable OctetKeyPair, Transport> open)
            throws Exception {
        val multi = new MultiAuthorizationSubscription().addSubscription("a", subscription(SECRETS))
                .addSubscription("b", subscription(ObjectValue.builder().put("token", Value.of("t")).build()));
        try (val transport = open.apply(KEY.toPublicJWK())) {
            val sent = transport.decideAllOnce(multi);
            for (val identifiable : sent) {
                val original = Objects.requireNonNull(multi.getSubscription(identifiable.subscriptionId()));
                val secrets  = identifiable.subscription().secrets().expose();
                assertThat(ValueSealer.hasSealedShape(secrets)).isTrue();
                assertThat(ValueSealer.unseal(KEY, secrets)).isEqualTo(original.secrets().expose());
            }
            assertThat(sent).hasSize(2);
        }
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Secrets that are already sealed leave the client unchanged")
    void whenSecretsAlreadySealedThenSentUnchanged(String name, Function<@Nullable OctetKeyPair, Transport> open)
            throws Exception {
        val sealed = ValueSealer.seal(KEY.toPublicJWK(), SECRETS);
        try (val transport = open.apply(KEY.toPublicJWK())) {
            assertThat(transport.decideOnce(subscription(sealed)).secrets().expose()).isEqualTo(sealed);
        }
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Secrets that cannot be sealed are never sent and the decision is INDETERMINATE")
    void whenSecretsCannotBeSealedThenNothingSentAndIndeterminate(String name,
            Function<@Nullable OctetKeyPair, Transport> open) throws Exception {
        val unsealable = ObjectValue.builder().put("apiKey", Value.of("x")).put("missing", Value.UNDEFINED).build();
        try (val transport = open.apply(KEY.toPublicJWK())) {
            assertThat(transport.decision(subscription(unsealable))).isEqualTo(AuthorizationDecision.INDETERMINATE);
            assertThat(transport.sentAnything()).isFalse();
        }
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("With sealSecretsWith a subscription without secrets leaves the client unchanged")
    void whenSealingAndNoSecretsThenSubscriptionSentUnchanged(String name,
            Function<@Nullable OctetKeyPair, Transport> open) throws Exception {
        val subscription = subscription(Value.EMPTY_OBJECT);
        try (val transport = open.apply(KEY.toPublicJWK())) {
            assertThat(transport.decideOnce(subscription)).isEqualTo(subscription);
        }
    }

    @MethodSource("transports")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Without sealSecretsWith the secrets leave the client as given")
    void whenNotSealingThenSecretsSentAsGiven(String name, Function<@Nullable OctetKeyPair, Transport> open)
            throws Exception {
        try (val transport = open.apply(null)) {
            assertThat(transport.decideOnce(subscription(SECRETS)).secrets().expose()).isEqualTo(SECRETS);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableKeys")
    @DisplayName("A key that cannot seal for a PDP is rejected when the client is configured")
    void whenKeyUnusableThenRejected(String name, Consumer<@Nullable OctetKeyPair> sealSecretsWith,
            @Nullable OctetKeyPair key, String expectedMessage) {
        assertThatThrownBy(() -> sealSecretsWith.accept(key)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(expectedMessage);
    }

    static Stream<Arguments> unusableKeys() throws JOSEException {
        val                                    ed25519   = new OctetKeyPairGenerator(Curve.Ed25519).keyID("k")
                .generate().toPublicJWK();
        val                                    withoutId = new OctetKeyPairGenerator(Curve.X25519).generate()
                .toPublicJWK();
        val                                    keys      = List.of(
                arguments("null", null, SubscriptionSealing.ERROR_KEY_NULL),
                arguments("not X25519", ed25519, SubscriptionSealing.ERROR_KEY_NOT_X25519),
                arguments("without key id", withoutId, SubscriptionSealing.ERROR_KEY_WITHOUT_ID));
        final Consumer<@Nullable OctetKeyPair> http      = key -> RemotePolicyDecisionPoint.builder().http()
                .sealSecretsWith(key);
        final Consumer<@Nullable OctetKeyPair> rsocket   = key -> RemotePolicyDecisionPoint.builder().rsocket()
                .sealSecretsWith(key);
        return keys.stream().map(Arguments::get)
                .flatMap(key -> Stream.of(arguments("HTTP, " + key[0], http, key[1], key[2]),
                        arguments("RSocket, " + key[0], rsocket, key[1], key[2])));
    }

    private static AuthorizationSubscription subscription(ObjectValue secrets) {
        return new AuthorizationSubscription(Value.of("subject"), Value.of("action"), Value.of("resource"), Value.NULL,
                secrets);
    }

    interface Transport extends AutoCloseable {

        AuthorizationSubscription decideOnce(AuthorizationSubscription subscription) throws Exception;

        MultiAuthorizationSubscription decideAllOnce(MultiAuthorizationSubscription subscriptions) throws Exception;

        @Nullable
        AuthorizationDecision decision(AuthorizationSubscription subscription);

        boolean sentAnything() throws InterruptedException;
    }

    private static final class HttpTransport implements Transport {

        private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

        private final MockWebServer                         server = new MockWebServer();
        private final RemoteHttpReactivePolicyDecisionPoint pdp;

        HttpTransport(@Nullable OctetKeyPair key) {
            try {
                server.start();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            val builder = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                    .withHttpClient(HttpClient.create());
            if (key != null) {
                builder.sealSecretsWith(key);
            }
            pdp = builder.build();
        }

        @Override
        public AuthorizationSubscription decideOnce(AuthorizationSubscription subscription) throws Exception {
            server.enqueue(new MockResponse().setBody("{\"decision\":\"PERMIT\"}").setHeader(HttpHeaders.CONTENT_TYPE,
                    MediaType.APPLICATION_JSON_VALUE));
            pdp.decideOnce(subscription).block(WAIT);
            return MAPPER.readValue(sentBody(), AuthorizationSubscription.class);
        }

        @Override
        public MultiAuthorizationSubscription decideAllOnce(MultiAuthorizationSubscription subscriptions)
                throws Exception {
            server.enqueue(new MockResponse().setBody("{}").setHeader(HttpHeaders.CONTENT_TYPE,
                    MediaType.APPLICATION_JSON_VALUE));
            pdp.decideAllOnce(subscriptions).block(WAIT);
            return MAPPER.readValue(sentBody(), MultiAuthorizationSubscription.class);
        }

        @Override
        public @Nullable AuthorizationDecision decision(AuthorizationSubscription subscription) {
            return pdp.decideOnce(subscription).block(WAIT);
        }

        @Override
        public boolean sentAnything() throws InterruptedException {
            return server.takeRequest(1, SECONDS) != null;
        }

        private String sentBody() throws InterruptedException {
            return Objects.requireNonNull(server.takeRequest(5, SECONDS)).getBody().readUtf8();
        }

        @Override
        public void close() throws IOException {
            server.shutdown();
        }
    }

    private static final class RSocketTransport implements Transport {

        private final AtomicReference<byte[]>          received = new AtomicReference<>();
        private final CloseableChannel                 server;
        private final RSocketRemotePolicyDecisionPoint pdp;

        RSocketTransport(@Nullable OctetKeyPair key) {
            server = Objects.requireNonNull(RSocketServer.create((setup, sending) -> Mono.just(new RSocket() {
                @Override
                public Mono<Payload> requestResponse(Payload payload) {
                    val data  = payload.getData();
                    val bytes = new byte[data.remaining()];
                    data.get(bytes);
                    received.set(bytes);
                    payload.release();
                    return Mono.fromCallable(() -> DefaultPayload
                            .create(SaplProtobufCodec.writeAuthorizationDecision(AuthorizationDecision.PERMIT)));
                }
            })).bind(TcpServerTransport.create(TcpServer.create().host("127.0.0.1").port(0))).block(WAIT));
            val builder = RemotePolicyDecisionPoint.builder().rsocket().host("127.0.0.1")
                    .port(server.address().getPort()).protobufFormat();
            if (key != null) {
                builder.sealSecretsWith(key);
            }
            pdp = builder.build();
        }

        @Override
        public AuthorizationSubscription decideOnce(AuthorizationSubscription subscription) throws IOException {
            pdp.decideOnce(subscription).block(WAIT);
            return SaplProtobufCodec.readAuthorizationSubscription(received.get());
        }

        @Override
        public MultiAuthorizationSubscription decideAllOnce(MultiAuthorizationSubscription subscriptions)
                throws IOException {
            pdp.decideAllOnce(subscriptions).block(WAIT);
            return SaplProtobufCodec.readMultiAuthorizationSubscription(received.get());
        }

        @Override
        public @Nullable AuthorizationDecision decision(AuthorizationSubscription subscription) {
            return pdp.decideOnce(subscription).block(WAIT);
        }

        @Override
        public boolean sentAnything() {
            return received.get() != null;
        }

        @Override
        public void close() {
            pdp.dispose();
            server.dispose();
            server.onClose().block(WAIT);
        }
    }
}
