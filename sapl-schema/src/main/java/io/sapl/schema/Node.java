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

import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * One schema of a compiled document: the root, a definition, the schema of a
 * field or element, or a member of a union. The nodes of all documents form
 * one list and name each other by their index in it.
 *
 * @param kinds the kinds of value the node can allow
 * @param description the description of the node, or else the first one
 * among the node it refers to, the schemas of its allOf and the members of
 * its unions
 * @param chain the rules that hold for a value at the node
 * @param completionEdges the steps to the nodes that the keywords of the node
 * name
 * @param referencedNode the node that the node refers to, or NO_NODE
 */
record Node(
        Set<Kind> kinds,
        @Nullable String description,
        Chain chain,
        CompletionEdges completionEdges,
        int referencedNode) {
    /** The index of no node. The indices of nodes are never negative. */
    static final int NO_NODE = -1;
}
