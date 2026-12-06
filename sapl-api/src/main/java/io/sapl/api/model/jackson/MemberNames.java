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
package io.sapl.api.model.jackson;

import lombok.val;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;

import java.util.HashSet;
import java.util.Set;

/**
 * Reads the names of the members of one JSON object. A name that appears a
 * second time is rejected, so that no member silently replaces another.
 */
final class MemberNames {

    static final String ERROR_DUPLICATE_MEMBER = "The member '%s' appears more than once in an object.";

    private final Set<String> seen = new HashSet<>();

    /**
     * @param parser the parser, at the name of a member
     * @param context the context that reports a rejection
     * @param type the type being read
     * @return the name of the member
     */
    String next(JsonParser parser, DeserializationContext context, Class<?> type) {
        val name = parser.currentName();
        if (!seen.add(name)) {
            return context.reportInputMismatch(type, ERROR_DUPLICATE_MEMBER.formatted(name));
        }
        return name;
    }
}
