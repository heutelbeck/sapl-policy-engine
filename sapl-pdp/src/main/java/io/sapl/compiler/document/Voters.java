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
package io.sapl.compiler.document;

import io.sapl.api.attributes.AttributeFinderInvocation;

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.BrokerEvalLoops;
import io.sapl.attributes.broker.EvaluationException;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Vote-shaped wrappers around the generic eval-loop helpers in
 * {@link BrokerEvalLoops}: each method drives a Voter against an
 * {@link AttributeBroker} until the first round produces a non-null
 * vote, then returns that vote (or a wrapped form of it).
 */
@UtilityClass
public class Voters {

    /**
     * Bridges the callback-driven {@link AttributeBroker} to a synchronous
     * single-vote pickup. Subscribes to {@code initialAttributeDependencies},
     * runs {@code evaluator} on each set of attribute bindings, and returns the
     * first non-null vote produced. The broker handle is released before
     * this method returns, regardless of outcome.
     *
     * @param broker the attribute broker to subscribe through
     * @param subscriptionId per-evaluation id for the broker
     * @param initialAttributeDependencies the keys to subscribe to initially
     * @param evaluator a callback that evaluates against attribute bindings and
     * returns a fresh {@link VoteResult}; the next attribute dependency set fed
     * back to the broker is taken from {@link VoteResult#attributeDependencies()}
     * @return the first non-null vote produced by the evaluator
     * @throws InterruptedException if the calling thread is interrupted
     * while waiting for the first complete attribute bindings
     */
    public static Vote awaitFirstVote(AttributeBroker broker, String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies,
            BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, VoteResult> evaluator)
            throws InterruptedException, EvaluationException {
        return BrokerEvalLoops.awaitFirstResult(broker, subscriptionId, initialAttributeDependencies, evaluator,
                (r, bindings) -> r.vote(), r -> r.attributeDependencies());
    }

    /**
     * Traced variant of {@link #awaitFirstVote}. Returns the first
     * round whose {@link VoteResult#vote()} is non-null,
     * wrapped as a {@link TracedVote} carrying the emit timestamp
     * (read from {@code timestampSource}) and the attribute bindings of its attribute dependencies.
     */
    public static TracedVote awaitFirstTracedVote(AttributeBroker broker, String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies,
            BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, VoteResult> evaluator,
            InstantSource timestampSource) throws InterruptedException, EvaluationException {
        return BrokerEvalLoops
                .awaitFirstResult(
                        broker, subscriptionId, initialAttributeDependencies, evaluator, (r,
                                bindings) -> r.vote() == null ? null
                                        : new TracedVote(r.vote(), timestampSource.instant(),
                                                r.attributeDependencies().reads(), readAttributeBindings(r, bindings)),
                        r -> r.attributeDependencies());
    }

    /**
     * Coverage-instrumented analogue of {@link #awaitFirstVote}. Drives
     * a {@link io.sapl.compiler.policy.CoverageVoter}-backed evaluator
     * and returns the first {@link VoteResultWithCoverage} whose
     * {@link VoteResult#vote()} is non-null, packaged as a
     * {@link VoteWithCoverage}.
     */
    public static VoteWithCoverage awaitFirstVoteWithCoverage(AttributeBroker broker, String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies,
            BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, VoteResultWithCoverage> evaluator)
            throws InterruptedException, EvaluationException {
        return BrokerEvalLoops.awaitFirstResult(broker, subscriptionId, initialAttributeDependencies, evaluator,
                (r, bindings) -> r.voteResult().vote() == null ? null
                        : new VoteWithCoverage(r.voteResult().vote(), r.coverage()),
                r -> r.voteResult().attributeDependencies());
    }

    /**
     * Returns the attribute bindings for everything the evaluation read, see
     * {@link io.sapl.api.model.AttributeDependencies#reads()}.
     */
    public static Map<AttributeFinderInvocation, AttributeBinding> readAttributeBindings(VoteResult result,
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        val reads    = result.attributeDependencies().reads();
        val filtered = new HashMap<AttributeFinderInvocation, AttributeBinding>(reads.size());
        for (val key : reads.keySet()) {
            val entry = attributeBindings.get(key);
            if (entry != null) {
                filtered.put(key, entry);
            }
        }
        return Map.copyOf(filtered);
    }
}
