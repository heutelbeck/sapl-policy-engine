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

import org.jspecify.annotations.Nullable;

/**
 * The rule of a schema node followed by the rules of the node it refers to.
 * <p>
 * Reference chains share their tails: nodes that refer to the same node all
 * continue with its chain. A compiled schema therefore grows linearly with
 * the schema it was compiled from. A chain is a class with identity equality,
 * because the equality of a record would compare a long chain recursively.
 */
final class Chain {
    private final Rule            rule;
    private final @Nullable Chain inherited;

    Chain(Rule rule, @Nullable Chain inherited) {
        this.rule      = rule;
        this.inherited = inherited;
    }

    Rule rule() {
        return rule;
    }

    @Nullable
    Chain inherited() {
        return inherited;
    }
}
