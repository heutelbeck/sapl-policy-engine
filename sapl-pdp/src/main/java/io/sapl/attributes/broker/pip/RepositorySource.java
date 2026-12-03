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
package io.sapl.attributes.broker.pip;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.BindingStatus;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import lombok.val;

/**
 * The attribute repository as the source of one attribute subscription: one
 * repository key, subscribed at the repository. The broker owns the order of the
 * updates and the atomic binding of all keys of one update. This source does not notify a subscriber before the other
 * keys
 * of an update are bound.
 * <p>
 * Binding and capture use the broker lock. A changed binding keeps one new
 * attribute binding instance until its next change. An unchanged binding keeps the
 * old instance, so a change to another repository key does not become a false
 * update here. Confirmed absence and errors of the repository are bound values.
 * <p>
 * A source that is prepared to take the place of another source holds what the
 * repository binds, and passes it on only once it is the current source of its
 * attribute subscription.
 */
final class RepositorySource implements Source {

    private final AttributeSubscription                 owner;
    private final RepositoryKey                         key;
    private final PolicyInformationPointAttributeBroker broker;
    private final AtomicBoolean                         started = new AtomicBoolean();
    private final AtomicBoolean                         closed  = new AtomicBoolean();

    // Bound and read under the broker lock.
    private @Nullable BindingStatus     status;
    private long                        sequence;
    private @Nullable SubscribedBinding joined;
    private boolean                     subscribed;
    private Optional<AttributeBinding>  attributeBinding = Optional.empty();

    RepositorySource(AttributeSubscription owner, PolicyInformationPointAttributeBroker broker) {
        this.owner  = owner;
        this.key    = RepositoryKey.fromInvocation(owner.invocation());
        this.broker = broker;
    }

    AttributeSubscription owner() {
        return owner;
    }

    RepositoryKey key() {
        return key;
    }

    AttributeFinderInvocation invocation() {
        return owner.invocation();
    }

    Optional<AttributeBinding> attributeBinding() {
        return attributeBinding;
    }

    boolean isClosed() {
        return closed.get();
    }

    /** Lets the repository serve this source and subscribes its key. */
    @Override
    public void start() {
        if (started.compareAndSet(false, true)) {
            broker.startRepositoryInvocation(this);
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            broker.stopRepositoryInvocation(this);
        }
    }

    /** Remembers that the key is subscribed, and what the repository told for the key then. */
    void subscribed(SubscribedBinding told) {
        subscribed = true;
        joined     = told;
    }

    boolean isSubscribed() {
        return subscribed;
    }

    /**
     * Whether the binding the repository told when the key was subscribed still
     * waits for the updates before it.
     */
    boolean isJoining() {
        return joined != null;
    }

    /**
     * Takes over what an update of the repository tells for the key.
     *
     * @return whether the binding changed and the attribute subscription accepted
     * it, which it does only from its current source
     */
    boolean bind(BindingStatus next, long update, Instant observedAt) {
        sequence = update;
        if (next.equals(status)) {
            return false;
        }
        status           = next;
        attributeBinding = Optional.of(new AttributeBinding(next.value(), observedAt));
        return owner.accept(this, attributeBinding);
    }

    /**
     * Takes over the binding the repository told when the key was subscribed, once
     * every update up to its number is applied. An update that changed the key
     * since then is newer and stays.
     *
     * @return whether the binding changed and the attribute subscription accepted
     * it
     */
    boolean join(long applied, Instant observedAt) {
        val subscribed = joined;
        if (subscribed == null || subscribed.sequence() > applied) {
            return false;
        }
        joined = null;
        if (sequence > subscribed.sequence()) {
            return false;
        }
        return bind(subscribed.status(), applied, observedAt);
    }
}
