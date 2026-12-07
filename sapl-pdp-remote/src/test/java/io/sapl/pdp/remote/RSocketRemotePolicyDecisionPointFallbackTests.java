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

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.TestSocketUtils;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.ByteBufUtil;
import io.rsocket.DuplexConnection;
import io.rsocket.RSocketErrorException;
import io.rsocket.ConnectionSetupPayload;
import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.SocketAcceptor;
import io.rsocket.core.RSocketServer;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.exceptions.UnsupportedSetupException;
import io.rsocket.plugins.DuplexConnectionInterceptor;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A client in the SAPL binary format against nodes that do not speak it: one
 * that refuses the data MIME type at SETUP, and one that reads protobuf
 * whatever the data MIME type. The client falls back to protobuf, sends the
 * request again in protobuf, and stays in protobuf for as long as it lives.
 */
@Timeout(30)
@DisplayName("RSocket remote PDP fallback from the binary format to protobuf")
class RSocketRemotePolicyDecisionPointFallbackTests {

    private static final String PROTOBUF = PayloadFormat.PROTOBUF.mimeType();
    private static final String BINARY   = SaplBinaryCodec.MIME_TYPE;

    /**
     * The most subscriptions of a multi-subscription that a node of these tests
     * reads.
     */
    private static final int MAX_SUBSCRIPTIONS = 2;

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private static final String UNSUPPORTED_DATA_MIME_TYPE = "The node of the test does not speak the data MIME type.";

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("alice", "read", "doc");

    private final List<RSocketRemotePolicyDecisionPoint> clients = new ArrayList<>();
    private final List<FormatNode>                       nodes   = new ArrayList<>();

    private final ListAppender<ILoggingEvent> poolLog    = new ListAppender<>();
    private final Logger                      poolLogger = (Logger) LoggerFactory.getLogger(RSocketPool.class);

    @BeforeEach
    void capturePoolLog() {
        poolLog.start();
        poolLogger.addAppender(poolLog);
        poolLogger.setLevel(Level.WARN);
    }

    @AfterEach
    void disposeClientsAndNodes() {
        clients.forEach(RSocketRemotePolicyDecisionPoint::dispose);
        nodes.forEach(FormatNode::stop);
        poolLogger.detachAppender(poolLog);
        poolLogger.setLevel(null);
        poolLog.stop();
    }

