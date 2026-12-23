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

import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.attributes.broker.AttributeBroker.AttributeDependenciesSubscription;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The loop that keeps an evaluation current for as long as it depends on
 * attributes.
 * <p>
 * It starts with the initial evaluation, which runs without the attribute
 * broker and has no attribute bindings. If that evaluation has attribute
 * dependencies, the loop opens one attribute dependencies subscription for
 * them. From then on every evaluation iteration is the same: the attribute
 * broker hands over attribute bindings, the evaluation runs against them, and
 * its attribute dependencies go back to the attribute broker.
 * <p>
 * Every evaluation starts from scratch against one set of attribute bindings.
 * It never resumes an earlier evaluation with values that evaluation read. If
 * a lazy A-and-B condition first reads A=true and discovers B, and the next
 * attribute bindings hold A=false and B=true, the next evaluation reads
 * A=false and finishes without B. Carrying the old A=true over would grant
 * access that no state of the attributes justifies.
 * <p>
 * The loop ends when an evaluation has no attribute dependency left. Nothing
 * can change its result any more. The owner is told and closes the loop.
 * <p>
 * An evaluation must not throw. If it does, the owner is told so that it can
 * answer fail-closed. The attribute dependencies stay as they were, and the
 * next attribute bindings are evaluated again, so the loop recovers when the
 * values that made the evaluation fail are replaced. Only a failing initial
 * evaluation ends the loop, because without attribute dependencies no new
 * value can arrive.
 * <p>
 * The attribute broker serializes the evaluation iterations of one attribute
 * dependencies subscription but may run them on different threads, including
 * the thread that starts the loop. The handlers must not throw.
 *
 * @param <R> the result of an evaluation
 *
 * @since 5.0.0
 */
@Slf4j
public final class EvaluationLoop<R> implements AutoCloseable {

    static final String ERROR_EVALUATION_FAILED = "The evaluation failed with an error: %s";
    static final String ERROR_EVALUATION_THREW  = "The evaluation for subscription {} threw, which it must never do. The subscriber gets a fail-closed decision: {}";
    static final String ERROR_STACK_OVERFLOW    = "Evaluation overflowed the stack.";

    private final String                                                          authorizationSubscriptionId;
    private final Function<Map<AttributeFinderInvocation, AttributeBinding>, R>   evaluation;
    private final Function<R, AttributeDependencies>                              attributeDependenciesOf;
    private final BiConsumer<R, Map<AttributeFinderInvocation, AttributeBinding>> onResult;
    private final Consumer<RuntimeException>                                      onFailure;
    private final Runnable                                                        onEnd;

    private volatile Set<AttributeFinderInvocation>     attributeDependencies = Set.of();
    private volatile boolean                            ended;
    private @Nullable AttributeDependenciesSubscription subscription;

    private EvaluationLoop(String authorizationSubscriptionId,
            Function<Map<AttributeFinderInvocation, AttributeBinding>, R> evaluation,
            Function<R, AttributeDependencies> attributeDependenciesOf,
            BiConsumer<R, Map<AttributeFinderInvocation, AttributeBinding>> onResult,
            Consumer<RuntimeException> onFailure,
            Runnable onEnd) {
        this.authorizationSubscriptionId = authorizationSubscriptionId;
        this.evaluation                  = evaluation;
        this.attributeDependenciesOf     = attributeDependenciesOf;
        this.onResult                    = onResult;
        this.onFailure                   = onFailure;
        this.onEnd                       = onEnd;
    }

    /**
     * Runs the initial evaluation and, if it has attribute dependencies, opens
     * the attribute dependencies subscription that drives every further
     * evaluation iteration.
     *
     * @param <R> the result of an evaluation
     * @param broker the attribute broker to subscribe at
     * @param authorizationSubscriptionId the id of the authorization subscription
     * the evaluation belongs to
     * @param evaluation evaluates against the given attribute bindings
     * @param attributeDependenciesOf the dependencies of an evaluation result
     * @param onResult receives the result of every evaluation and the attribute
     * bindings it read, also a result that is no decision yet
     * @param onFailure receives the exception of an evaluation that threw. An
     * error other than a {@link VirtualMachineError} arrives wrapped in an
     * {@link IllegalStateException}
     * @param onEnd called once when no attribute dependency is left
     * @return the running loop. The caller closes it
     * @throws RuntimeException if the attribute broker cannot open the
     * subscription
     */
    public static <R> EvaluationLoop<R> start(AttributeBroker broker, String authorizationSubscriptionId,
            Function<Map<AttributeFinderInvocation, AttributeBinding>, R> evaluation,
            Function<R, AttributeDependencies> attributeDependenciesOf,
            BiConsumer<R, Map<AttributeFinderInvocation, AttributeBinding>> onResult,
            Consumer<RuntimeException> onFailure, Runnable onEnd) {
        val loop = new EvaluationLoop<>(authorizationSubscriptionId, evaluation, attributeDependenciesOf, onResult,
                onFailure, onEnd);
        loop.evaluate(Map.of());
        if (!loop.ended) {
            loop.subscription = broker.open(authorizationSubscriptionId, loop.attributeDependencies,
                    loop::onAttributeBindings);
        }
        return loop;
    }

    /**
     * Ends the attribute dependencies subscription. An evaluation that is
     * running is not waited for, so the owner guards its output if a late
     * result must not get through.
     */
    @Override
    public void close() {
        ended = true;
        val open = subscription;
        if (open != null) {
            open.close();
        }
    }

    private Set<AttributeFinderInvocation> onAttributeBindings(
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        if (!ended) {
            evaluate(attributeBindings);
        }
        // The attribute broker takes no empty set. A loop that has ended keeps the attribute
        // dependencies it had until its owner closes it.
        return attributeDependencies;
    }

    private void evaluate(Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        try {
            val result = guardingTheStack(() -> evaluation.apply(attributeBindings));
            onResult.accept(result, attributeBindings);
            val next = attributeDependenciesOf.apply(result).invocations();
            if (next.isEmpty()) {
                end();
            } else {
                attributeDependencies = Set.copyOf(next);
            }
        } catch (RuntimeException e) {
            fail(e);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Error e) {
            // An error such as a failed assertion in a function library leaves the virtual machine
            // intact. Like an exception it must not leave the last result in force.
            fail(new IllegalStateException(ERROR_EVALUATION_FAILED.formatted(e), e));
        }
    }

    private void fail(RuntimeException failure) {
        log.error(ERROR_EVALUATION_THREW, authorizationSubscriptionId, failure.getMessage(), failure);
        onFailure.accept(failure);
        if (attributeDependencies.isEmpty()) {
            // The initial evaluation threw. Without attribute dependencies no value arrives
            // that could let another evaluation succeed.
            end();
        }
    }

    /**
     * Runs an evaluation and turns a stack overflow into an exception.
     * <p>
     * This is an exception to the rule not to mask a
     * {@link VirtualMachineError}. How deep an evaluation recurses depends on
     * the data and the policies, and after the stack has unwound the virtual
     * machine is intact. So the decision fails closed and the stream does not
     * hang.
     *
     * @param <R> the result of the evaluation
     * @param evaluation the evaluation to run
     * @return its result
     * @throws IllegalStateException if the evaluation overflowed the stack
     */
    public static <R> R guardingTheStack(Supplier<R> evaluation) {
        try {
            return evaluation.get();
        } catch (StackOverflowError e) {
            throw new IllegalStateException(ERROR_STACK_OVERFLOW, e);
        }
    }

    private void end() {
        ended = true;
        onEnd.run();
    }

}
