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

import static io.sapl.pdp.remote.UnsendableSubscriptions.multiSubscription;
import static io.sapl.pdp.remote.UnsendableSubscriptions.subscription;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.val;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import okhttp3.mockwebserver.MockWebServer;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

/**
 * A subscription that has no JSON can never be sent, however often the client
 * tries. Its stream says so once and ends, instead of trying again without
 * end.
 */
@Timeout(30)
@DisplayName("HTTP remote PDP with a subscription that has no JSON")
class RemoteHttpReactivePolicyDecisionPointUnsendableSubscriptionTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private MockWebServer                         node;
    private RemoteHttpReactivePolicyDecisionPoint pdp;

    @BeforeEach
    void startNodeAndClient() throws IOException {
        node = new MockWebServer();
        node.start();
        pdp = RemotePolicyDecisionPoint.builder().http().baseUrl(node.url("/").toString())
                .withHttpClient(HttpClient.create()).allowInsecureTransport().build();
        pdp.setFirstBackoffMillis(50);
        pdp.setMaxBackOffMillis(100);
    }

    @AfterEach
    void stopNode() throws IOException {
        node.shutdown();
    }

    @Test
    @DisplayName("An undefined subject ends the stream after one indeterminate decision without reconnecting")
    void whenSubjectIsUndefinedThenEncodingFailureIsFinal() {
        val request = new AuthorizationSubscription(Value.UNDEFINED, Value.of("read"), Value.of("file"),
                Value.UNDEFINED, Value.EMPTY_OBJECT);
        pdp.setMaxRetries(1);
        try (val retry = new CapturedLog(RemotePdpRetry.class)) {
            StepVerifier.create(pdp.decide(request)).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                    .verify(PATIENCE);
            assertThat(retry.messages()).isEmpty();
        }
        assertThat(node.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("the stream of a subscription decides INDETERMINATE once and ends, and nothing is sent")
    void whenSubscriptionCannotBeSentThenItsStreamEndsIndeterminate() {
        StepVerifier.create(pdp.decide(subscription())).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                .verify(PATIENCE);
        assertThat(node.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("the stream of single decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfSingleDecisionsEndsIndeterminate() {
        StepVerifier.create(pdp.decide(multiSubscription())).expectNext(IdentifiableAuthorizationDecision.INDETERMINATE)
                .expectComplete().verify(PATIENCE);
        assertThat(node.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("the stream of all decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfAllDecisionsEndsIndeterminate() {
        StepVerifier.create(pdp.decideAll(multiSubscription())).assertNext(
                decisions -> assertThat(decisions).containsExactly(IdentifiableAuthorizationDecision.INDETERMINATE))
                .expectComplete().verify(PATIENCE);
        assertThat(node.getRequestCount()).isZero();
    }
}
