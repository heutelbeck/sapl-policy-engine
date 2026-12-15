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

/**
 * A step from a schema node to a node it names. The proposals follow the
 * edges in schema order. A node is given by its index.
 */
sealed interface Edge {
    /** An edge that the proposals follow: to a field, to an element or to a member of a union. */
    sealed interface Step extends Edge {
    }

    /**
     * A named field.
     *
     * @param name the name
     * @param node the schema that properties gives the field, or NO_NODE for a
     * name that required lists
     */
    record Field(String name, int node) implements Step {}

    /**
     * The schema of an element.
     *
     * @param node the node, or NO_NODE for an element that no schema constrains
     * @param position the position of a prefix element, or REMAINING for all
     * remaining elements
     */
    record Element(int node, int position) implements Step {
        /** The position that stands for all remaining elements. */
        static final int REMAINING = -1;
    }

    /** A member of a union. It describes the same value, so it adds no level to a path. */
    record Member(int node) implements Step {}

    /**
     * A schema that holds for the same value together with the node that
     * names it: a schema of allOf or the referenced node. The proposals take
     * its edges in its place.
     */
    record SchemaForSameValue(int node) implements Edge {}
}
