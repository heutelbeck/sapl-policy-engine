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

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Evaluation-side lifecycle for callbacks registered with an
 * {@link AttributeBroker}. The broker captures attribute inputs and manages
 * source subscriptions. These helpers invoke the supplied evaluator for each
 * round, report its result, reconcile logical attribute dependencies and implement
 * head attribute finders through the head value capture loop and the
 * {@link CapturedHeadValues} of the subscription.
 * <p>
 * Every round invokes the evaluator again against one stable input map. It
 * must reevaluate the compiled expression or voter using that map, rather than
 * resume an incomplete expression with live attribute results from an earlier
 * round. If a lazy A-and-B condition first reads A=true and discovers B, then
 * the broker installs an atomic A=false/B=true update before the next capture,
 * the next round must reread A=false. It can then finish false without reading
 * B. Carrying the old A=true into evaluation of the new B would create a false grant.
 * <p>
 * An update of a previously observed live input can start a round while a newly
 * requested attribute still has no value. The broker omits that pending key.
 * Reevaluation can drop it after a short circuit or remain incomplete, without
 * emitting a decision for the incomplete result. First deliveries of a new
 * attribute dependency set are collected together unless a known input changes.
 * <p>
 * Each callback follows this order:
 * <ol>
 * <li>Merge the broker's current inputs with deliberately frozen head values.
 * The evaluator and result callback must treat this map as read-only.</li>
 * <li>Invoke the evaluator and pass the round result to the result callback.
 * A round can discover missing attributes and remain incomplete; reporting
 * that result is not permission to emit a completed decision.</li>
 * <li>Extract the complete logical attribute dependency set discovered by this round,
 * including already read live attributes and missing attributes. This set is
 * not a delta, and discovering B does not make A cease to be an attribute dependency.</li>
 * <li>Capture newly delivered head values and evict cached heads that are no
 * longer referenced. A head that later reenters can capture a new first value.</li>
 * <li>Return the effective broker attribute dependencies. Adding a fulfilled key can
 * request another round; dropping a key alone does not. If the logical set is
 * empty, handle termination instead of violating the broker's non-empty-set
 * requirement.</li>
 * </ol>
 * {@code |head} intentionally retains a first observation across rounds; it is
 * not permission to retain arbitrary live intermediate results. Concurrent
 * source changes may be reflected by a later round while the current one
 * finishes with its captured inputs. Wake requests can coalesce, so callback,
 * source-commit and emitted-decision counts need not match.
 * <p>
 * Ordinary SAPL error values remain policy data and can resolve or recover in
 * later rounds. Unexpected Java runtime exceptions in evaluation callbacks are
 * a separate failure: the streaming helper stops evaluating and asks its caller
 * to emit a fail-closed result and complete. The caller owns the output sink
 * and subscription handle; the broker cannot perform those actions for it.
 * The one-shot helper reports setup, unhandled round or release failures as
 * {@link EvaluationException} and releases an opened handle on exit.
 * <p>
 * The two entry points are:
 * <ul>
 * <li>{@link #openWithHead}: keeps an observation open and lets the caller
 * interpret each result, including incomplete results.</li>
 * <li>{@link #awaitFirstResult}: waits for the first non-null completion value
 * supplied by the caller's builder, then releases the observation.</li>
 * </ul>
 *
 * @since 4.1.0
 */
@Slf4j
@UtilityClass
public class BrokerEvalLoops {

    static final String ERROR_EVAL_CALLBACK_THREW = "Eval-loop callback for subscription {} threw (engine invariant: it must never throw); surfacing a fail-closed decision to the subscriber: {}";
    static final String ERROR_NO_DECISION         = "Evaluation produced no decision and no remaining dependencies.";
    static final String ERROR_STACK_OVERFLOW      = "Evaluation overflowed the stack.";

    /**
     * Opens a streaming evaluation. Broker callbacks for this subscription are
     * serialized but may use different threads, including the opening thread.
     * The evaluator, result handler and termination handler must be ready before
     * this method returns its handle.
     * <p>
     * {@code onResult} receives every evaluated round, including incomplete
     * results. It owns the rule for emitting completed results and any decision
     * deduplication. {@code attributeDependenciesOf} must return the full logical set actually
     * needed or touched in the same round, not just newly missing keys.
     * <p>
     * An unexpected runtime exception in {@code evaluator}, {@code onResult} or
     * {@code attributeDependenciesOf} ends evaluation and reaches {@code onTerminate}. A normal
     * round with no logical attribute dependencies calls {@code onTerminate} with null
     * after {@code onResult} has handled its final result. The termination
     * handler must return normally. Later broker callbacks do not reevaluate
     * the policy after termination.
     * <p>
     * An exception from opening the broker subscription itself is outside this
     * callback guard and propagates to the caller without calling the handler.
     * <p>
     * Termination does not close the handle. The helper retains the initial
     * effective broker attribute dependencies as an idle, non-empty return value until
     * the caller closes it. This avoids closing a handle that may not yet have
     * returned from a synchronous open. Closing the handle alone does not call
     * {@code onTerminate}; nor does it join a callback already selected for
     * delivery. The owner must guard its sink if cancellation must suppress
     * late results.
     *
     * @param <R>
     * per-round result type
     * @param broker
     * broker to subscribe through
     * @param subscriptionId
     * broker-unique subscription id
     * @param initialAttributeDependencies
     * eval's initial dep set
     * @param evaluator
     * reevaluates the compiled expression or voter against the current merged inputs
     * @param onResult
     * handles the round result and read-only inputs; emits a decision only when
     * the result supports one, rather than treating every callback as terminal
     * @param attributeDependenciesOf
     * returns the complete non-null logical attribute dependency set for that round;
     * an empty set requests normal evaluation termination
     * @param onTerminate
     * non-throwing handler called once on evaluation termination: a runtime
     * exception requires fail-closed output and completion by the owner; null
     * means normal termination after the final result was handled. The owner
     * remains responsible for closing the returned subscription
     *
     * @return the subscription handle. The caller closes it
     * @throws RuntimeException if the broker cannot open the subscription
     */
    public static <R> AttributeBroker.AttributeDependenciesSubscription openWithHead(AttributeBroker broker,
            String subscriptionId, Set<AttributeFinderInvocation> initialAttributeDependencies,
            BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, R> evaluator,
            BiConsumer<R, Map<AttributeFinderInvocation, AttributeBinding>> onResult,
            Function<R, AttributeDependencies> attributeDependenciesOf,
            Consumer<@Nullable RuntimeException> onTerminate) {
        val capturedHeadValues = new CapturedHeadValues();
        val terminated         = new AtomicBoolean(false);
        return broker.open(subscriptionId, initialAttributeDependencies, attributeBindings -> {
            if (terminated.get()) {
                // A prior round already terminated the loop. Idle on the last dep set
                // (broker requires non-empty) until the consumer closes the stream.
                return initialAttributeDependencies;
            }
            try {
                // Head value capture loop. An evaluation can meet a head attribute finder whose
                // attribute dependency has a value by now. That value is captured and the
                // evaluation is repeated against the same attribute bindings: the head attribute
                // finder then returns its captured head value and reports no dependencies, neither
                // its own nor those of its entity and arguments. Without the repetition the same
                // evaluation would only follow after another round through the broker, or never
                // if no further value arrives. Each repetition captures at least one value, and
                // there are finitely many head attribute finders, so the loop ends.
                R                     result;
                AttributeDependencies attributeDependencies;
                do {
                    result                = guardStack(bindings -> evaluator.apply(bindings, capturedHeadValues),
                            attributeBindings);
                    attributeDependencies = attributeDependenciesOf.apply(result);
                } while (capturedHeadValues.capture(attributeDependencies, attributeBindings));
                onResult.accept(result, readBindings(attributeBindings, attributeDependencies, capturedHeadValues));
                if (attributeDependencies.isEmpty()) {
                    // No attribute dependency is left: the policy is constant or reads captured
                    // head values only. The final decision was already emitted via onResult.
                    // Complete the stream (clean teardown) rather than hand the broker an
                    // illegal empty set.
                    terminated.set(true);
                    onTerminate.accept(null);
                    return initialAttributeDependencies;
                }
                return Set.copyOf(attributeDependencies.invocations());
            } catch (RuntimeException e) {
                terminated.set(true);
                log.error(ERROR_EVAL_CALLBACK_THREW, subscriptionId, e.getMessage(), e);
                onTerminate.accept(e);
                return initialAttributeDependencies;
            }
        });
    }

    /**
     * The attribute bindings an evaluation read: those of the attribute broker
     * and, for the attributes a head attribute finder read from the captured
     * head values, the captured ones. This is what the trace of a decision
     * shows.
     * <p>
     * Where an attribute is read both from the attribute bindings and from the
     * captured head values, the binding of the attribute broker is shown.
     *
     * @param attributeBindings the attribute bindings of the attribute broker
     * @param attributeDependencies the dependencies of the evaluation
     * @param capturedHeadValues the captured head values of the authorization
     * subscription
     * @return the attribute bindings to show for the evaluation
     */
    public static Map<AttributeFinderInvocation, AttributeBinding> readBindings(
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings,
            AttributeDependencies attributeDependencies, CapturedHeadValues capturedHeadValues) {
        if (attributeDependencies.capturedReads().isEmpty()) {
            return attributeBindings;
        }
        val read = new HashMap<>(attributeBindings);
        for (val key : attributeDependencies.capturedReads()) {
            val captured = capturedHeadValues.get(key);
            if (captured != null) {
                read.putIfAbsent(key, captured);
            }
        }
        return read;
    }

    /**
     * Drives rounds until {@code builder} accepts one as a non-null completion
     * value, returns it and releases the subscription. This is not necessarily
     * the first broker callback: earlier rounds can discover more attribute dependencies
     * and remain incomplete.
     * <p>
     * The builder returns null to keep waiting. For round callbacks the first
     * completion wins: a later callback failure cannot replace a value already
     * accepted by the future. Opening or releasing the subscription can still
     * fail with {@link EvaluationException}, including a release failure after
     * a value was accepted. Interruption, exceptional completion and normal
     * return all release an opened handle; an in-flight callback is not joined
     * by that release.
     *
     * @param <R>
     * per-round result type
     * @param <V>
     * completion value type
     * @param broker
     * broker to subscribe through
     * @param subscriptionId
     * broker-unique subscription id
     * @param initialAttributeDependencies
     * eval's initial dep set
     * @param evaluator
     * reevaluates against the current merged inputs on each round
     * @param builder
     * maps a result + merged attribute bindings to a completion value, or {@code null} if the
     * round is not terminal
     * @param attributeDependenciesOf
     * extracts the complete logical attribute dependency set discovered in that round
     *
     * @return the first non-null value the builder produced
     *
     * @throws InterruptedException
     * if the caller is interrupted while waiting
     * @throws EvaluationException
     * if opening or releasing the subscription fails, a round callback fails
     * before a completion value is accepted, or evaluation terminates without one
     */
    public static <R, V> V awaitFirstResult(AttributeBroker broker, String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies,
            BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, R> evaluator,
            BiFunction<R, Map<AttributeFinderInvocation, AttributeBinding>, V> builder,
            Function<R, AttributeDependencies> attributeDependenciesOf)
            throws InterruptedException, EvaluationException {
        val future = new CompletableFuture<V>();
        // The broker may dispatch inline or on a producer thread and catches
        // callback failures. Each stage is wrapped so a
        // failure completes the future exceptionally instead of leaving
        // future.get() blocked forever.
        final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, R> guardedEvaluator               = (
                bindings, captured) -> failFuture(future, () -> evaluator.apply(bindings, captured));
        final Function<R, AttributeDependencies>                                                  guardedAttributeDependenciesOf = r -> failFuture(
                future, () -> attributeDependenciesOf.apply(r));
        try {
            try (val ignored = openWithHead(broker, subscriptionId, initialAttributeDependencies, guardedEvaluator,
                    (r, bindings) -> {
                        try {
                            val v = builder.apply(r, bindings);
                            if (v != null) {
                                future.complete(v);
                            }
                        } catch (RuntimeException e) {
                            future.completeExceptionally(e);
                        }
                    }, guardedAttributeDependenciesOf, cause -> future.completeExceptionally(
                            cause != null ? cause : new IllegalStateException(ERROR_NO_DECISION)))) {
                return future.get();
            }
        } catch (ExecutionException ee) {
            val cause = ee.getCause();
            throw new EvaluationException(cause == null ? ee.toString() : cause.toString(), cause == null ? ee : cause);
        } catch (RuntimeException re) {
            throw new EvaluationException(re.getMessage(), re);
        }
    }

    /**
     * @param <T> the type of the result
     * @param <R> the type of the input
     * @param evaluation an evaluation
     * @param input its input
     * @return its result
     * @throws IllegalStateException if it overflows the stack
     */
    public static <T, R> R guardStack(Function<T, R> evaluation, T input) {
        try {
            return evaluation.apply(input);
        } catch (StackOverflowError e) {
            throw stackOverflow(e);
        }
    }

    /**
     * An exception to the rule not to mask a {@link VirtualMachineError}: decisions
     * fail closed and streams do not hang.
     *
     * @param overflow a stack overflow of an evaluation
     * @return the exception to throw instead
     */
    public static IllegalStateException stackOverflow(StackOverflowError overflow) {
        return new IllegalStateException(ERROR_STACK_OVERFLOW, overflow);
    }

    private static <T> T failFuture(CompletableFuture<?> future, Supplier<T> stage) {
        try {
            return stage.get();
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
            throw e;
        }
    }
}
