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
 * What one schema node demands of a value, without what it inherits through
 * its reference. Other nodes are given by their index.
 * <p>
 * The schemas of allOf hold for the same value. Their chains are applied
 * together with the rule.
 * <p>
 * {@link Schema#validate} runs the report assertions, which are all
 * assertions of the node in schema order. {@link Schema#isValid} runs the
 * validity assertions. These leave out the assertions of the required names,
 * because a validity check counts the required names while it visits the
 * fields of an object.
 *
 * @param schemaPointer the pointer of the node
 * @param reportAssertions all assertions of the node
 * @param validityAssertions the assertions without those of the required names
 * @param fields what the node says about the fields of an object
 * @param elements what the node says about the elements of an array
 * @param unions the unions of the node
 * @param allOfChains the chain of each schema of allOf
 */
record Rule(
        Pointer schemaPointer,
        LocatedAssertion[] reportAssertions,
        LocatedAssertion[] validityAssertions,
        ObjectConstraints fields,
        ArrayConstraints elements,
        Union[] unions,
        Chain[] allOfChains) {}
