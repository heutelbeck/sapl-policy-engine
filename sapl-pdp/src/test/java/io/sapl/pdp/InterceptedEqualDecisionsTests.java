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
package io.sapl.pdp;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import lombok.val;

import static io.sapl.api.test.pdp.PdpTestHelper.configuration;
import static io.sapl.api.test.pdp.PdpTestHelper.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Timeout(60)
@DisplayName("Decision interceptors and equal decisions in a row")
class InterceptedEqualDecisionsTests {

    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(300);

    @Test
    @DisplayName("An interceptor added to an open decision stream observes the next deny policy")
    void whenAnInterceptorIsAddedThenItObservesDecisionsOnTheOpenStream() throws Exception {
        val intercepted = new CopyOnWriteArrayList<Decision>();
        val broker      = new DefaultFunctionBroker();
        try (val plugins = new MutablePluginsSource(new PluginsBundle(broker));
                val components = PolicyDecisionPointBuilder.withoutDefaults().withNoRepositories()
                        .withPluginsSource(plugins).build()) {
            val source = components.pdpVoterSource();
            source.loadConfiguration(configuration("policy \"allow\" permit"));
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                plugins.publish(new PluginsBundle(broker, List.of(recording(intercepted)), List.of()));
                source.loadConfiguration(configuration("policy \"refuse\" deny"));
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.DENY);
                assertThat(intercepted).contains(Decision.DENY);
            }
        }
    }

    @Test
    @DisplayName("An interceptor added while decideOnce waits for an attribute observes the resulting decision")
    void whenAnInterceptorIsAddedWhileDecideOnceWaitsThenItObservesTheDecision() throws Exception {
        val intercepted = new CopyOnWriteArrayList<Decision>();
        val broker      = new DefaultFunctionBroker();
        try (val plugins = new MutablePluginsSource(new PluginsBundle(broker));
                val attributes = new PolicyInformationPointAttributeBroker();
                val components = PolicyDecisionPointBuilder.withoutDefaults().withNoRepositories()
                        .withAttributeBroker(attributes).withPluginsSource(plugins).build()) {
            val pip = new LevelPip();
            attributes.load(pip);
            val source = components.pdpVoterSource();
            source.loadConfiguration(configuration("policy \"level\" permit <probe.level> > 0;"));
            val sub  = subscription("alice", "read", "file");
            val once = CompletableFuture.supplyAsync(() -> components.pdp().decideOnce(sub),
                    Thread::startVirtualThread);
            pip.opened.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            plugins.publish(new PluginsBundle(broker, List.of(recording(intercepted)), List.of()));
            source.loadConfiguration(configuration("policy \"refuse\" deny"));
            assertThat(once.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS).decision()).isEqualTo(Decision.DENY);
            assertThat(intercepted).containsExactly(Decision.DENY);
        }
    }

    private static DecisionInterceptor recording(List<Decision> decisions) {
        return (decision, timestamp, subscriptionId, sub) -> decisions.add(decision.authorizationDecision().decision());
    }

    @Test
    @DisplayName("when an attribute changes and the decision stays the same then the interceptor sees every evaluation and the PEP gets one decision")
    void whenTheDecisionStaysTheSameThenTheInterceptorSeesEveryEvaluationAndThePepGetsOneDecision() throws Exception {
        val intercepted = new CopyOnWriteArrayList<Decision>();
        val interceptor = recording(intercepted);
        val pip         = new LevelPip();
        val broker      = new PolicyInformationPointAttributeBroker();
        broker.load(pip);
        try (val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker)
                .withNoRepositories().withDecisionInterceptor(interceptor).build()) {
            components.pdpVoterSource().loadConfiguration(configuration("policy \"level\" permit <probe.level> > 0;"));
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                pip.level.put(Value.of(1));
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);

                pip.level.put(Value.of(2));

                await().atMost(LIMIT)
                        .untilAsserted(() -> assertThat(intercepted).containsExactly(Decision.PERMIT, Decision.PERMIT));
                await().during(QUIET).atMost(LIMIT)
                        .untilAsserted(() -> assertThat(List.of(intercepted.size(), decisions.tryNext()))
                                .containsExactly(2, Poll.empty()));
            }
        }
    }

    @PolicyInformationPoint(name = "probe")
    public static final class LevelPip {
        private final CompletableFuture<Void> opened = new CompletableFuture<>();
        private final LatestSlotStream<Value> level  = new LatestSlotStream<>();

        @EnvironmentAttribute
        public Stream<Value> level() {
            opened.complete(null);
            return level;
        }
    }
}
