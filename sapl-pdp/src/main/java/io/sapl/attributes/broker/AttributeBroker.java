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

import java.util.Set;

/**
 * Consumer contract between attribute sources and policy evaluation. Each
 * evaluation that needs attributes opens a {@link AttributeDependenciesSubscription} with an initial
 * set of invocations and one evaluation callback. The broker manages source
 * invocations and routes changes. The callback evaluates the policy and reports
 * which invocations it wants the broker to observe after that notification.
 * <p>
 * The guarantees have separate purposes:
 * <ol>
 * <li><b>One stable input per notification.</b> Each callback receives an immutable map
 * containing the currently available registered values. A pending invocation can be
 * absent when an update of a previously delivered input starts a notification before
 * new attribute dependencies are fulfilled. Later source changes cannot modify that map
 * while the policy uses it. Keys sharing one attribute subscription receive the same
 * observation, or are all absent when that invocation is unfulfilled.
 * A new callback starts a new
 * evaluation against a newly captured map. It does not resume an expression
 * using attribute results from the previous notification.</li>
 * <li><b>Preserve source consistency.</b> For changes a source identifies as one
 * atomic update within a route, the broker installs all affected bindings before
 * an evaluation can capture the new view. Otherwise a correct repository transaction could still
 * produce a policy result from a combination that never existed. This does not
 * create a transaction across independent PIPs or repository routes. See
 * {@link AttributeRepository#observeState} for the source-side guarantees.</li>
 * <li><b>Observation sets are replaced in full.</b> The callback returns every
 * invocation it wants observed after that notification, not a delta. For ordinary live invocations,
 * this follows the attribute dependencies the evaluation needed or touched, including
 * missing attributes. A head attribute finder whose first value is captured is no
 * attribute dependency any more. See {@link EvaluationLoop}.
 * Adding an invocation attaches its source. Removing an invocation releases only this subscriber's
 * interest. Removal does not change repository data or by itself request
 * another evaluation.</li>
 * <li><b>Collect first values, react to known inputs.</b> The initial invocations wait
 * for a complete first input. Newly discovered invocations also collect their first
 * values before requesting another notification on their own. A value becomes known
 * to this subscription when it has been included in a captured callback input,
 * not merely when it reaches a mailbox or another subscriber. An update of a
 * still-observed known invocation can request a notification while new invocations remain pending.
 * This lets a changed A make a missing B unnecessary without evaluating once
 * for every first arrival in a newly requested group. Updates arriving during
 * a callback survive its discovery of further missing attribute dependencies.</li>
 * <li><b>Absence stays distinct from data.</b> An absent mailbox has not
 * delivered a value yet. Omit it from the input map rather than inventing a
 * placeholder. A materialized {@code UNDEFINED}, SAPL null or an error value
 * is fulfilled data and follows policy semantics. The callback must be able to
 * report an incomplete result when its available inputs do not suffice.</li>
 * <li><b>Serialization without thread affinity.</b> Callbacks for one open
 * subscription never overlap. They run outside the broker lock but may use the
 * opening thread or a source notification thread. Separate subscriptions may
 * run concurrently. Slow callbacks can delay synchronous notification of other
 * subscribers. There is no fairness or latency guarantee.</li>
 * <li><b>Changes can coalesce.</b> A callback already in progress retains its
 * captured inputs. Concurrent requests for a notification can collapse into a later callback
 * against newer inputs. There is no one-callback-per-change or
 * one-decision-per-commit guarantee. The broker does not decide which completed
 * policy results to publish or suppress.</li>
 * </ol>
 * The callback must handle evaluation failures without throwing onto a shared
 * source thread. Only the result owner publishes completed policy results.
 * An incomplete evaluation is not itself a reason to reevaluate unchanged
 * inputs. The broker has no decision sink and cannot manufacture a
 * fail-closed policy decision for it. {@link EvaluationLoop} supplies the usual
 * evaluation-side guard and lifecycle handling.
 *
 * @since 4.1.0
 */
public interface AttributeBroker extends AutoCloseable {

    String ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY = "The initialAttributeDependencies must not be empty.";
    String ERROR_SUBSCRIPTION_ID_BLANK                = "The subscriptionId must not be blank.";
    String ERROR_SUBSCRIPTION_ID_IN_USE               = "The subscriptionId is already open: %s.";

