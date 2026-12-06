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
package io.sapl.api.model;

import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import lombok.NonNull;
import lombok.val;

/**
 * The captured head values of one authorization subscription: the first value
 * of every head attribute finder, written {@code |<...>}, that an evaluation
 * has reached.
 * <p>
 * They are the second input of an evaluation, next to the attribute bindings.
 * The attribute bindings come from the attribute broker and change over time.
 * A captured head value never changes: it is added once by the head value
 * capture loop and stays for as long as the authorization subscription lasts.
 * <p>
 * There are two indexes. A head attribute finder looks its value up by its
 * {@link HeadKey}. The head value capture loop looks up by attribute
 * dependency, so that every head attribute finder of the same attribute
 * dependency holds the same first value, whenever an evaluation reaches it
 * for the first time.
 * <p>
 * Not thread-safe. The owner of an authorization subscription serializes its
 * evaluations.
 *
 * @since 5.0.0
 */
public final class CapturedHeadValues {

    private final Map<HeadKey, CapturedHeadValue>                  byHeadKey             = new HashMap<>();
    private final Map<AttributeFinderInvocation, AttributeBinding> byAttributeDependency = new HashMap<>();

    /**
     * @param headKey the key of an evaluation of a head attribute finder
     * @return its captured head value, or null if none is captured yet
     */
    public @Nullable CapturedHeadValue get(@NonNull HeadKey headKey) {
        return byHeadKey.get(headKey);
    }

    /**
     * @param invocation an attribute dependency
     * @return the value captured for it, or null if none is captured
     */
    public @Nullable AttributeBinding get(@NonNull AttributeFinderInvocation invocation) {
        return byAttributeDependency.get(invocation);
    }

    /**
     * Captures the value of every head dependency of an evaluation that has
     * none yet and whose value is known.
     * <p>
     * A value already captured for the same attribute dependency wins over the
     * attribute bindings. The attribute bindings can hold a newer value of
     * that dependency by now, and all head attribute finders of one attribute
     * dependency hold the same first value.
     *
     * @param attributeDependencies the dependencies of the evaluation
     * @param attributeBindings the attribute bindings the evaluation read
     * @return true if a value was captured, so that the evaluation has to be
     * repeated against the same attribute bindings
     */
    public boolean capture(@NonNull AttributeDependencies attributeDependencies,
            @NonNull Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        var captured = false;
        for (val head : attributeDependencies.headDependencies().entrySet()) {
            if (byHeadKey.containsKey(head.getKey())) {
                continue;
            }
            val invocation = head.getValue();
            var binding    = byAttributeDependency.get(invocation);
            if (binding == null) {
                binding = attributeBindings.get(invocation);
            }
            if (binding == null) {
                continue;
            }
            byAttributeDependency.put(invocation, binding);
            byHeadKey.put(head.getKey(), new CapturedHeadValue(invocation, binding));
            captured = true;
        }
        return captured;
    }

}
