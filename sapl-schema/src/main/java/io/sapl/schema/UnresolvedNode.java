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

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * A schema node as the reader leaves it, with what its own keywords say. The
 * reference and the unions are not resolved yet. Other nodes are given by
 * their index.
 *
 * @param schemaPointer the pointer of the node
 * @param kinds the kinds of value the keywords of the node allow
 * @param description the description of the node, or null
 * @param assertions the assertions of the node in schema order
 * @param constLiteralId the identifier of the literal of const, or NO_LITERAL
 * @param fields what the node says about the fields of an object
 * @param elements what the node says about the elements of an array
 * @param unions the unions of the node
 * @param allOfNodes the nodes of the schemas of allOf
 * @param completionEdges the steps to the nodes that the keywords name
 * @param definitions the node of each definition
 * @param documentRootNode the root node of the document that holds the node
 * @param reference the reference of the node, or null
 */
record UnresolvedNode(
        Pointer schemaPointer,
        Set<Kind> kinds,
        @Nullable String description,
        List<LocatedAssertion> assertions,
        int constLiteralId,
        ObjectConstraints fields,
        ArrayConstraints elements,
        List<UnresolvedUnion> unions,
        List<Integer> allOfNodes,
        CompletionEdges completionEdges,
        Map<String, Integer> definitions,
        int documentRootNode,
        @Nullable Reference reference) {

    /**
     * An anyOf or oneOf before its members are told apart.
     *
     * @param schemaPointer the pointer of the keyword
     * @param memberNodes the nodes of the members
     */
    record UnresolvedUnion(Pointer schemaPointer, List<Integer> memberNodes) {}

    /** @return whether the keywords of the node constrain a value themselves, apart from the reference */
    boolean hasOwnConstraints() {
        return !assertions.isEmpty() || !unions.isEmpty() || !allOfNodes.isEmpty() || !fields.isEmpty()
                || !elements.isEmpty();
    }
}
