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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import io.rsocket.RSocket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@Timeout(10)
@DisplayName("Closing remote PDP clients")
class RemotePdpCloseTests {

    private static final AuthorizationSubscription REQUEST  = AuthorizationSubscription.of("alice", "read", "file");
    private static final Duration                  PATIENCE = Duration.ofSeconds(3);

    @Test
    @DisplayName("A closed RSocket client makes no attempt and logs nothing")
    void whenClosedBeforeSubscriptionThenNoConnectionIsOpened() {
        val attempts = new AtomicInteger();
        val client   = new RSocketRemotePolicyDecisionPoint(Mono.defer(() -> {
                         attempts.incrementAndGet();
                         return Mono.error(new IOException());
                     }), 1, 2);
        client.close();
        assertClosed(client);
        assertThat(attempts).hasValue(0);
    }

    @Test
    @DisplayName("Disposing the client cancels a pending RSocket connection and ends its stream")
    void whenDisposedDuringConnectThenStreamEnds() {
        val cancellations = new AtomicInteger();
        val connect       = Mono.<RSocket>never().doOnCancel(cancellations::incrementAndGet);
        try (val client = new RSocketRemotePolicyDecisionPoint(connect, 1, 2);
                val log = new CapturedLog(RemotePdpCloseTests.class.getPackageName())) {
            val streams = Flux.merge(client.decide(REQUEST), client.decide(REQUEST));
            StepVerifier.create(streams).then(client::dispose).expectComplete().verify(PATIENCE);
            assertThat(log.messages()).isEmpty();
            assertThat(cancellations).hasValue(1);
        }
    }

    @Test
    @DisplayName("Closing HTTP during recovery ends the stream and stops requests")
    void whenHttpClientClosesThenNoRequestFollows() throws IOException {
        try (val server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(503));
            server.start();
            try (val client = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                    .allowInsecureTransport().build()) {
                val decisions = client.decide(REQUEST);
                StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).then(client::close)
                        .expectComplete().verify(PATIENCE);
                assertClosed(client);
                assertThat(server.getRequestCount()).isOne();
            }
        }
    }

    @Test
    @DisplayName("An empty group completes locally on both transports")
    void whenStreamingAnEmptyGroupThenNoRequestIsSent() throws IOException {
        val attempts = new AtomicInteger();
        try (val server = new MockWebServer(); val rsocket = new RSocketRemotePolicyDecisionPoint(Mono.defer(() -> {
            attempts.incrementAndGet();
            return Mono.error(new IOException());
        }), 1, 2)) {
            server.start();
            try (val http = RemoteHttpReactivePolicyDecisionPoint.builder().baseUrl(server.url("/").toString())
                    .allowInsecureTransport().build()) {
                assertEmptyGroup(rsocket);
                assertEmptyGroup(http);
                assertThat(attempts.get() + server.getRequestCount()).isZero();
            }
        }
    }

    private static void assertEmptyGroup(ReactivePolicyDecisionPoint client) {
        val group    = new MultiAuthorizationSubscription();
        val members  = client.decide(group);
        val bundles  = client.decideAll(group);
        val fallback = MultiAuthorizationDecision.indeterminate();
        StepVerifier.create(members).expectNext(IdentifiableAuthorizationDecision.INDETERMINATE).expectComplete()
                .verify(PATIENCE);
        StepVerifier.create(bundles).expectNext(fallback).expectComplete().verify(PATIENCE);
    }

    private static void assertClosed(ReactivePolicyDecisionPoint client) {
        try (val log = new CapturedLog(RemotePdpCloseTests.class.getPackageName())) {
            val stream = client.decide(REQUEST);
            StepVerifier.create(stream).expectComplete().verify(PATIENCE);
            val response = client.decideOnce(REQUEST);
            StepVerifier.create(response).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                    .verify(PATIENCE);
            assertThat(log.messages()).isEmpty();
        }
    }
}
