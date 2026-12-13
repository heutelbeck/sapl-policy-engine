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
package io.sapl.api.functions;

import java.util.List;
import java.util.function.Function;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.NonNull;
import lombok.val;

/**
 * A function that a call resolves to, ready to be applied. An argument that is
 * an error is the result of the call, unless the function accepts errors.
 *
 * @param function applies the function to the arguments of a call. It checks
 * the arguments as the function declares them and never throws.
 * @param acceptsErrors true if the function receives arguments that are errors
 */
public record ResolvedFunction(@NonNull Function<List<Value>, Value> function, boolean acceptsErrors) {

    /**
     * Applies the function.
     *
     * @param arguments the arguments of the call
     * @return the result of the call, or the first argument that is an error if
     * the function does not accept errors
     */
    public Value apply(List<Value> arguments) {
        if (!acceptsErrors) {
            for (val argument : arguments) {
                if (argument instanceof ErrorValue) {
                    return argument;
                }
            }
        }
        return function.apply(arguments);
    }

}
