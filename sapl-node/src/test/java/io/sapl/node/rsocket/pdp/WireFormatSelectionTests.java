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

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_WITHOUT_KEYS;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.TestSocketUtils;

import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketConnector;
import io.rsocket.core.RSocketServer;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.exceptions.UnsupportedSetupException;
import io.rsocket.transport.netty.client.TcpClientTransport;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * The data MIME type of the SETUP frame selects the encoding of all payloads of
 * a connection: protobuf under its two names, the SAPL binary format under its
 * own, and nothing else.
 */
@DisplayName("RSocket data MIME type")
@ExtendWith(MockitoExtension.class)
class WireFormatSelectionTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("alice", "read", "doc");

    @Mock
    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;

    @Mock
    private ReactivePolicyDecisionPoint pdp;

    private final int  port = TestSocketUtils.findAvailableTcpPort();
    private Disposable server;

    @BeforeEach
    void startServer() {
        lenient().when(blockingPdp.decideOnce(any(), any())).thenReturn(AuthorizationDecision.DENY);
        lenient().when(pdp.decide(any(AuthorizationSubscription.class), any()))
                .thenReturn(Flux.just(AuthorizationDecision.PERMIT, AuthorizationDecision.DENY));
        server = RSocketServer.create(new RSocketPdpAcceptor(blockingPdp, pdp, NODE_WITHOUT_KEYS))
                .interceptors(registry -> registry.forConnection(new UnsupportedSetupInterceptor()))
                .bindNow(TcpServerTransport.create(port));
    }

    @AfterEach
    void stopServer() {
        server.dispose();
    }

    /** How a test writes a subscription and reads a decision. */
    interface Codec {
        byte[] write(AuthorizationSubscription subscription) throws IOException;

        AuthorizationDecision read(byte[] decision) throws IOException;
    }

    private static final Codec PROTOBUF = new Codec() {
        @Override
        public byte[] write(AuthorizationSubscription subscription) throws IOException {
            return SaplProtobufCodec.writeAuthorizationSubscription(subscription);
        }

        @Override
        public AuthorizationDecision read(byte[] decision) throws IOException {
            return SaplProtobufCodec.readAuthorizationDecision(decision);
        }
    };

    private static final Codec BINARY = new Codec() {
        @Override
        public byte[] write(AuthorizationSubscription subscription) throws IOException {
            return SaplBinaryCodec.writeAuthorizationSubscription(subscription);
        }

        @Override
        public AuthorizationDecision read(byte[] decision) throws IOException {
            return SaplBinaryCodec.readAuthorizationDecision(decision);
        }
    };

    static Stream<Arguments> spokenMimeTypes() {
        return Stream.of(arguments(WireFormat.PROTOBUF_MIME_TYPE, PROTOBUF),
                arguments(WireFormat.PROTOBUF_MIME_TYPE_ALIAS, PROTOBUF), arguments(SaplBinaryCodec.MIME_TYPE, BINARY));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("spokenMimeTypes")
    @DisplayName("a connection in a format the node speaks is answered in that format on one-shot and stream routes")
    void whenSetupNamesASpokenFormatThenRequestsAreReadAndAnsweredInIt(String mimeType, Codec codec)
            throws IOException {
        val rsocket = connect(mimeType);
        val once    = rsocket.requestResponse(request("decide-once", codec.write(SUBSCRIPTION)))
                .map(answer -> read(codec, answer));
        val stream  = rsocket.requestStream(request("decide", codec.write(SUBSCRIPTION)))
                .map(answer -> read(codec, answer));
        StepVerifier.create(once.concatWith(stream))
                .expectNext(AuthorizationDecision.DENY, AuthorizationDecision.PERMIT, AuthorizationDecision.DENY)
                .expectComplete().verify(PATIENCE);
        rsocket.dispose();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = { "application/json", "APPLICATION/BINARY", "application/protobuf", "application/sapl",
            "application/vnd.sapl.binary;version=1", "APPLICATION/VND.SAPL.BINARY",
            "application/vnd.sapl.value+binary;version=1" })
    @DisplayName("a connection in a data MIME type the node does not speak is refused as unsupported")
    void whenSetupNamesAnotherDataMimeTypeThenConnectionIsRefused(String mimeType) throws IOException {
        // The refusal ends the connection, so no request is sent: the node would close with the
        // request unread, the socket would reset, and the reset may discard the refusal.
        val rsocket = connect(mimeType);
        StepVerifier.create(rsocket.onClose()).expectError(UnsupportedSetupException.class).verify(PATIENCE);
        rsocket.dispose();
    }

    @MethodSource("unreadablePayloads")
    @ParameterizedTest(name = "{0}: {1}")
    @DisplayName("a payload that is not in the format of its connection is refused as invalid, not misread")
    void whenPayloadIsNotInTheFormatOfTheConnectionThenItIsRefusedAsInvalid(String mimeType, String description,
            byte[] payload) {
        val rsocket = connect(mimeType);
        val once    = rsocket.requestResponse(request("decide-once", payload));
        val stream  = rsocket.requestStream(request("decide", payload));
        StepVerifier.create(once).expectError(InvalidException.class).verify(PATIENCE);
        StepVerifier.create(stream).expectError(InvalidException.class).verify(PATIENCE);
        rsocket.dispose();
    }

    static Stream<Arguments> unreadablePayloads() throws IOException {
        val binary   = BINARY.write(SUBSCRIPTION);
        val protobuf = PROTOBUF.write(SUBSCRIPTION);
        return Stream.of(arguments(WireFormat.PROTOBUF_MIME_TYPE, "a binary payload", binary),
                arguments(WireFormat.PROTOBUF_MIME_TYPE, "a truncated payload", truncated(protobuf)),
                arguments(SaplBinaryCodec.MIME_TYPE, "a protobuf payload", protobuf),
                arguments(SaplBinaryCodec.MIME_TYPE, "a truncated payload", truncated(binary)),
                arguments(SaplBinaryCodec.MIME_TYPE, "an empty payload", new byte[0]));
    }

    private static byte[] truncated(byte[] payload) {
        return Arrays.copyOf(payload, payload.length - 1);
    }

    private RSocket connect(String dataMimeType) {
        return RSocketConnector.create().dataMimeType(dataMimeType).connect(TcpClientTransport.create(port))
                .block(PATIENCE);
    }

    private static Payload request(String route, byte[] data) {
        return DefaultPayload.create(data, route.getBytes(StandardCharsets.UTF_8));
    }

    private static AuthorizationDecision read(Codec codec, Payload answer) {
        try {
            val buffer = answer.data();
            val bytes  = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return codec.read(bytes);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            answer.release();
        }
    }
}
