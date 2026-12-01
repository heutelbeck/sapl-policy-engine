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

import io.sapl.api.model.Value;
import io.sapl.api.shared.Match;

import io.sapl.api.shared.FullyQualifiedName;

import java.util.List;

/**
 * The call of a function: its fully qualified name and the values of its
 * arguments.
 * <p>
 * The name is a {@link FullyQualifiedName}, which is valid by construction.
 * Creating an invocation from one checks nothing, so a function call compiled
 * once is evaluated without checking its name again.
 *
 * @param functionName the fully qualified name of the function
 * @param arguments the values of the arguments
 */
public record FunctionInvocation(FullyQualifiedName functionName, List<Value> arguments) {

    public FunctionInvocation {
        arguments = List.copyOf(arguments);
    }

    /**
     * Creates the call of a function whose name is given as text. The text is
     * checked here.
     *
     * @param functionName the fully qualified name of the function
     * @param arguments the values of the arguments
     * @throws IllegalArgumentException if the name is no fully qualified name
     * of two segments
     */
    public FunctionInvocation(String functionName, List<Value> arguments) {
        this(new FullyQualifiedName(functionName), arguments);
    }

    public int argumentCount() {
        return arguments.size();
    }

    public Match matches(FunctionSpecification spec) {
        return spec.matches(functionName.full(), arguments.size());
    }
}