    /**
     * Opens one subscriber's observation. Initial attribute dependencies and the callback
     * are installed together so a source change cannot reach a half-registered
     * subscriber. If the initial invocations are already fulfilled, opening requests a
     * callback immediately and may execute it inline before returning the
     * handle. A racing producer may own delivery instead. Callers cannot rely
     * on a particular callback thread or completion before return. They must
     * be ready to receive results before obtaining the handle. Otherwise
     * the initial delivery waits for the last missing value.
     * <p>
     * the listener receives an immutable map of available registered values
     * and returns its full, non-empty effective observation set. Already evaluated
     * live attributes remain attribute dependencies if their changes can affect the
     * result. For example, discovering B after A=true keeps both A and B until
     * the next notification reevaluates them. If that notification reads A=false and skips B,
     * it returns only A.
     * <p>
     * The broker applies additions and removals after the callback returns.
     * A completed first-value set requests another notification, so a policy can
     * complete without another publication. An update of a retained known invocation
     * also requests a notification even when newly added invocations are still missing.
     * A first arrival for only part of a new set does not request a notification on
     * its own. Already captured notifications can coalesce without repeating
     * the same input. Removing invocations alone does not request a notification. Shared
     * source invocations are reference-counted.
     * Releasing this handle need not stop a source still used by others.
     * <p>
     * Callbacks must return normally with a non-null, non-empty set. A thrown
     * runtime exception or a null or empty return is a programming error. The
     * PIP broker logs it and retains the previous attribute dependencies as a last-resort
     * backstop, rather than throwing on the producer thread. This does not
     * produce a decision. The evaluation-side guard must report its own failure.
     * A completed evaluation with no remaining logical attribute dependencies must handle
     * termination without passing an empty set to the broker. See
     * {@link EvaluationLoop}.
     *
     * The broker never ends a subscription. A source that fails or falls silent is
     * an error value of its invocation, and the source is retried as its options say. A
     * source that cannot be attached at all, which is a defect of that source, is
     * an error value of its invocation as well. That invocation is attached anew when a PIP for
     * its attribute is loaded, or for a subscriber that observes it after all others
     * have released it. A subscription ends when its owner closes it or the broker
     * is closed.
     *
     * @param subscriptionId non-blank identifier, unique among open subscriptions.
     * Reusable after the previous subscription is closed
     * @param initialAttributeDependencies non-empty invocations discovered by an initial evaluation.
     * An evaluation without attribute dependencies does not open a broker subscription
     * @param listener serialized callback receiving the immutable current inputs
     * and returning the complete effective set of invocations to observe afterwards
     * @return handle owned and eventually closed by the subscriber
     * @throws IllegalArgumentException if {@code subscriptionId} is
     * blank or already in use, or if {@code initialAttributeDependencies} is
     * empty
     * @throws IllegalStateException if the broker has been closed
     */
    AttributeDependenciesSubscription open(String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener);

    /**
     * Closes all subscriptions and attribute subscriptions and rejects new opens.
     * Closing prevents later dispatches from selecting a callback, but does not
     * join callbacks already selected or executing. Such a callback may still
     * begin or finish after this method returns. Consumers must guard their
     * result publication if they require cancellation to suppress late output.
     */
    @Override
    void close();

    /**
     * Per-subscriber lifecycle handle. The subscription's behaviour
     * (attribute binding reads, attribute dependency updates) lives entirely in the
     * callback wired at {@link AttributeBroker#open(String, Set, AttributeBindingsListener)}
     * time. This handle is solely for releasing the subscription when
     * the subscriber is done.
     *
     * @since 4.1.0
     */
    interface AttributeDependenciesSubscription extends AutoCloseable {

        /**
         * Detaches this subscriber and releases its attribute dependency references.
         * Idempotent and safe from any thread. Already selected or running
         * callbacks are not joined and may still begin or finish. Subsequent
         * attribute dependency changes returned by them are ignored after detachment.
         * A source with no remaining subscribers can be released immediately or
         * after an implementation's grace period. This does not unbind its
         * repository value or cancel another subscriber's observation.
         */
        @Override
        void close();
    }
}
