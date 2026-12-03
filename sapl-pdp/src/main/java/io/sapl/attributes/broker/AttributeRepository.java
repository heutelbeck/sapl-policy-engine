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

import io.sapl.api.model.Value;
import io.sapl.attributes.broker.repository.AttributeAssignment;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.AttributeAssignment.UnboundValue;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import lombok.NonNull;

import java.time.Duration;
import java.util.List;

/**
 * Repository of attribute bindings by PDP id. The assignments that are published
 * together are one transaction and take effect together. The broker subscribes
 * the keys it needs with {@link #subscribe} and is told one update for every
 * transaction that changes one of them.
 * <p>
 * This keeps the attribute values together that belong together. For a policy
 * that needs A and B, both {@code (A=true, B=false)} and a later
 * {@code (A=false, B=true)} of one transaction make the condition false. The old
 * A beside the new B would wrongly make it true. The repository tells A and B in
 * one update, and the broker binds both under the lock it also holds to capture
 * the attribute bindings of a notification. So a notification sees both new
 * values or both old ones.
 * <p>
 * A policy can discover B only after it evaluated A. The broker then subscribes
 * B and is told its binding with the number of the last update. The binding
 * holds once every update up to that number is applied, so B never stands beside
 * an A it was never bound together with.
 * <p>
 * A key without a binding is {@link Value#UNDEFINED}, whether it was never
 * bound, removed or its time to live has passed. SAPL null remains a bound
 * value. A repository that cannot tell its bindings says that they are
 * unavailable. It does not claim that they are absent and does not go on serving
 * old ones.
 *
 * @since 4.1.0
 */
public interface AttributeRepository extends AutoCloseable {

    /**
     * Closes the repository and what it owns. The listener is told that the
     * bindings are unavailable, so that the broker does not go on serving an old
     * grant. A key that is subscribed later is unavailable as well. Idempotent.
     * An update that is already being told may finish after this method returns.
     */
    @Override
    void close();

    /**
     * Publishes assignments to one PDP id as one transaction. They take effect
     * together. The order of the list decides the final binding of each key. An
     * empty list changes nothing.
     *
     * @param assignments bindings and removals
     * @throws IllegalArgumentException if the assignments belong to several PDP
     * ids
     */
    void publish(@NonNull List<AttributeAssignment> assignments);

    /**
     * Publishes a value without a time to live. The value stays in the
     * repository until explicitly {@linkplain #remove(RepositoryKey)
     * removed} or overwritten by another {@code publish}.
     *
     * @param key the repository key
     * @param value the value to publish
     */
    default void publish(@NonNull RepositoryKey key, @NonNull Value value) {
        publish(List.of(new BoundValue(key, value, null)));
    }

    /**
     * Publishes a value with a time to live. The value is removed
     * after {@code timeToLive} elapses. A policy then sees
     * {@link Value#UNDEFINED}. Binding the same key again ends the time to live
     * of the binding before.
     *
     * @param key the repository key
     * @param value the value to publish
     * @param timeToLive strictly positive duration after which the value
     * expires. {@link Duration#ZERO} and negative durations are
     * rejected with {@link IllegalArgumentException}.
     */
    default void publish(@NonNull RepositoryKey key, @NonNull Value value, @NonNull Duration timeToLive) {
        publish(List.of(new BoundValue(key, value, timeToLive)));
    }

    /**
     * Removes the binding of {@code key}, if any. A policy then sees
     * {@link Value#UNDEFINED}. Does nothing when the key has no binding.
     *
     * @param key the repository key
     */
    default void remove(@NonNull RepositoryKey key) {
        publish(List.of(new UnboundValue(key)));
    }

    /**
     * Registers the one listener of this repository, which is the attribute
     * broker. It is told one update for every transaction that changes a
     * subscribed key. A repository has exactly one listener.
     *
     * @param listener is told the updates of the subscribed keys
     * @throws IllegalStateException if a listener is already registered
     */
    void registerListener(RepositoryUpdateListener listener);

    /**
     * Subscribes a key and tells its binding. A repository keeps to these rules:
     * <ol>
     * <li><b>One update per transaction.</b> The assignments that are published
     * together take effect together. The listener is told one update for them,
     * with the subscribed keys they changed. A transaction that changes no
     * subscribed key tells nothing.</li>
     * <li><b>Numbered without gaps.</b> The updates are numbered from one on, in
     * the order the transactions took effect. The listener applies them in that
     * order, so an update that arrives early waits for the ones before it.</li>
     * <li><b>No gap at subscribing.</b> Subscribing a key tells its binding and
     * the number of the last update as one step. A change at that time is in the
     * binding or in a later update.</li>
     * <li><b>Updates outside of locks.</b> The listener is called after the locks
     * needed to publish or subscribe are released. Calls can overlap and arrive
     * out of order. A repository never waits for the listener on another thread:
     * the broker can hold its lock while it subscribes, and an update can need
     * that lock.</li>
     * <li><b>An unknown state is unavailable.</b> A repository that cannot tell
     * its bindings any more, for example after a connection failure, tells an
     * update that says so. It never claims that bindings are absent and never
     * goes on serving old ones. When it can tell them again, it tells an update
     * with all subscribed keys.</li>
     * <li><b>No failure at subscribing.</b> This method neither throws nor
     * returns null. A repository that cannot be reached tells that the binding is
     * unavailable.</li>
     * <li><b>Subscribing is counted.</b> A key that is subscribed twice stays
     * subscribed until it is unsubscribed twice.</li>
     * </ol>
     * The atomicity holds within one PDP id. There is no transaction across PDP
     * ids or across a repository and a PIP.
     *
     * @param key the key
     * @return what the key is bound to, and the number of the last update before
     */
    SubscribedBinding subscribe(RepositoryKey key);

    /**
     * Takes back one subscription of a key.
     *
     * @param key the key
     */
    void unsubscribe(RepositoryKey key);
}
