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

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker.Subscriber;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

/**
 * The broker's runtime handle for one normalized invocation. Holds the
 * current value, the subscriber index, and the refcount. It routes
 * values from a source (a PIP or the attribute repository) to attached
 * subscribers.
 * <p>
 * Two variants:
 * <ul>
 * <li>{@link PolicyInformationPointAttributeSubscription}, fed by a PIP
 * from the catalog (the normal case).</li>
 * <li>{@link RepositoryAttributeSubscription}, fed by the broker's
 * attribute repository for invocations that have no matching PIP.</li>
 * </ul>
 * <p>
 * Subscriber index, refcount, and attribute binding semantics are uniform
 * across both. The PIP broker treats them interchangeably for
 * dispatch and lifecycle.
 */
sealed interface AttributeSubscription
        permits PolicyInformationPointAttributeSubscription, RepositoryAttributeSubscription {

    long id();

    AttributeFinderInvocation invocation();

    /** {@code null} for repository-fed attribute subscriptions (no PIP spec). */
    @Nullable
    StreamAttributeFinderSpecification sourceSpec();

    /**
     * The latest value paired with the instant it arrived in this
     * invocation's mailbox, or {@link Optional#empty()} if no value has
     * arrived yet. The timestamp is the value's arrival time, not the
     * time a subscriber reads the attribute binding.
     * <p>
     * Retain the same {@link AttributeBinding} instance until another observation
     * is accepted. A new publication or binding generation supplies a new instance
     * even when its value and timestamp compare equal. The broker uses this private
     * identity to distinguish an update from a delayed notification already captured
     * by a subscriber. Reading the mailbox must not manufacture a new instance.
     */
    Optional<AttributeBinding> attributeBinding();

    int attach(Subscriber subscriber);

    int detach(Subscriber subscriber);

    Set<Subscriber> subscribers();

    int refcount();

    boolean isClosed();

    /** Begin delivering values. No-op if already started or closed. */
    void start();

    /** Idempotent. Releases the underlying source. */
    void close();
}
