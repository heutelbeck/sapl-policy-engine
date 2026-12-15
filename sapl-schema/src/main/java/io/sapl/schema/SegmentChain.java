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

import static java.lang.String.join;

import java.util.ArrayDeque;

import org.jspecify.annotations.Nullable;

import lombok.val;

/**
 * A text that grows by segments. Every chain shares the chain it extends, so
 * the chains for a deep value take linear storage. The text is built on
 * demand and without recursion.
 *
 * @param <S> the type of the chain itself
 */
abstract sealed class SegmentChain<S extends SegmentChain<S>> permits Pointer, EditorPath {
    private final @Nullable S parent;
    private final String      segment;

    SegmentChain(@Nullable S parent, String segment) {
        this.parent  = parent;
        this.segment = segment;
    }

    final @Nullable S parent() {
        return parent;
    }

    final String text() {
        val segments = new ArrayDeque<String>();
        for (SegmentChain<S> chain = this; chain != null; chain = chain.parent) {
            segments.push(chain.segment);
        }
        return join("", segments);
    }
}
