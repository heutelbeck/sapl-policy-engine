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

import io.sapl.api.model.Value;

/**
 * Holds the function libraries of a PDP and evaluates the function calls of
 * policies.
 */
public interface FunctionBroker {

    /**
     * Loads a function library from the supplied instance. The
     * instance's class must be annotated with {@link FunctionLibrary}.
     * All methods annotated as functions are registered.
     *
     * @param libraryInstance the instance of the function library
     */
    void load(Object libraryInstance);

    /**
     * Evaluates a function call.
     *
     * @param invocation the call of the function
     * @return the result of the call
     */
    Value evaluateFunction(FunctionInvocation invocation);

    /**
     * Tells whether the function that a call resolves to receives errors as
     * arguments. The call is resolved like an invocation with the same name and
     * number of arguments.
     *
     * @param functionName the fully qualified name of the called function
     * @param argumentCount the number of arguments of the call
     * @return true if the call resolves to a function that accepts errors, false
     * if it does not or if the call resolves to no function
     */
    default boolean acceptsErrors(String functionName, int argumentCount) {
        return false;
    }

    /**
     * Lists the classes of the loaded function libraries.
     *
     * @return the classes of the loaded function libraries
     */
    List<Class<?>> getRegisteredLibraries();
}
