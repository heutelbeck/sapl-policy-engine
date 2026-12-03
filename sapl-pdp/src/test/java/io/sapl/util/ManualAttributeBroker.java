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
package io.sapl.util;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;

/**
 * An attribute broker a test drives by hand. It keeps the listener of the one
 * attribute dependencies subscription that is opened and hands it attribute
 * bindings when the test says so.
 */
public final class ManualAttributeBroker implements AttributeBroker {

    public final AtomicInteger opened = new AtomicInteger();
    public final AtomicInteger closed = new AtomicInteger();

    private volatile AttributeBindingsListener      listener;
    private volatile Set<AttributeFinderInvocation> attributeDependencies = Set.of();

    @Override
    public AttributeDependenciesSubscription open(String authorizationSubscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener) {
        opened.incrementAndGet();
        attributeDependencies = initialAttributeDependencies;
        this.listener         = listener;
        return closed::incrementAndGet;
    }

    /** Hands a value for an invocation to the open subscription. */
    public void deliver(AttributeFinderInvocation invocation, Value value) {
        attributeDependencies = listener
                .onAttributeBindings(Map.of(invocation, new AttributeBinding(value, Instant.EPOCH)));
    }

    /** The attribute dependencies the subscription asked for last. */
    public Set<AttributeFinderInvocation> attributeDependencies() {
        return attributeDependencies;
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
