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
import io.sapl.attributes.broker.repository.RepositoryState;
import lombok.val;

/**
 * The attribute repository as the source of one attribute subscription: one
 * repository key, bound from the state of the repository that the broker observes
 * for the PDP id. The broker owns registration, revision ordering and the atomic
 * binding of all keys of a PDP id. This source must not request an independent
 * latest value or notify a subscriber before the other keys are bound.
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
    private @Nullable RuntimeException                  registrationFailure;
    private RepositoryState.@Nullable Presence          previousKind;
    private RepositoryState.@Nullable RepositoryBinding binding;
    private Optional<AttributeBinding>                  attributeBinding = Optional.empty();

    RepositorySource(AttributeSubscription owner, PolicyInformationPointAttributeBroker broker) {
        this.owner  = owner;
        this.key    = RepositoryKey.fromInvocation(owner.invocation());
        this.broker = broker;
    }

    AttributeSubscription owner() {
        return owner;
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

    /** Registers at the observation of the repository and waits until it is bound from its state. */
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

    void registrationFailed(RuntimeException failure) {
        registrationFailure = failure;
    }

    void throwIfRegistrationFailed() {
        if (registrationFailure != null) {
            throw registrationFailure;
        }
    }

    /**
     * Binds this key from {@code state}.
     *
     * @return whether the binding changed and the attribute subscription accepted
     * it, which it does only from its current source
     */
    boolean install(RepositoryState state, Instant observedAt) {
        val next = state.binding(key);
        val kind = state.presence(key);
        if (kind == previousKind && next.equals(binding)) {
            return false;
        }
        binding          = next;
        previousKind     = kind;
        attributeBinding = Optional.of(new AttributeBinding(next.value(), observedAt));
        return owner.accept(this, attributeBinding);
    }
}
