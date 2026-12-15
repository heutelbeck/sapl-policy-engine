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

/**
 * What the keywords of one schema node say about the elements of an array.
 *
 * @param prefixItemNodes the nodes of the prefix elements, by position
 * @param itemsNode the node of every remaining element, or NO_NODE
 * @param maxElementCount the number of elements that maxItems allows, or
 * Integer.MAX_VALUE without maxItems
 */
record ArrayConstraints(List<Integer> prefixItemNodes, int itemsNode, int maxElementCount) {

    ArrayConstraints {
        prefixItemNodes = List.copyOf(prefixItemNodes);
    }

    /** @return whether the node says nothing about elements */
    boolean isEmpty() {
        return prefixItemNodes.isEmpty() && itemsNode == Node.NO_NODE;
    }

    /** @return the node of the element at this position, or NO_NODE */
    int nodeOfElement(int position) {
        if (position < prefixItemNodes.size()) {
            return prefixItemNodes.get(position);
        }
        return itemsNode;
    }
}
