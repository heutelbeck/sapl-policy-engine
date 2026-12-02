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

import io.sapl.api.attributes.AttributeFinderInvocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.EqualsAndHashCode;
import lombok.NonNull;
import lombok.ToString;

/**
 * What one evaluation depends on.
 * <ul>
 * <li>The <b>attribute dependencies</b>: every attribute the evaluation read
 * from the attribute bindings or found missing there, each with the places in
 * the document that read it. The owner of the evaluation subscribes to them
 * at the attribute broker.</li>
 * <li>The <b>head dependencies</b>: the head attribute finders, written
 * {@code |<...>}, that wait for their first value, each with the attribute
 * dependency it waits for. They are a subset of the attribute dependencies.
 * The head value capture loop captures their value as soon as it is
 * known.</li>
 * <li>The <b>captured reads</b>: the attributes a head attribute finder read
 * from the captured head values. They are no dependency any more and are not
 * subscribed to. They are kept for the trace of the decision.</li>
 * </ul>
 * All three are the complete picture of one evaluation, never a difference to
 * an earlier one. An operator merges those of its operands with
 * {@link #merge}.
 *
 * @since 5.0.0
 */
@ToString
@EqualsAndHashCode
public final class AttributeDependencies {

    private final Map<AttributeFinderInvocation, List<Occurrence>> attributeDependencies = new HashMap<>();
    private Map<HeadKey, AttributeFinderInvocation>                headDependencies      = Map.of();
    private Map<AttributeFinderInvocation, List<Occurrence>>       capturedReads         = Map.of();

    /**
     * Adds an attribute dependency.
     *
     * @param invocation the invocation of the attribute finder
     * @param occurrence the place in the document that reads it
     */
    public void add(@NonNull AttributeFinderInvocation invocation, @NonNull Occurrence occurrence) {
        attributeDependencies.computeIfAbsent(invocation, k -> new ArrayList<>()).add(occurrence);
    }

    /**
     * Adds a head dependency. Its attribute dependency is added with
     * {@link #add}.
     *
     * @param headKey the invocation of the evaluation of the head attribute finder
     * @param invocation the attribute dependency it waits for
     */
    public void addHeadDependency(@NonNull HeadKey headKey, @NonNull AttributeFinderInvocation invocation) {
        if (headDependencies.isEmpty()) {
            headDependencies = new HashMap<>();
        }
        headDependencies.put(headKey, invocation);
    }

    /**
     * Adds an attribute that was read from the captured head values.
     *
     * @param invocation the invocation of the attribute finder
     * @param occurrence the place in the document that reads it
     */
    public void addCapturedRead(@NonNull AttributeFinderInvocation invocation, @NonNull Occurrence occurrence) {
        if (capturedReads.isEmpty()) {
            capturedReads = new HashMap<>();
        }
        capturedReads.computeIfAbsent(invocation, k -> new ArrayList<>()).add(occurrence);
    }

    /**
     * Merges the dependencies of an operand into these.
     *
     * @param other the dependencies to merge in
     */
    public void merge(@NonNull AttributeDependencies other) {
        for (var entry : other.attributeDependencies.entrySet()) {
            attributeDependencies.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(entry.getValue());
        }
        for (var entry : other.headDependencies.entrySet()) {
            addHeadDependency(entry.getKey(), entry.getValue());
        }
        for (var entry : other.capturedReads.entrySet()) {
            for (var occurrence : entry.getValue()) {
                addCapturedRead(entry.getKey(), occurrence);
            }
        }
    }

    /**
     * @return true if the evaluation has no attribute dependency, so that
     * there is nothing to subscribe to
     */
    public boolean isEmpty() {
        return attributeDependencies.isEmpty();
    }

    /**
     * @return the number of attribute dependencies
     */
    public int size() {
        return attributeDependencies.size();
    }

    /**
     * @return the attribute dependencies, without the places that read them
     */
    public Set<AttributeFinderInvocation> invocations() {
        return Collections.unmodifiableSet(attributeDependencies.keySet());
    }

    /**
     * @param invocation an invocation of an attribute finder
     * @return true if it is an attribute dependency
     */
    public boolean contains(AttributeFinderInvocation invocation) {
        return attributeDependencies.containsKey(invocation);
    }

    /**
     * @return the head dependencies: the attribute dependency each waiting
     * head attribute finder waits for
     */
    public Map<HeadKey, AttributeFinderInvocation> headDependencies() {
        return Collections.unmodifiableMap(headDependencies);
    }

    /**
     * @return the attributes the evaluation read from the captured head values
     */
    public Set<AttributeFinderInvocation> capturedReads() {
        return Collections.unmodifiableSet(capturedReads.keySet());
    }

    /**
     * @return every attribute the evaluation read, from the attribute
     * bindings and from the captured head values, with the places that read
     * it. This is what the trace of a decision shows
     */
    public Map<AttributeFinderInvocation, List<Occurrence>> reads() {
        if (capturedReads.isEmpty()) {
            return Collections.unmodifiableMap(attributeDependencies);
        }
        var all = new HashMap<AttributeFinderInvocation, List<Occurrence>>(attributeDependencies);
        for (var entry : capturedReads.entrySet()) {
            all.merge(entry.getKey(), entry.getValue(), (known, more) -> {
                var joined = new ArrayList<>(known);
                joined.addAll(more);
                return joined;
            });
        }
        return Collections.unmodifiableMap(all);
    }

}
