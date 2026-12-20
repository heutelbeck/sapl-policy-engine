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

import static io.rsocket.SocketAcceptor.forRequestStream;
import static io.rsocket.util.DefaultPayload.create;
import static io.sapl.api.binary.SaplBinaryCodec.writeAuthorizationDecision;
import static io.sapl.api.binary.SaplBinaryCodec.writeIdentifiableAuthorizationDecision;
import static io.sapl.api.binary.SaplBinaryCodec.writeMultiAuthorizationDecision;
import static io.sapl.api.pdp.AuthorizationDecision.DENY;
import static io.sapl.api.pdp.AuthorizationDecision.INDETERMINATE;
import static io.sapl.api.pdp.AuthorizationDecision.PERMIT;
import static java.time.Duration.ofMillis;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@Timeout(15)
@DisplayName("RSocket decision stream demand")
class RSocketRemotePolicyDecisionPointWindowTests {

    private static final Duration                  TIMEOUT      = Duration.ofSeconds(5);
    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("alice", "read", "doc");

    private final List<Long>    requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger emitted  = new AtomicInteger();
    private CloseableChannel    server;

    private enum Route {
        SINGLE,
        MULTI,
        MULTI_ALL
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.dispose();
            server.onClose().block(TIMEOUT);
        }
    }

    @EnumSource(Route.class)
    @ParameterizedTest(name = "{0}")
    @DisplayName("Unbounded demand requests 32 decisions and replenishes 16 at a time")
    void whenSubscriberRequestsWithoutLimitThenServerReceivesBoundedRequests(Route route) throws IOException {
        try (val client = connect(route)) {
            val group     = new MultiAuthorizationSubscription().addSubscription("doc", SUBSCRIPTION);
            val decisions = switch (route) {
                          case SINGLE    -> client.decide(SUBSCRIPTION);
                          case MULTI     -> client.decide(group);
                          case MULTI_ALL -> client.decideAll(group);
                          };

            StepVerifier.create(decisions).expectNextCount(49).thenCancel().verify(TIMEOUT);
            assertThat(requests).containsExactly(32L, 16L, 16L);
        }
    }

    @Test
    @DisplayName("The server stops at 32 decisions until the reader takes the 16th")
    void whenReaderPausesThenServerWaitsForHalfAWindowBeforeSendingMore() throws IOException {
        try (val client = connect(Route.SINGLE)) {
            val decisions = client.decide(SUBSCRIPTION);
            StepVerifier.create(decisions, 15).expectNextCount(15).then(() -> assertServerStopsAt(32)).thenRequest(1)
                    .expectNext(DENY).then(() -> assertServerStopsAt(48)).thenCancel().verify(TIMEOUT);
        }
    }

    @Test
    @DisplayName("Reopening a decision stream starts a fresh window")
    void whenServerEndsStreamThenClientRequestsAnotherWindow() throws IOException {
        try (val client = connect(Route.SINGLE)) {
            val decisions = client.decide(SUBSCRIPTION);
            StepVerifier.create(decisions).expectNextCount(49).expectNext(INDETERMINATE, PERMIT).thenCancel()
                    .verify(TIMEOUT);
            assertThat(requests).containsExactly(32L, 16L, 16L, 32L);
        }
    }

    private void assertServerStopsAt(int count) {
        await().during(ofMillis(100)).atMost(TIMEOUT).untilAsserted(() -> assertThat(emitted.get()).isEqualTo(count));
    }

    private RSocketRemotePolicyDecisionPoint connect(Route route) throws IOException {
        val permit = encode(route, PERMIT);
        val deny   = encode(route, DENY);
        server = RSocketServer.create(forRequestStream(request -> {
            request.release();
            // The 49th decision requires a second refill. Alternate verdicts so each reaches the reader.
            return Flux.range(0, 49).map(index -> create(index % 2 == 0 ? permit : deny)).doOnRequest(requests::add)
                    .doOnNext(ignored -> emitted.incrementAndGet());
        })).bindNow(TcpServerTransport.create("127.0.0.1", 0));
        return RSocketRemotePolicyDecisionPoint.builder().host("127.0.0.1").port(server.address().getPort())
                .binaryFormat().allowInsecureTransport().backoff(ofMillis(1), ofMillis(2)).build();
    }

    private static byte[] encode(Route route, AuthorizationDecision decision) throws IOException {
        return switch (route) {
        case SINGLE    -> writeAuthorizationDecision(decision);
        case MULTI     ->
            writeIdentifiableAuthorizationDecision(new IdentifiableAuthorizationDecision("doc", decision));
        case MULTI_ALL -> {
            val bundle = new MultiAuthorizationDecision();
            bundle.setDecision("doc", decision);
            yield writeMultiAuthorizationDecision(bundle);
        }
        };
    }
}
