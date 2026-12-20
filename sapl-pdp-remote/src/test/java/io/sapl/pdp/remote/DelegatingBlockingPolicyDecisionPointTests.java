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

import static io.sapl.api.pdp.AuthorizationDecision.DENY;
import static io.sapl.api.pdp.AuthorizationDecision.PERMIT;
import static io.sapl.api.pdp.StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.model.Poll;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.test.publisher.TestPublisher;

@Timeout(10)
@ExtendWith(MockitoExtension.class)
@DisplayName("Blocking remote decisions")
class DelegatingBlockingPolicyDecisionPointTests {

    private static final AuthorizationSubscription REQUEST = AuthorizationSubscription.of("alice", "read", "record");

    @Mock
    private ReactivePolicyDecisionPoint reactive;

    @InjectMocks
    private DelegatingBlockingPolicyDecisionPoint pdp;

    @Test
    @DisplayName("A paused reader has only the latest decision pending after a burst")
    void whenDecisionsOutpaceTheReaderThenOnlyTheLatestIsAvailable() {
        val burst = Flux.range(0, 100_000).map(index -> index % 2 == 0 ? PERMIT : DENY);
        when(reactive.decide(REQUEST, DEFAULT_PDP_ID)).thenReturn(burst.concatWith(Flux.never()));

        try (val decisions = pdp.decide(REQUEST)) {
            assertThat(decisions).satisfies(stream -> assertThat(stream.awaitNext()).isSameAs(DENY),
                    stream -> assertThat(stream.tryNext()).isEqualTo(Poll.empty()));
        }
    }

    @Test
    @DisplayName("Only the last member update remains readable after completion")
    void whenMembersCompleteThenPollReturnsTheLastUpdateOnce() {
        val group = new MultiAuthorizationSubscription().addSubscription("one", REQUEST).addSubscription("two",
                REQUEST);
        val first = new IdentifiableAuthorizationDecision("one", PERMIT);
        val last  = new IdentifiableAuthorizationDecision("two", DENY);
        when(reactive.decide(group, "tenant")).thenReturn(Flux.just(first, last));

        try (val decisions = pdp.decide(group, "tenant")) {
            assertThat(decisions).satisfies(stream -> assertThat(stream.tryNext()).isEqualTo(Poll.value(last)),
                    stream -> assertThat(stream.awaitNext()).isNull());
        }
    }

    @Test
    @DisplayName("A stream failure leaves the last bundle readable once")
    void whenBundlesFailThenTheLastBundlePrecedesCompletion() {
        val group = new MultiAuthorizationSubscription().addSubscription("one", REQUEST);
        val first = new MultiAuthorizationDecision();
        first.setDecision("one", PERMIT);
        val last = MultiAuthorizationDecision.indeterminate();
        when(reactive.decideAll(group, DEFAULT_PDP_ID))
                .thenReturn(Flux.just(first, last).concatWith(Flux.error(new IllegalStateException())));

        try (val decisions = pdp.decideAll(group)) {
            assertThat(decisions).satisfies(stream -> assertThat(stream.awaitNext()).isSameAs(last),
                    stream -> assertThat(stream.tryNext()).isEqualTo(Poll.done()));
        }
    }

    private enum Signal {
        DECISION,
        COMPLETE,
        CLOSE
    }

    @EnumSource(Signal.class)
    @ParameterizedTest(name = "{0}")
    @DisplayName("A waiting reader wakes on a decision, completion or close")
    void whenWaitingThenReaderWakesOnSignal(Signal signal)
            throws InterruptedException, ExecutionException, TimeoutException {
        val source = TestPublisher.<AuthorizationDecision>create();
        when(reactive.decide(REQUEST, DEFAULT_PDP_ID)).thenReturn(source.flux());

        try (val decisions = pdp.decide(REQUEST)) {
            val read   = new FutureTask<AuthorizationDecision>(decisions::awaitNext);
            val reader = Thread.startVirtualThread(read);
            await().atMost(Duration.ofSeconds(3)).until(() -> reader.getState() == Thread.State.WAITING);
            switch (signal) {
            case DECISION -> source.next(DENY);
            case COMPLETE -> source.complete();
            case CLOSE    -> decisions.close();
            }
            assertThat(read.get(3, SECONDS)).isEqualTo(signal == Signal.DECISION ? DENY : null);
        }
        if (signal != Signal.COMPLETE) {
            source.assertCancelled();
        }
    }
}
