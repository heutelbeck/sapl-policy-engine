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
package io.sapl.schema;

import static java.util.Collections.unmodifiableSet;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import lombok.val;

/**
 * What the keywords of one schema node say about the fields of an object.
 *
 * @param propertyNodes the node of each field that properties names
 * @param requiredNames the names that required lists, in schema order
 * @param additionalPropertiesNode the node of every field that properties does
 * not name, or NO_NODE
 * @param fieldConstraints what the node says about each name that properties
 * or required lists. It is derived from the other components, see
 * {@link #of}.
 */
record ObjectConstraints(
        Map<String, Integer> propertyNodes,
        Set<String> requiredNames,
        int additionalPropertiesNode,
        Map<String, FieldConstraint> fieldConstraints) {

    /**
     * What a node says about one field name.
     *
     * @param node the node of the field. A name that required lists and
     * properties does not falls under additionalProperties like any other such
     * field, so it has that node, or NO_NODE if there is none.
     * @param required whether the node requires the name
     */
    record FieldConstraint(int node, boolean required) {}

    static ObjectConstraints of(Map<String, Integer> propertyNodes, Set<String> requiredNames,
            int additionalPropertiesNode) {
        val fieldConstraints = new HashMap<String, FieldConstraint>();
        propertyNodes.forEach(
                (name, node) -> fieldConstraints.put(name, new FieldConstraint(node, requiredNames.contains(name))));
        for (val name : requiredNames) {
            fieldConstraints.putIfAbsent(name, new FieldConstraint(additionalPropertiesNode, true));
        }
        return new ObjectConstraints(Map.copyOf(propertyNodes), unmodifiableSet(new LinkedHashSet<>(requiredNames)),
                additionalPropertiesNode, Map.copyOf(fieldConstraints));
    }

    /** @return whether the node says nothing about fields */
    boolean isEmpty() {
        return fieldConstraints.isEmpty() && additionalPropertiesNode == Node.NO_NODE;
    }
}
