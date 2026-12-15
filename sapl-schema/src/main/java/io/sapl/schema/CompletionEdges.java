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
 * The steps from one schema node to the nodes its keywords name, for the
 * proposals of an editor.
 *
 * @param edges the steps in schema order
 * @param referencePosition how many of the edges were written before the
 * reference of the node. The edges of the referenced node belong there.
 */
record CompletionEdges(List<Edge> edges, int referencePosition) {

    CompletionEdges {
        edges = List.copyOf(edges);
    }

    List<Edge> beforeReference() {
        return edges.subList(0, referencePosition);
    }

    List<Edge> afterReference() {
        return edges.subList(referencePosition, edges.size());
    }
}
