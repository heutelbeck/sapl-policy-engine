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
package io.sapl.attributes.broker;

import io.sapl.api.attributes.AttributeFinderInvocation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.compiler.document.VoteResult;
import io.sapl.compiler.document.Voter;
import lombok.val;

import static io.sapl.util.SaplTesting.followVotes;
import static io.sapl.compiler.policy.PolicyCompiler.compilePolicy;
import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.evaluationContext;
import static io.sapl.util.SaplTesting.parsePolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Timeout(20)
@DisplayName("Lazy policy evaluation across atomic repository changes")
class LazyRepositoryEvaluationTests {

    private static final Duration LIMIT = Duration.ofSeconds(5);

    @Test
    @DisplayName("an atomic swap after discovering B reevaluates A and cannot grant access from old A and new B")
    void whenAttributesSwapAfterLazyDiscoveryThenThePolicyReevaluatesAAndDropsB() throws Exception {
        // The policy needs A and B, but discovers B lazily.
        // Initially, A=true and B=false, so the correct result is false.
        // After evaluating A and discovering B, but before evaluating B,
        // an atomic update publishes A=false and B=true.
        // If only B were reevaluated while retaining the old A=true,
        // the result would incorrectly be true instead of false.
        // The eval loop must therefore reevaluate A as well. With A=false,
        // the result is false, and B is no longer needed.
        val policy       = lazyPolicy();
        val a            = policy.a();
        val b            = policy.b();
        val aKey         = RepositoryKey.fromInvocation(a);
        val bKey         = RepositoryKey.fromInvocation(b);
        val evaluations  = new CopyOnWriteArrayList<EvaluationRecord>();
        val decisions    = new CopyOnWriteArrayList<Decision>();
        val terminations = new CopyOnWriteArrayList<RuntimeException>();
        val bDiscovered  = new CompletableFuture<Void>();
        val resume       = new CompletableFuture<Void>();
        val pauseOnce    = new AtomicBoolean(true);

        assertThat(policy.evaluate(Value.TRUE, Value.FALSE).vote().authorizationDecision().decision())
                .isEqualTo(Decision.NOT_APPLICABLE);

        try (val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(repository);
                val worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory())) {
            repository
                    .publish(List.of(new BoundValue(aKey, Value.TRUE, null), new BoundValue(bKey, Value.FALSE, null)));
            val opening = worker.submit(() -> followVotes(broker, "lazy-attribute-swap", policy.voter()::evaluate,
                    policy.context(), (result, attributes) -> {
                        evaluations.add(new EvaluationRecord(attributes, result));
                        val vote = result.vote();
                        if (vote != null) {
                            decisions.add(vote.authorizationDecision().decision());
                        }
                        if (vote == null && result.attributeDependencies().contains(b) && pauseOnce.getAndSet(false)) {
                            bDiscovered.complete(null);
                            resume.orTimeout(5, TimeUnit.SECONDS).join();
                        }
                    }, terminations::add));
            try {
                bDiscovered.get(5, TimeUnit.SECONDS);
                assertThat(evaluations).singleElement().satisfies(evaluation -> {
                    assertThat(evaluation.attributes()).containsOnlyKeys(a);
                    assertThat(evaluation.attributes().get(a).value()).isEqualTo(Value.TRUE);
                    assertThat(evaluation.result().vote()).isNull();
                    assertThat(evaluation.result().attributeDependencies().invocations()).containsOnly(a, b);
                });
                repository.publish(
                        List.of(new BoundValue(aKey, Value.FALSE, null), new BoundValue(bKey, Value.TRUE, null)));
            } finally {
                resume.complete(null);
            }

            try (val subscription = opening.get(5, TimeUnit.SECONDS)) {
                // A is evaluated again with its new value. B is not needed any more, whether its
                // binding has arrived by then or not.
                await().atMost(LIMIT).untilAsserted(() -> assertThat(evaluations).anySatisfy(evaluation -> {
                    assertThat(evaluation.attributes().get(a).value()).isEqualTo(Value.FALSE);
                    assertThat(evaluation.result().attributeDependencies().invocations()).containsOnly(a);
                }));
                assertThat(decisions).isNotEmpty().containsOnly(Decision.NOT_APPLICABLE);
                assertThat(evaluations).as("the old A never stands beside the new B").noneSatisfy(evaluation -> {
                    assertThat(evaluation.attributes().get(a).value()).isEqualTo(Value.TRUE);
                    assertThat(evaluation.attributes()).containsKey(b);
                    assertThat(evaluation.attributes().get(b).value()).isEqualTo(Value.TRUE);
                });
                repository.publish(
                        List.of(new BoundValue(aKey, Value.TRUE, null), new BoundValue(bKey, Value.TRUE, null)));
                // B is discovered again and subscribed at the repository. Its binding arrives after that.
                await().atMost(LIMIT).untilAsserted(() -> assertThat(decisions).last().isEqualTo(Decision.PERMIT));
                assertThat(decisions).containsOnly(Decision.NOT_APPLICABLE, Decision.PERMIT);
                assertThat(terminations).isEmpty();
            }
        }
    }

    private static LazyPolicy lazyPolicy() {
        val source  = parsePolicy("""
                policy "Access requires both approvals"
                permit
                    <access.a> && <access.b>;
                """);
        val voter   = compilePolicy(source, compilationContext()).applicabilityAndVote();
        val context = evaluationContext();
        val initial = voter.evaluate(context);
        assertThat(initial.attributeDependencies().invocations()).hasSize(1);
        val a = initial.attributeDependencies().invocations().iterator().next();
        assertThat(a.attributeName().full()).isEqualTo("access.a");
        val next = voter
                .evaluate(context.withAttributeBindings(Map.of(a, new AttributeBinding(Value.TRUE, Instant.EPOCH))));
        assertThat(next.attributeDependencies().invocations()).hasSize(2).contains(a);
        val b = next.attributeDependencies().invocations().stream().filter(invocation -> !invocation.equals(a))
                .findFirst().orElseThrow();
        assertThat(b.attributeName().full()).isEqualTo("access.b");
        return new LazyPolicy(voter, context, a, b);
    }

    private record LazyPolicy(
            Voter voter,
            EvaluationContext context,
            AttributeFinderInvocation a,
            AttributeFinderInvocation b) {
        VoteResult evaluate(Value first, Value second) {
            return voter.evaluate(context.withAttributeBindings(Map.of(a, new AttributeBinding(first, Instant.EPOCH), b,
                    new AttributeBinding(second, Instant.EPOCH))));
        }
    }

    private record EvaluationRecord(Map<AttributeFinderInvocation, AttributeBinding> attributes, VoteResult result) {}
}
