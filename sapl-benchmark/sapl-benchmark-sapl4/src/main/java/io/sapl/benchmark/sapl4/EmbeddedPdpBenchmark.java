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
package io.sapl.benchmark.sapl4;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.model.Value;
import io.sapl.api.model.ObjectValue;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.pdp.PDPComponents;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.reactive.pdp.ReactivePolicyDecisionPointBuilder;
import lombok.val;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * JMH benchmark for the embedded Policy Decision Point. Each trial builds a
 * fresh PDP from the selected scenario. Subscriptions are cycled round-robin
 * across iterations to avoid JIT optimizing for a single constant input.
 * <p>
 * This class is public because JMH's code generator requires public access to
 * {@code @State} classes and {@code @Benchmark} methods.
 */
@State(Scope.Benchmark)
public class EmbeddedPdpBenchmark {

    @Param({})
    public String scenarioName;

    @Param({ "AUTO" })
    public String indexingStrategy;

    @Param({ "false" })
    public String unrollInOperator;

    @Param({ "42" })
    public String seed;

    private MultiplexingBlockingPolicyDecisionPoint blockingPdp;
    private ReactivePolicyDecisionPoint             reactivePdp;
    private AuthorizationSubscription[]             subscriptions;
    private PDPComponents                           components;
    private final AtomicInteger                     subscriptionIndex = new AtomicInteger(0);

    /**
     * Builds the PDP of the selected scenario for the trial.
     */
    @Setup(Level.Trial)
    public void setup() {
        val scenario = ScenarioFactory.create(scenarioName, Long.parseLong(seed));
        val flags    = ObjectValue.builder().put("indexing", Value.of(indexingStrategy.toUpperCase()))
                .put("unrollInOperator", Value.of(Boolean.parseBoolean(unrollInOperator))).build();
        components    = scenario.buildPdp(flags);
        blockingPdp   = components.pdp();
        reactivePdp   = ReactivePolicyDecisionPointBuilder.from(components).pdp();
        subscriptions = scenario.subscriptions().toArray(AuthorizationSubscription[]::new);
    }

    /**
     * Releases the PDP of the trial.
     */
    @TearDown(Level.Trial)
    public void tearDown() {
        if (components != null) {
            components.close();
        }
    }

    /**
     * Baseline: returns a constant decision with no PDP evaluation. Measures
     * the JMH harness overhead ceiling.
     *
     * @return a constant PERMIT decision
     */
    @Benchmark
    public AuthorizationDecision noOp() {
        return AuthorizationDecision.PERMIT;
    }

    /**
     * Evaluates a single authorization decision against the blocking PDP
     * (no Reactor pipeline in the path). Cycles through subscriptions
     * round-robin.
     *
     * @return the authorization decision
     */
    @Benchmark
    public AuthorizationDecision decideOnceBlocking() {
        return blockingPdp.decideOnce(nextSubscription());
    }

    /**
     * Evaluates a single authorization decision against the reactive PDP
     * by subscribing to the {@link reactor.core.publisher.Flux} stream
     * and taking the first element. Measures the Reactor adapter
     * overhead on top of the same underlying evaluation.
     *
     * @return the authorization decision
     */
    @Benchmark
    public AuthorizationDecision decideStreamFirst() {
        return reactivePdp.decide(nextSubscription()).blockFirst();
    }

    private AuthorizationSubscription nextSubscription() {
        val index = subscriptionIndex.getAndIncrement();
        return subscriptions[Integer.remainderUnsigned(index, subscriptions.length)];
    }

}