    private List<String> fallbackWarnings() {
        return List.copyOf(poolLog.list).stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** What a node of these tests knows of the data formats. */
    enum Knows {
        /** Protobuf and the binary format. It refuses any other data MIME type at SETUP. */
        BINARY_FORMAT,
        /** Protobuf only. It refuses any other data MIME type at SETUP. */
        PROTOBUF_CHECKING_SETUP,
        /** Protobuf only, whatever the data MIME type. */
        PROTOBUF_IGNORING_SETUP
    }

    /** The first request a client sends on its connection. */
    enum FirstRequest {
        DECIDE_ONCE,
        DECIDE_ALL_ONCE,
        DECIDE
    }

    static Stream<Arguments> nodesAndFirstRequests() {
        val cases = new ArrayList<Arguments>();
        for (val request : FirstRequest.values()) {
            cases.add(arguments(Knows.BINARY_FORMAT, request, List.of(BINARY)));
            cases.add(arguments(Knows.PROTOBUF_CHECKING_SETUP, request, List.of(BINARY, PROTOBUF)));
            cases.add(arguments(Knows.PROTOBUF_IGNORING_SETUP, request, List.of(BINARY, PROTOBUF)));
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("nodesAndFirstRequests")
    @DisplayName("The first request of a client is decided, over protobuf if the node does not speak the binary format")
    void whenNodeDoesNotSpeakTheBinaryFormatThenTheFirstRequestIsDecidedOverProtobuf(Knows knows, FirstRequest request,
            List<String> expectedSetups) {
        val node     = start(knows);
        val pdp      = client(node, 1);
        val verdicts = verdicts(pdp, request);
        val expected = request == FirstRequest.DECIDE_ALL_ONCE ? List.of(Decision.PERMIT, Decision.PERMIT)
                : List.of(Decision.PERMIT);
        assertThat(List.of(verdicts, node.setups())).containsExactly(expected, expectedSetups);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Knows.class, names = { "PROTOBUF_CHECKING_SETUP", "PROTOBUF_IGNORING_SETUP" })
    @DisplayName("A client that fell back to protobuf opens its connections in protobuf even after it lost all of them")
    void whenAllConnectionsAfterAFallbackAreLostThenTheClientStaysInProtobuf(Knows knows) {
        val node   = start(knows);
        val pdp    = client(node, 1);
        val before = pdp.decideOnce(SUBSCRIPTION).block(PATIENCE);
        node.closeConnections();
        await().atMost(PATIENCE)
                .until(() -> AuthorizationDecision.PERMIT.equals(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE))
                        && node.setups().size() == 3);
        assertThat(List.of(before, node.setups())).containsExactly(AuthorizationDecision.PERMIT,
                List.of(BINARY, PROTOBUF, PROTOBUF));
    }

    static Stream<Arguments> refusedRequests() {
        return Stream.of(arguments(List.of(List.of("a", "b"), List.of("a", "b", "c")),
                List.of(List.of(Decision.PERMIT, Decision.PERMIT), List.of(Decision.INDETERMINATE)), List.of(BINARY)),
                arguments(List.of(List.of("a", "b", "c")), List.of(List.of(Decision.INDETERMINATE)),
                        List.of(BINARY, PROTOBUF)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedRequests")
    @DisplayName("A node that speaks the binary format and refuses a request makes the client fall back only on a new connection")
    void whenNodeSpeakingTheBinaryFormatRefusesARequestThenTheClientFallsBackOnlyOnANewConnection(
            List<List<String>> requests, List<List<Decision>> expectedVerdicts, List<String> expectedSetups) {
        val node     = start(Knows.BINARY_FORMAT);
        val pdp      = client(node, 1);
        val verdicts = requests.stream()
                .map(ids -> verdictsOf(requireNonNull(pdp.decideAllOnce(multiSubscription(ids)).block(PATIENCE))))
                .toList();
        assertThat(List.of(verdicts, node.setups())).containsExactly(expectedVerdicts, expectedSetups);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("A pool warns once about the fallback and ends with every connection in protobuf")
    @EnumSource(value = Knows.class, names = { "PROTOBUF_CHECKING_SETUP", "PROTOBUF_IGNORING_SETUP" })
    void whenPoolMeetsNodeWithoutTheBinaryFormatThenItWarnsOnceAndEveryConnectionEndsInProtobuf(Knows knows) {
        val connections = 3;
        val node        = start(knows);
        val pdp         = client(node, connections);
        val verdicts    = new ArrayList<AuthorizationDecision>();
        await().atMost(PATIENCE).until(() -> {
            verdicts.add(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE));
            return node.setups().stream().filter(PROTOBUF::equals).count() == connections;
        });
        for (var request = 0; request < 20; request++) {
            verdicts.add(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE));
        }
        assertThat(List.of(verdicts.stream().distinct().toList(), fallbackWarnings()))
                .containsExactly(List.of(AuthorizationDecision.PERMIT), List.of(RSocketPool.WARN_FALLBACK_TO_PROTOBUF));
        assertThat(node.setups()).startsWith(BINARY).hasSizeBetween(connections + 1, 2 * connections)
                .filteredOn(PROTOBUF::equals).hasSize(connections);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Knows.class, names = { "PROTOBUF_CHECKING_SETUP", "PROTOBUF_IGNORING_SETUP" })
    @DisplayName("A client asked for the binary format only does not fall back and its decisions are indeterminate")
    void whenClientIsAskedForTheBinaryFormatOnlyThenItDoesNotFallBack(Knows knows) {
        val node = start(knows);
        val pdp  = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(node.port).binaryFormat().build();
        clients.add(pdp);
        val verdicts = List.of(requireNonNull(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE)),
                requireNonNull(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE)));
        assertThat(List.of(verdicts.stream().distinct().toList(), node.setups().stream().distinct().toList()))
                .containsExactly(List.of(AuthorizationDecision.INDETERMINATE), List.of(BINARY));
    }

    @Test
    @DisplayName("A client asked for protobuf speaks protobuf to a node that speaks the binary format")
    void whenClientIsAskedForProtobufThenItSpeaksProtobuf() {
        val node = start(Knows.BINARY_FORMAT);
        val pdp  = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(node.port).protobufFormat()
                .build();
        clients.add(pdp);
        assertThat(List.of(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE), node.setups()))
                .containsExactly(AuthorizationDecision.PERMIT, List.of(PROTOBUF));
    }

    private FormatNode start(Knows knows) {
        val node = new FormatNode(knows);
        nodes.add(node);
        return node;
    }

    private RSocketRemotePolicyDecisionPoint client(FormatNode node, int connections) {
        val pdp = RSocketRemotePolicyDecisionPoint.builder().host("localhost").port(node.port).connections(connections)
                .build();
        clients.add(pdp);
        return pdp;
    }

    private static List<Decision> verdicts(RSocketRemotePolicyDecisionPoint pdp, FirstRequest request) {
        return switch (request) {
        case DECIDE_ONCE     -> List.of(requireNonNull(pdp.decideOnce(SUBSCRIPTION).block(PATIENCE)).decision());
        case DECIDE_ALL_ONCE ->
            verdictsOf(requireNonNull(pdp.decideAllOnce(multiSubscription(List.of("a", "b"))).block(PATIENCE)));
        case DECIDE          -> List.of(requireNonNull(pdp.decide(SUBSCRIPTION).blockFirst(PATIENCE)).decision());
        };
    }

    private static List<Decision> verdictsOf(MultiAuthorizationDecision decisions) {
        val verdicts = new ArrayList<Decision>();
        decisions.forEach(decision -> verdicts.add(decision.decision().decision()));
        return verdicts;
    }

    private static MultiAuthorizationSubscription multiSubscription(List<String> ids) {
        val subscriptions = new MultiAuthorizationSubscription();
        ids.forEach(id -> subscriptions.addSubscription(id, SUBSCRIPTION));
        return subscriptions;
    }

    /**
     * An RSocket node of the tests that permits every subscription, in protobuf
     * or in the binary format as it knows them, and keeps the data MIME type of
     * each SETUP. A request it cannot read in the format of its connection, or
     * one with more than {@link #MAX_SUBSCRIPTIONS} subscriptions, it refuses as
     * a bad request.
     */
    private static final class FormatNode implements SocketAcceptor {

        private final Knows            knows;
        private final List<String>     setups      = new CopyOnWriteArrayList<>();
        private final List<RSocket>    connections = new CopyOnWriteArrayList<>();
        private final int              port        = TestSocketUtils.findAvailableTcpPort();
        private final CloseableChannel server;

        FormatNode(Knows knows) {
            this.knows  = knows;
            this.server = RSocketServer.create(this)
                    .interceptors(registry -> registry.forConnection(new UnsupportedSetupRelay()))
                    .bindNow(TcpServerTransport.create("localhost", port));
        }

        List<String> setups() {
            return List.copyOf(setups);
        }

        void closeConnections() {
            connections.forEach(RSocket::dispose);
        }

        void stop() {
            server.dispose();
        }

        @Override
        public Mono<RSocket> accept(ConnectionSetupPayload setup, RSocket sendingSocket) {
            val mimeType = setup.dataMimeType();
            setups.add(mimeType);
            connections.add(sendingSocket);
            val readsBinary = knows == Knows.BINARY_FORMAT && BINARY.equals(mimeType);
            if (knows != Knows.PROTOBUF_IGNORING_SETUP && !readsBinary && !PROTOBUF.equals(mimeType)) {
                return Mono.error(new UnsupportedSetupException(UNSUPPORTED_DATA_MIME_TYPE));
            }
            return Mono.just(new RSocket() {
                @Override
                public Mono<Payload> requestResponse(Payload request) {
                    return Mono.fromCallable(() -> permits(readsBinary, request));
                }

                @Override
                public Flux<Payload> requestStream(Payload request) {
                    return Mono.fromCallable(() -> permits(readsBinary, request)).concatWith(Flux.never());
                }
            });
        }

        private static Payload permits(boolean binary, Payload request) {
            try {
                val route = request.getMetadataUtf8();
                val data  = ByteBufUtil.getBytes(request.data());
                return DefaultPayload.create(switch (route) {
                case "decide-once", "decide" -> {
                    if (binary) {
                        SaplBinaryCodec.readAuthorizationSubscription(data);
                        yield SaplBinaryCodec.writeAuthorizationDecision(AuthorizationDecision.PERMIT);
                    }
                    SaplProtobufCodec.readAuthorizationSubscription(data);
                    yield SaplProtobufCodec.writeAuthorizationDecision(AuthorizationDecision.PERMIT);
                }
                default                      -> {
                    val subscriptions = binary
                            ? SaplBinaryCodec.readMultiAuthorizationSubscription(data, MAX_SUBSCRIPTIONS)
                            : SaplProtobufCodec.readMultiAuthorizationSubscription(data, MAX_SUBSCRIPTIONS);
                    val decisions     = new MultiAuthorizationDecision();
                    for (val subscription : subscriptions) {
                        decisions.setDecision(subscription.subscriptionId(), AuthorizationDecision.PERMIT);
                    }
                    yield binary ? SaplBinaryCodec.writeMultiAuthorizationDecision(decisions)
                            : SaplProtobufCodec.writeMultiAuthorizationDecision(decisions);
                }
                });
            } catch (IOException e) {
                throw new InvalidException("Bad request", e);
            } finally {
                request.release();
            }
        }
    }

    /**
     * Sends the refusal of an unsupported data MIME type as
     * {@code UNSUPPORTED_SETUP}: rsocket-java sends every refusal
     * of an acceptor as {@code REJECTED_SETUP} with its message.
     */
    private static final class UnsupportedSetupRelay implements DuplexConnectionInterceptor {

        @Override
        public DuplexConnection apply(Type type, DuplexConnection connection) {
            if (type != Type.SOURCE) {
                return connection;
            }
            return new DuplexConnection() {
                @Override
                public void sendErrorAndClose(RSocketErrorException error) {
                    connection.sendErrorAndClose(UNSUPPORTED_DATA_MIME_TYPE.equals(error.getMessage())
                            ? new UnsupportedSetupException(UNSUPPORTED_DATA_MIME_TYPE)
                            : error);
                }

                @Override
                public void sendFrame(int streamId, ByteBuf frame) {
                    connection.sendFrame(streamId, frame);
                }

                @Override
                public Flux<ByteBuf> receive() {
                    return connection.receive();
                }

                @Override
                public ByteBufAllocator alloc() {
                    return connection.alloc();
                }

                @Override
                public SocketAddress remoteAddress() {
                    return connection.remoteAddress();
                }

                @Override
                public Mono<Void> onClose() {
                    return connection.onClose();
                }

                @Override
                public void dispose() {
                    connection.dispose();
                }

                @Override
                public boolean isDisposed() {
                    return connection.isDisposed();
                }
            };
        }
    }
}
