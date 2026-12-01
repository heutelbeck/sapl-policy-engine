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
package io.sapl.compiler.expressions;

import static io.sapl.api.model.StreamOperator.evalChild;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.model.*;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.ast.Expression;
import io.sapl.ast.FunctionCall;
import io.sapl.compiler.index.SemanticHashing;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Compiler for SAPL function calls.
 * <p>
 * Functions are synchronous operations that take arguments and return a value.
 * Unlike attribute finders, functions do not produce streams - they are pure
 * computations. An error in an argument is the result of the call, unless the
 * called function declares that it accepts errors. The broker is only asked
 * for that once an argument is an error. The compiler classifies arguments at
 * compile time and emits one of three records:
 * <ul>
 * <li>{@link NoArgsFunction} - zero arguments</li>
 * <li>{@link PureFunction} - all arguments are Value/PureOperator</li>
 * <li>{@link StreamFunction} - at least one argument is a StreamOperator</li>
 * </ul>
 */
@UtilityClass
public class FunctionCallCompiler {

    static final String ERROR_INVALID_FUNCTION_NAME                  = "Invalid function name '%s'.";
    static final String ERROR_PURE_FUNCTION_RECEIVED_STREAM_OPERATOR = "PureFunction cannot contain StreamOperator. Indicates an implementation bug.";

    public static CompiledExpression compile(FunctionCall call, CompilationContext ctx) {
        return compile(call.name().full(), call.arguments(), call.location(), ctx);
    }

    public static CompiledExpression compile(String functionName, List<Expression> arguments, SourceLocation location,
            CompilationContext ctx) {
        // The name is checked here once. No call of the function checks it again.
        final FullyQualifiedName name;
        try {
            name = new FullyQualifiedName(functionName);
        } catch (IllegalArgumentException e) {
            throw new SaplCompilerException(ERROR_INVALID_FUNCTION_NAME.formatted(functionName), e, location);
        }
        if (arguments.isEmpty()) {
            return new NoArgsFunction(name, location);
        }

        val     compiled  = new ArrayList<CompiledExpression>(arguments.size());
        boolean hasStream = false;
        for (val argExpr : arguments) {
            val result = ExpressionCompiler.compile(argExpr, ctx);
            if (result instanceof ErrorValue err
                    && !ctx.getFunctionBroker().acceptsErrors(functionName, arguments.size())) {
                return err;
            }
            if (result instanceof StreamOperator) {
                hasStream = true;
            }
            compiled.add(result);
        }

        if (hasStream) {
            return new StreamFunction(name, compiled, location);
        }
        return new PureFunction(name, compiled, location);
    }

    // Functions do not know where they are called, so their errors have no location.
    private static Value locatedAt(SourceLocation location, Value result) {
        if (result instanceof ErrorValue error && error.location() == null) {
            return new ErrorValue(error.message(), error.cause(), location);
        }
        return result;
    }

    /**
     * Function with no arguments - simplest case.
     */
    record NoArgsFunction(FullyQualifiedName functionName, SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(NoArgsFunction.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return locatedAt(location,
                    ctx.functionBroker().evaluateFunction(new FunctionInvocation(functionName, List.of())));
        }

        @Override
        public boolean isDependingOnSubscription() {
            return false;
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, SemanticHashing.textHash(functionName.full()));
        }
    }

    /**
     * Function with at least one argument; every argument is a {@link Value}
     * or {@link PureOperator}. The {@link StreamOperator} branch in argument
     * dispatch is unreachable by construction and folds to an
     * {@link ErrorValue} defensively.
     */
    record PureFunction(FullyQualifiedName functionName, List<CompiledExpression> arguments, SourceLocation location)
            implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(PureFunction.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val argValues = new ArrayList<Value>(arguments.size());
            for (val arg : arguments) {
                val value = switch (arg) {
                case Value v                -> v;
                case PureOperator p         -> p.evaluate(ctx);
                case StreamOperator ignored -> Value.error(ERROR_PURE_FUNCTION_RECEIVED_STREAM_OPERATOR);
                };
                if (value instanceof ErrorValue
                        && !ctx.functionBroker().acceptsErrors(functionName.full(), arguments.size())) {
                    return value;
                }
                argValues.add(value);
            }
            return locatedAt(location,
                    ctx.functionBroker().evaluateFunction(new FunctionInvocation(functionName, argValues)));
        }

        @Override
        public boolean isDependingOnSubscription() {
            for (val arg : arguments) {
                if (arg instanceof PureOperator p && p.isDependingOnSubscription()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean isRelativeExpression() {
            for (val arg : arguments) {
                if (arg instanceof PureOperator p && p.isRelativeExpression()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public long semanticHash() {
            long hash = SemanticHashing.ordered(KIND, functionName.full().hashCode());
            for (val arg : arguments) {
                val argHash = switch (arg) {
                case Value v                -> SemanticHashing.valueHash(v);
                case PureOperator p         -> p.semanticHash();
                case StreamOperator ignored -> (long) arg.hashCode();
                };
                hash = SemanticHashing.ordered(hash, argHash);
            }
            return SemanticHashing.ordered(hash, Objects.hashCode(location));
        }
    }

    /**
     * Function with at least one stream argument. {@link #evaluate} walks
     * all arguments via {@link StreamOperator#evalChild}, accumulating
     * subscriptions, and invokes the function broker once all arguments
     * resolve.
     */
    record StreamFunction(FullyQualifiedName functionName, List<CompiledExpression> arguments, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val lookup = functionLookup(functionName, arguments, ctx);
            return switch (lookup.result()) {
            case Pending ignored -> lookup;
            case Value value     -> new StreamEvaluation(locatedAt(location, value), lookup.attributeDependencies());
            };
        }

        /**
         * Walks all arguments via {@link StreamOperator#evalChild} accumulating
         * subscriptions from any stream children, holds the first
         * {@link ErrorValue} and returns it after the full walk unless the
         * function accepts errors, and is pending at the end if a child was
         * pending. Function invocation itself is synchronous and adds no
         * subscriptions. Precedence at the end: error &gt; pending &gt;
         * function result.
         */
        private static StreamEvaluation functionLookup(FullyQualifiedName functionName,
                List<? extends CompiledExpression> arguments, EvaluationContext ctx) {
            val     attributeDependencies = HashMap.<SubscriptionKey, List<Occurrence>>newHashMap(arguments.size());
            boolean seenPending           = false;
            Value   firstError            = null;
            val     argValues             = new ArrayList<Value>(arguments.size());
            for (val arg : arguments) {
                switch (evalChild(arg, ctx, attributeDependencies)) {
                case Pending ignored -> seenPending = true;
                case Value value     -> {
                    if (value instanceof ErrorValue && firstError == null) {
                        firstError = value;
                    }
                    argValues.add(value);
                }
                }
            }
            if (firstError != null && !ctx.functionBroker().acceptsErrors(functionName.full(), arguments.size())) {
                return new StreamEvaluation(firstError, attributeDependencies);
            }
            if (seenPending) {
                return new StreamEvaluation(Pending.INSTANCE, attributeDependencies);
            }
            val result = ctx.functionBroker().evaluateFunction(new FunctionInvocation(functionName, argValues));
            return new StreamEvaluation(result, attributeDependencies);
        }
    }

}
