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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.Transaction;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.compiler.document.VoteResult;
import lombok.val;

import static io.sapl.api.test.pdp.PdpTestHelper.subscription;
import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static io.sapl.util.SaplTesting.followVotes;
import static java.util.Objects.requireNonNull;
import static io.sapl.compiler.policy.PolicyCompiler.compilePolicy;
import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.evaluationContext;
import static io.sapl.util.SaplTesting.parsePolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(20)
@DisplayName("Lazy policy reevaluation while an external attribute is pending")
class PendingAttributeReevaluationTests {

    private static final String PENDING_B = "<access.b[{initialTimeOutMs: 60000, retries: 0}]>";

    @MethodSource("lazyPolicies")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a changed A makes pending B unnecessary without waiting for B to deliver")
    void whenAChangesWhileBIsPendingThenThePolicyCanDropB(String description, String condition, Value initialA,
            Value changedA, Value releasedB, boolean establishPermit, Decision expected) throws Exception {
        val source  = parsePolicy("""
                policy "Access while an external approval is pending"
                permit
                    %s;
                """.formatted(condition));
        val voter   = compilePolicy(source, compilationContext()).applicabilityAndVote();
        val context = evaluationContext();
        val initial = voter.evaluate(context);
        assertThat(initial.attributeDependencies().invocations()).hasSize(1);
        val a = initial.attributeDependencies().invocations().iterator().next();
        assertThat(a.attributeName().full()).isEqualTo("access.a");
        val aKey         = AttributeAddress.fromInvocation(a);
        val cKey         = new AttributeAddress(null, "access.c", List.of());
        val evaluations  = new CopyOnWriteArrayList<EvaluationRecord>();
        val decisions    = new CopyOnWriteArrayList<Decision>();
        val terminations = new CopyOnWriteArrayList<RuntimeException>();
        val beforeB      = new CompletableFuture<EvaluationRecord>();
        val completed    = new CompletableFuture<EvaluationRecord>();

        // The compiled policy itself can finish from the changed A without any B value.
        val independent = voter
                .evaluate(context.withAttributeBindings(Map.of(a, new AttributeBinding(changedA, Instant.EPOCH))));
        assertThat(independent.attributeDependencies().invocations()).containsOnly(a);
        assertThat(independent.vote().authorizationDecision().decision()).isEqualTo(expected);

        try (val pip = new PendingPip();
                val repository = new InMemoryAttributeRepository();
                val broker = new PolicyInformationPointAttributeBroker(registryOf(repository))) {
            broker.load(pip);
            repository.publish(Transaction.of(context.pdpId(), new Put(aKey, initialA), new Put(cKey, Value.TRUE)));
            try (val subscription = followVotes(broker, "pending-b", voter::evaluate, context, (result, inputs) -> {
                val evaluation = new EvaluationRecord(inputs, result);
                evaluations.add(evaluation);
                if (result.vote() != null) {
                    decisions.add(result.vote().authorizationDecision().decision());
                    if (result.attributeDependencies().invocations().equals(Set.of(a))
                            && changedA.equals(inputs.get(a).value())) {
                        completed.complete(evaluation);
                        if (pip.delivered.get() == 0) {
                            beforeB.complete(evaluation);
                        }
                    }
                }
            }, terminations::add)) {
                if (establishPermit) {
                    // An attribute that is discovered by an evaluation is subscribed at the repository afterwards.
                    await().atMost(Duration.ofSeconds(5))
                            .untilAsserted(() -> assertThat(decisions).containsExactly(Decision.PERMIT));
                    repository.publish(Transaction.of(context.pdpId(), new Put(cKey, Value.FALSE)));
                }
                // Discovery can return while the finder connects. Change A once B is connected and still has no value.
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(pip.opened).hasValue(1));
                assertThat(pip.delivered).hasValue(0);
                assertThat(evaluations).last().satisfies(evaluation -> {
                    assertThat(evaluation.result().vote()).isNull();
                    assertThat(evaluation.result().attributeDependencies().invocations())
                            .extracting(invocation -> invocation.attributeName().full())
                            .contains("access.a", "access.b");
                    assertThat(evaluation.inputs().keySet()).extracting(invocation -> invocation.attributeName().full())
                            .doesNotContain("access.b");
                });

                repository.publish(Transaction.of(context.pdpId(), new Put(aKey, changedA)));
                val withoutB         = beforeB.completeOnTimeout(null, 1, TimeUnit.SECONDS).get(2, TimeUnit.SECONDS);
                val decisionsBeforeB = List.copyOf(decisions);
                if (withoutB == null) {
                    // Deliver B only after observing the gap, to prove the same policy still progresses.
                    pip.emit(releasedB);
                }
                val finalResult = requireNonNull(completed.get(5, TimeUnit.SECONDS).result());
                val finalVote   = requireNonNull(finalResult.vote());
                assertThat(finalResult.attributeDependencies().invocations()).containsOnly(a);
                assertThat(finalVote.authorizationDecision().decision()).isEqualTo(expected);
                assertThat(terminations).isEmpty();
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(pip.closed).hasValue(1));
                assertThat(withoutB)
                        .as("A must make pending B unnecessary. Decisions before B: %s. After releasing B: %s.",
                                decisionsBeforeB, finalVote.authorizationDecision().decision())
                        .isNotNull().satisfies(evaluation -> {
                            assertThat(evaluation.inputs()).hasEntrySatisfying(a,
                                    input -> assertThat(input.value()).isEqualTo(changedA));
                            assertThat(evaluation.inputs().keySet())
                                    .extracting(invocation -> invocation.attributeName().full())
                                    .doesNotContain("access.b");
                        });
            }
        }
    }

    private static List<Arguments> lazyPolicies() {
        return List.of(
                arguments("AND completes false while B is pending", "<access.a> && " + PENDING_B, Value.TRUE,
                        Value.FALSE, Value.TRUE, false, Decision.NOT_APPLICABLE),
                arguments("OR completes true while B is pending", "<access.a> || " + PENDING_B, Value.FALSE, Value.TRUE,
                        Value.FALSE, false, Decision.PERMIT),
                arguments("a previous PERMIT is revised while B is pending",
                        "<access.a> && (<access.c> || " + PENDING_B + ")", Value.TRUE, Value.FALSE, Value.TRUE, true,
                        Decision.NOT_APPLICABLE));
    }

    private record EvaluationRecord(Map<AttributeFinderInvocation, AttributeBinding> inputs, VoteResult result) {}

    @PolicyInformationPoint(name = "access")
    public static final class PendingPip implements AutoCloseable {

        private final AtomicInteger           opened    = new AtomicInteger();
        private final AtomicInteger           delivered = new AtomicInteger();
        private final AtomicInteger           closed    = new AtomicInteger();
        private final LatestSlotStream<Value> pending   = new LatestSlotStream<>();

        PendingPip() {
            pending.onClose(closed::incrementAndGet);
        }

        @EnvironmentAttribute
        public Stream<Value> b() {
            opened.incrementAndGet();
            return pending;
        }

        @Override
        public void close() {
            pending.close();
        }

        private void emit(Value value) {
            delivered.incrementAndGet();
            pending.put(value);
        }
    }
}
