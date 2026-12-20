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

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.api.stream.QueueStream;
import io.sapl.api.stream.Stream;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Adapter exposing a reactive remote {@link ReactivePolicyDecisionPoint}
 * through the blocking {@link StreamingPolicyDecisionPoint} surface.
 * <p>
 * One-shot decisions block on the underlying {@link Mono}. Streaming
 * decisions reach a {@link QueueStream} that cancels the subscription
 * when closed.
 */
@Slf4j
public final class DelegatingBlockingPolicyDecisionPoint implements StreamingPolicyDecisionPoint {

    static final String WARN_DECISION_STREAM_FAILED = "Remote PDP decision stream terminated with {}.";

    private final ReactivePolicyDecisionPoint reactive;

    /**
     * Adapts a reactive remote PDP for blocking callers.
     *
     * @param reactive the remote PDP to delegate to
     */
    public DelegatingBlockingPolicyDecisionPoint(ReactivePolicyDecisionPoint reactive) {
        this.reactive = reactive;
    }

    @Override
    public AuthorizationDecision decideOnce(AuthorizationSubscription subscription, String pdpId) {
        return reactive.decideOnce(subscription, pdpId).block();
    }

    @Override
    public Stream<AuthorizationDecision> decide(AuthorizationSubscription subscription, String pdpId) {
        return bridge(reactive.decide(subscription, pdpId));
    }

    @Override
    public Stream<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription subscription, String pdpId) {
        return bridge(reactive.decide(subscription, pdpId));
    }

    @Override
    public Stream<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription subscription, String pdpId) {
        return bridge(reactive.decideAll(subscription, pdpId));
    }

    private static <T> Stream<T> bridge(Flux<T> source) {
        val queue = new QueueStream<T>();
        // The remote PDP has already emitted INDETERMINATE. Only the error type is safe to log.
        val subscription = source.subscribe(queue::put, error -> {
            log.warn(WARN_DECISION_STREAM_FAILED, error.getClass().getSimpleName());
            queue.complete();
        }, queue::complete);
        queue.onClose(subscription::dispose);
        return queue;
    }
}
