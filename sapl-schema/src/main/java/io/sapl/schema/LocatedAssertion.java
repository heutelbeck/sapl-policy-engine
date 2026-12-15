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
 * An assertion with the pointer of the keyword it was written at.
 *
 * @param schemaPointer the pointer of the keyword
 * @param assertion the compiled keyword
 * @param checksRequiredName whether the assertion checks one name of required.
 * {@link Schema#isValid} counts these names instead, see {@link Rule}.
 */
record LocatedAssertion(Pointer schemaPointer, Assertion assertion, boolean checksRequiredName) {
    static LocatedAssertion at(Pointer schemaPointer, Assertion assertion) {
        return new LocatedAssertion(schemaPointer, assertion, false);
    }

    /** @return the assertion that an object has a field with the name that required lists at the pointer */
    static LocatedAssertion requiredName(Pointer schemaPointer, String name) {
        return new LocatedAssertion(schemaPointer, Assertions.requiredName(name), true);
    }
}
