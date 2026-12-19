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
package io.sapl.grammar.antlr.validation;

/**
 * A problem and its explanation before the region is marked.
 *
 * @param code the kebab-case problem code
 * @param message the explanation or its format string
 */
public record Problem(String code, String message) {

    /**
     * @param arguments the values to insert into the message
     * @return the same problem with the values filled in
     */
    public Problem formatted(Object... arguments) {
        return new Problem(code, message.formatted(arguments));
    }

}
