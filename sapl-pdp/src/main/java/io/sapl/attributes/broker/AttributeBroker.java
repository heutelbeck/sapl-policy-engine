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
import io.sapl.attributes.repository.AttributeRepository;

import java.util.Set;

/**
 * The contract between policy evaluation and the attributes it depends on. An
 * evaluation that needs attributes opens an {@link
 * AttributeDependenciesSubscription} with its initial attribute dependencies
 * and one listener. That makes it a subscriber of the broker. The broker keeps
 * one attribute subscription for each invocation and notifies the subscriber
 * when attribute bindings change. The listener evaluates the policy and returns
 * the attribute dependencies it has after that evaluation.
 * <p>
 * The guarantees have separate purposes:
 * <ol>
 * <li><b>One stable set of attribute bindings per notification.</b> The
 * listener receives an immutable map with the attribute binding of every
 * attribute dependency that is bound. An unbound attribute dependency is
 * absent. This happens when an update of an already delivered attribute binding
 * causes a notification before new attribute dependencies are bound. Later
 * changes cannot modify the map while the policy uses it. Attribute
 * dependencies that share one attribute subscription receive the same attribute
 * binding, or are all absent. Every notification starts a new evaluation
 * against newly captured attribute bindings. It does not resume an expression
 * with attribute bindings of the previous notification.</li>
 * <li><b>Atomic updates stay atomic.</b> When a source identifies several
 * changes as one atomic update for one PDP id, the broker applies all affected
 * attribute bindings before a notification can capture any of them. Otherwise a
 * correct repository transaction could still produce a policy result from a
 * combination that never existed. This does not create a transaction across
 * independent PIPs or across PDP ids. See {@link AttributeRepository#subscribe} for the guarantees of the
 * repository.</li>
 * <li><b>Attribute dependencies are replaced in full.</b> The listener returns
 * every attribute dependency it has after the notification, not a delta. For
 * ordinary attributes, these are the attributes the evaluation needed or
 * touched, including those that are still unbound. A head attribute finder
 * whose first value is captured is no attribute dependency any more. See {@link
 * EvaluationLoop}. Adding an attribute dependency attaches the subscriber to
 * the attribute subscription of its invocation. Removing one releases only the
 * interest of this subscriber. Removal does not change repository data and does
 * not by itself request another notification.</li>
 * <li><b>Collect first attribute bindings, react to delivered ones.</b> The
 * initial attribute dependencies wait until all of them are bound. Newly added
 * attribute dependencies also wait until all of them are bound before they
 * request a notification on their own. An attribute binding is delivered to
 * this subscriber when a notification has captured it, not when its attribute
 * subscription or another subscriber has it. An update of a delivered attribute
 * binding whose attribute dependency still exists requests a notification even
 * while new attribute dependencies are unbound. This lets a changed A make a
 * missing B unnecessary without one evaluation for every first attribute
 * binding of a newly added group. Updates that arrive while the listener runs
 * are kept when the listener adds further attribute dependencies.</li>
 * <li><b>Unbound stays distinct from data.</b> An unbound attribute dependency
 * has no attribute binding yet. It is absent from the map and no placeholder
 * stands in for it. An {@code UNDEFINED}, a SAPL null or an error value is a
 * bound value and follows policy semantics. The listener must be able to report
 * an incomplete result when the attribute bindings do not suffice.</li>
 * <li><b>Serialization without thread affinity.</b> Notifications of one
 * subscriber never overlap. The listener runs outside the broker lock but may
 * run on the opening thread or on a thread of a source. Different subscribers
 * may be notified concurrently. A slow listener can delay the notification of
 * other subscribers. There is no fairness or latency guarantee.</li>
 * <li><b>Changes can coalesce.</b> A running listener keeps its captured
 * attribute bindings. Concurrent requests for a notification can collapse into
 * one later notification with newer attribute bindings. There is no guarantee
 * of one notification per change or of one decision per commit. The broker does
 * not decide which completed policy results to publish or suppress.</li>
 * </ol>
 * The listener must handle evaluation failures without throwing onto a shared
 * thread of a source. Only the owner of the result publishes completed policy
 * results. An incomplete evaluation is not itself a reason to evaluate
 * unchanged attribute bindings again. The broker has nowhere to send a decision
 * and cannot produce a fail-closed policy decision for it. {@link
 * EvaluationLoop} supplies the usual guard and lifecycle handling on the
 * evaluation side.
 * <p>
 * Subscriptions are opened by the evaluation loops of the PDP and by PIPs
 * that depend on attributes themselves, nobody else. Application code does not
 * open them. Opened from a callback of the {@link AttributeRepository}, a
 * subscription would run its listener on the thread that applies the
 * transactions and hold up the repository.
 *
 * @since 4.1.0
 */
