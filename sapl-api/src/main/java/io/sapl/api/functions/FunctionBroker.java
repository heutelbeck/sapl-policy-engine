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
import java.util.Optional;

import io.sapl.api.shared.FullyQualifiedName;

/**
 * Holds the function libraries of a PDP and resolves the function calls of
 * policies to their functions.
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
     * Resolves a call to the function it applies. A call resolves to at most one
     * function, because functions of one name that a call could not tell apart
     * are refused when they are loaded.
     *
     * @param functionName the fully qualified name of the called function
     * @param argumentCount the number of arguments of the call
     * @return the function, or empty if no loaded function has the name and
     * takes this number of arguments
     */
    Optional<ResolvedFunction> resolve(FullyQualifiedName functionName, int argumentCount);

    /**
     * Lists the classes of the loaded function libraries.
     *
     * @return the classes of the loaded function libraries
     */
    List<Class<?>> getRegisteredLibraries();
}
