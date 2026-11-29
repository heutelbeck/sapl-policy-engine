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
import lombok.NonNull;

import java.util.List;
import java.util.function.Function;

import static io.sapl.api.shared.NameValidator.requireValidName;

/**
 * The registered form of a function of a function library.
 *
 * @param namespace the name of the library
 * @param functionName the name of the function within the library
 * @param parameterTypes the types of the fixed parameters
 * @param varArgsParameterType the type of the variable arguments, or null if
 * the function has none
 * @param function the implementation
 * @param acceptsErrors true if the function receives errors as arguments
 */
public record FunctionSpecification(
        @NonNull String namespace,
        @NonNull String functionName,
        List<Class<? extends Value>> parameterTypes,
        Class<? extends Value> varArgsParameterType,
        Function<FunctionInvocation, Value> function,
        boolean acceptsErrors) {

    public FunctionSpecification {
        requireValidName(namespace + "." + functionName);
    }

    /**
     * Creates the specification of a function that does not accept errors as
     * arguments.
     *
     * @param namespace the name of the library
     * @param functionName the name of the function within the library
     * @param parameterTypes the types of the fixed parameters
     * @param varArgsParameterType the type of the variable arguments, or null
     * if the function has none
     * @param function the implementation
     * @throws IllegalArgumentException if the namespace and the function name
     * do not form a valid fully qualified name
     */
    public FunctionSpecification(String namespace,
            String functionName,
            List<Class<? extends Value>> parameterTypes,
            Class<? extends Value> varArgsParameterType,
            Function<FunctionInvocation, Value> function) {
        this(namespace, functionName, parameterTypes, varArgsParameterType, function, false);
    }

    public int numberOfArguments() {
        return parameterTypes.size();
    }

    public boolean hasVariableNumberOfArguments() {
        return varArgsParameterType != null;
    }

    public boolean collidesWith(FunctionSpecification otherSpec) {
        return otherSpec.functionName().equals(functionName()) && numberOfArguments() == otherSpec.numberOfArguments()
                && hasVariableNumberOfArguments() == otherSpec.hasVariableNumberOfArguments();
    }

    /**
     * Rates how well this function fits a call.
     *
     * @param calledFunctionName the fully qualified name of the called function
     * @param argumentCount the number of arguments of the call
     * @return the quality of the match
     */
    public Match matches(String calledFunctionName, int argumentCount) {
        if (!functionName().equals(calledFunctionName)) {
            return Match.NO_MATCH;
        }
        if (argumentCount == numberOfArguments()) {
            return Match.EXACT_MATCH;
        }
        if (hasVariableNumberOfArguments() && argumentCount >= numberOfArguments()) {
            return Match.VARARGS_MATCH;
        }
        return Match.NO_MATCH;
    }

    public String functionName() {
        return namespace + '.' + functionName;
    }

}
