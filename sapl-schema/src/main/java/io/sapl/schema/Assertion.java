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

import io.sapl.api.model.Value;

/** The compiled form of a keyword that checks one value on its own. */
@FunctionalInterface
interface Assertion {
    /**
     * @param value the value, which is JSON
     * @param kind the kind of the value
     * @param literals the literals of the schema, to compare the value with
     * @param remainingLevels how many levels below the value the depth limit
     * still allows
     * @return the reason the value violates the assertion, or null if it holds
     */
    @Nullable
    ValidationReason violation(Value value, Kind kind, SchemaLiterals.Lookup literals, int remainingLevels);
}
