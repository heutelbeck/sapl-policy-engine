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

import static io.sapl.api.shared.NameValidator.requireValidName;

import java.util.List;
import java.util.function.Function;

import io.sapl.api.model.Value;
import io.sapl.api.shared.Match;
import lombok.NonNull;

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

    /**
     * Checks that the namespace and the function name form a valid fully
     * qualified name.
     *
     * @throws IllegalArgumentException if they do not
     */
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

    /**
     * Counts the fixed parameters.
     *
     * @return the number of fixed parameters
     */
    public int numberOfArguments() {
        return parameterTypes.size();
    }

    /**
     * Tells whether the function takes variable arguments.
     *
     * @return true if the function takes variable arguments
     */
    public boolean hasVariableNumberOfArguments() {
        return varArgsParameterType != null;
    }

    /**
     * Tells whether some call could not tell another function of the same fully
     * qualified name apart from this one. That is so if both have the same number
     * of parameters, or if both take a variable number of arguments.
     *
     * @param other the registered form of the other function
     * @return true if the two functions collide
     */
    public boolean collidesWith(FunctionSpecification other) {
        return other.functionName().equals(functionName()) && (numberOfArguments() == other.numberOfArguments()
                || hasVariableNumberOfArguments() && other.hasVariableNumberOfArguments());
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

    /**
     * The fully qualified name of the function.
     *
     * @return the name of the library and the name of the function, joined by
     * a dot
     */
    public String functionName() {
        return namespace + '.' + functionName;
    }

}
