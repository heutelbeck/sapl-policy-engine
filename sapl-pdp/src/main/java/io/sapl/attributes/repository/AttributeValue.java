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
package io.sapl.attributes.repository;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.NonNull;

/**
 * The attribute value at an address of an attribute repository: there is a
 * value, there is none, or the repository cannot tell.
 * <p>
 * This is the state in the repository. What the broker hands to a PDP in the
 * attribute bindings is decided by the broker.
 *
 * @since 5.0.0
 */
public sealed interface AttributeValue {

    /** The address has no value. */
    AttributeValue ABSENT = new Absent();

    /**
     * The address has a value. An explicit UNDEFINED put at the address is
     * present, so it is not the same as {@link Absent}.
     *
     * @param value the value
     */
    record Present(@NonNull Value value) implements AttributeValue {}

    /**
     * The address has no value: none was put, it was removed, or its time to
     * live ended.
     */
    record Absent() implements AttributeValue {}

    /**
     * The repository cannot tell the value at the address, for example because
     * the store behind it cannot be reached.
     *
     * @param reason why the value cannot be told
     */
    record Unavailable(@NonNull ErrorValue reason) implements AttributeValue {}
}
