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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.sapl.api.attributes.AttributeFinderInvocation;
import lombok.EqualsAndHashCode;
import lombok.NonNull;
import lombok.ToString;
import lombok.val;

/**
 * What one evaluation depends on: every attribute the evaluation read from the
 * attribute bindings or found missing there, each with the places in the
 * document that read it. The owner of the evaluation subscribes to them at the
 * attribute broker.
 * <p>
 * They are the complete picture of one evaluation, never a difference to an
 * earlier one. An operator merges those of its operands with {@link #merge}.
 *
 * @since 5.0.0
 */
@ToString
@EqualsAndHashCode
public final class AttributeDependencies {

    private final Map<AttributeFinderInvocation, List<Occurrence>> occurrences = new HashMap<>();

    /**
     * Adds an attribute dependency.
     *
     * @param invocation the invocation of the attribute finder
     * @param occurrence the place in the document that reads it
     */
    public void add(@NonNull AttributeFinderInvocation invocation, @NonNull Occurrence occurrence) {
        occurrences.computeIfAbsent(invocation, k -> new ArrayList<>()).add(occurrence);
    }

    /**
     * Merges the dependencies of an operand into these.
     *
     * @param other the dependencies to merge in
     */
    public void merge(@NonNull AttributeDependencies other) {
        for (val entry : other.occurrences.entrySet()) {
            occurrences.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(entry.getValue());
        }
    }

    /**
     * @return true if the evaluation has no attribute dependency, so that
     * there is nothing to subscribe to
     */
    public boolean isEmpty() {
        return occurrences.isEmpty();
    }

    /**
     * @return the number of attribute dependencies
     */
    public int size() {
        return occurrences.size();
    }

    /**
     * @return the attribute dependencies, without the places that read them
     */
    public Set<AttributeFinderInvocation> invocations() {
        return Collections.unmodifiableSet(occurrences.keySet());
    }

    /**
     * @param invocation an invocation of an attribute finder
     * @return true if it is an attribute dependency
     */
    public boolean contains(AttributeFinderInvocation invocation) {
        return occurrences.containsKey(invocation);
    }

    /**
     * @return every attribute the evaluation read, with the places that read
     * it. This is what the trace of a decision shows.
     */
    public Map<AttributeFinderInvocation, List<Occurrence>> reads() {
        return Collections.unmodifiableMap(occurrences);
    }

}
