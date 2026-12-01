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
package io.sapl.api.shared;

import static io.sapl.api.shared.NameValidator.requireValidName;

import lombok.NonNull;

/**
 * The fully qualified name of an attribute or function, such as
 * {@code user.roles}: the name of its library and its own name. A name is
 * checked once, when it is created, so whoever holds one holds a valid name.
 *
 * @param full the name as text
 */
public record FullyQualifiedName(@NonNull String full) {

    /**
     * Creates the fully qualified name with this text.
     *
     * @param full the name as text
     * @throws IllegalArgumentException if the text is no fully qualified name
     * of two segments
     */
    public FullyQualifiedName {
        requireValidName(full);
    }

    @Override
    public @NonNull String toString() {
        return full;
    }

}