public interface AttributeBroker extends AutoCloseable {

    String ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY = "The initialAttributeDependencies must not be empty.";
    String ERROR_AUTHORIZATION_SUBSCRIPTION_ID_BLANK  = "The authorizationSubscriptionId must not be blank.";

    /**
     * Opens the subscription of one subscriber. The initial attribute
     * dependencies and the listener are registered together, so that a change
     * cannot reach a half-registered subscriber. If the initial attribute
     * dependencies are already bound, opening requests a notification
     * immediately, which may run before it returns the handle. Callers cannot
     * rely on a particular thread for the listener or on its completion before
     * the return. They must be ready to receive results before they obtain the
     * handle. Otherwise the first notification waits for the last unbound
     * attribute dependency. The PIP broker runs the notifications of each
     * subscriber on a thread of its own, so a listener that does not return
     * holds up only its own subscriber.
     * <p>
     * The listener receives an immutable map of the attribute bindings and
     * returns its complete, non-empty set of attribute dependencies. An
     * attribute that was already evaluated remains an attribute dependency if
     * its changes can affect the result. For example, discovering B after
     * A=true keeps both A and B until the next notification evaluates them
     * again. If that evaluation finds A=false and skips B, it returns only A.
     * <p>
     * The broker applies additions and removals after the listener returns.
     * When all newly added attribute dependencies are bound, this requests
     * another notification, so a policy can complete without another change of
     * a source. An update of a delivered attribute binding whose attribute
     * dependency was kept also requests a notification, even when newly added
     * attribute dependencies are still unbound. A first attribute binding for
     * only part of the newly added attribute dependencies does not request a
     * notification on its own. Requested notifications can coalesce without
     * repeating the same attribute bindings. Removing attribute dependencies
     * alone does not request a notification. Attribute subscriptions are shared
     * and reference-counted. Releasing this handle need not close an attribute
     * subscription that other subscribers still use.
     * <p>
     * The listener must return normally with a non-null, non-empty set. A
     * thrown runtime exception or a null or empty return is a programming
     * error. The PIP broker logs it and keeps the previous attribute
     * dependencies as a last resort, rather than throwing on the thread of a
     * source. This does not produce a decision. The guard on the evaluation
     * side must report its own failure. A completed evaluation with no
     * remaining attribute dependencies must end its subscription without
     * passing an empty set to the broker. See {@link EvaluationLoop}.
     * <p>
     * The broker never ends a subscription. A source that fails or falls silent
     * is an error value of its invocation, and the source is retried as its
     * options say. A source that cannot be attached at all, which is a defect
     * of that source, is an error value of its invocation as well. That
     * invocation is attached anew when a PIP for its attribute is loaded, or
     * for a subscriber that depends on it after all others have released it. A
     * subscription ends when its owner closes it or the broker is closed.
     *
     * @param authorizationSubscriptionId the non-blank id of the authorization
     * subscription the evaluation belongs to. The broker names it in its log
     * messages, so that they can be related to that authorization subscription. It
     * does not have to be unique
     * @param initialAttributeDependencies non-empty attribute dependencies
     * discovered by an initial evaluation. An evaluation without attribute
     * dependencies does not open a subscription
     * @param listener called for every notification, never overlapping. It
     * receives the immutable attribute bindings and returns the complete set of
     * attribute dependencies from then on
     * @return handle owned and eventually closed by the subscriber
     * @throws IllegalArgumentException if {@code authorizationSubscriptionId} is
     * blank, or if {@code initialAttributeDependencies} is empty
     * @throws IllegalStateException if the broker has been closed
     */
    AttributeDependenciesSubscription open(String authorizationSubscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener);

    /**
     * Closes all subscriptions and attribute subscriptions and rejects new
     * opens. Closing prevents later notifications, but does not join a listener
     * that was already selected or is running. Such a listener may still begin
     * or finish after this method returns. Subscribers must guard the
     * publication of their results if they need cancellation to suppress late
     * output.
     */
    @Override
    void close();

    /**
     * The lifecycle handle of one subscriber. What the subscription does lives
     * entirely in the listener passed to {@link AttributeBroker#open(String,
     * Set, AttributeBindingsListener)}. This handle only releases the
     * subscription when the subscriber is done.
     *
     * @since 4.1.0
     */
    interface AttributeDependenciesSubscription extends AutoCloseable {

        /**
         * Detaches this subscriber and releases its attribute dependencies.
         * Idempotent and safe from any thread. A listener that was already
         * selected or is running is not joined and may still begin or finish.
         * Attribute dependencies it returns after the detachment are ignored.
         * An attribute subscription with no remaining subscriber can be closed
         * immediately or after its grace period. This does not unbind a value
         * in the repository or affect another subscriber.
         */
        @Override
        void close();
    }
}
