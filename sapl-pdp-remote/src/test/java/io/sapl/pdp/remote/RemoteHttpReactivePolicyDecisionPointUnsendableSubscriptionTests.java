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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import lombok.val;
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
        pdp.close();
        node.shutdown();
    }

    private static Stream<Arguments> unsendableSubscriptions() {
        val undefined = new AuthorizationSubscription(Value.UNDEFINED, Value.of("read"), Value.of("file"),
                Value.UNDEFINED, Value.EMPTY_OBJECT);
        return Stream.of(arguments("undefined subject", undefined), arguments("excessive nesting", subscription()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsendableSubscriptions")
    @DisplayName("An unencodable subscription ends with one indeterminate decision and no retry")
    void whenSubscriptionCannotBeSentThenItsStreamEndsIndeterminate(String reason, AuthorizationSubscription request) {
        pdp.setMaxRetries(1);
        try (val retry = new CapturedLog(RemotePdpRetry.class)) {
            val decisions = pdp.decide(request);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).expectComplete()
                    .verify(PATIENCE);
            assertThat(retry.messages()).isEmpty();
        }
        assertThat(node.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("the stream of single decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfSingleDecisionsEndsIndeterminate() {
        val decisions = pdp.decide(multiSubscription());
        StepVerifier.create(decisions).expectNext(IdentifiableAuthorizationDecision.INDETERMINATE).expectComplete()
                .verify(PATIENCE);
        assertThat(node.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("the stream of all decisions of a multi-subscription decides INDETERMINATE once and ends")
    void whenMultiSubscriptionCannotBeSentThenItsStreamOfAllDecisionsEndsIndeterminate() {
        val stream = pdp.decideAll(multiSubscription());
        StepVerifier.create(stream).assertNext(
                decisions -> assertThat(decisions).containsExactly(IdentifiableAuthorizationDecision.INDETERMINATE))
                .expectComplete().verify(PATIENCE);
        assertThat(node.getRequestCount()).isZero();
    }
}
