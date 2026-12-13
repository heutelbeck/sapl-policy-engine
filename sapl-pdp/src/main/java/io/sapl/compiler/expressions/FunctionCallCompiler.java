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
import java.util.List;

import io.sapl.api.functions.ResolvedFunction;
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
 * Unlike attribute finders, functions do not produce streams. They are pure
 * computations. A call is resolved to its function when it is compiled. A call
 * that resolves to no loaded function refuses the document. An argument that
 * is an error known when compiling is the result of the call, unless the
 * function accepts errors. At evaluation the resolved function applies that
 * rule itself. The compiler classifies arguments at compile time and emits one
 * of three records:
 * <ul>
 * <li>{@link NoArgsFunction}: zero arguments</li>
 * <li>{@link PureFunction}: all arguments are Value/PureOperator</li>
 * <li>{@link StreamFunction}: at least one argument is a StreamOperator</li>
 * </ul>
 */
@UtilityClass
public class FunctionCallCompiler {

    static final String ERROR_INVALID_FUNCTION_NAME = "Invalid function name '%s'.";
    static final String ERROR_NO_FUNCTION_FOR_CALL  = "No loaded function '%s' takes an argument count of %d.";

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
        val function = ctx.getFunctionBroker().resolve(name, arguments.size()).orElseThrow(
                () -> new SaplCompilerException(ERROR_NO_FUNCTION_FOR_CALL.formatted(functionName, arguments.size()),
                        location));
        if (arguments.isEmpty()) {
            return new NoArgsFunction(name, function, location);
        }

        val                compiled   = new ArrayList<CompiledExpression>(arguments.size());
        CompiledExpression firstError = null;
        boolean            hasStream  = false;
        for (val argExpr : arguments) {
            val result = ExpressionCompiler.compile(argExpr, ctx);
            if (firstError == null && result instanceof ErrorValue) {
                firstError = result;
            }
            if (result instanceof StreamOperator) {
                hasStream = true;
            }
            compiled.add(result);
        }
        if (firstError != null && !function.acceptsErrors()) {
            return firstError;
        }

        if (hasStream) {
            return new StreamFunction(name, function, compiled, location);
        }
        return new PureFunction(name, function, compiled, location);
    }

    // Functions do not know where they are called, so their errors have no location.
    private static Value locatedAt(SourceLocation location, Value result) {
        if (result instanceof ErrorValue error && error.location() == null) {
            return new ErrorValue(error.message(), error.cause(), location);
        }
        return result;
    }

    /**
     * Function with no arguments, the simplest case.
     */
    record NoArgsFunction(FullyQualifiedName functionName, ResolvedFunction function, SourceLocation location)
            implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(NoArgsFunction.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return locatedAt(location, function.apply(List.of()));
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
     * Function with at least one argument. Every argument is a {@link Value}
     * or {@link PureOperator}.
     */
    record PureFunction(
            FullyQualifiedName functionName,
            ResolvedFunction function,
            List<CompiledExpression> arguments,
            SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(PureFunction.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val argValues = new ArrayList<Value>(arguments.size());
            for (val arg : arguments) {
                argValues.add(arg instanceof Value v ? v : ((PureOperator) arg).evaluate(ctx));
            }
            return locatedAt(location, function.apply(argValues));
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
            long hash = SemanticHashing.ordered(KIND, SemanticHashing.textHash(functionName.full()));
            for (val arg : arguments) {
                val argHash = arg instanceof Value v ? SemanticHashing.valueHash(v)
                        : ((PureOperator) arg).semanticHash();
                hash = SemanticHashing.ordered(hash, argHash);
            }
            return hash;
        }
    }

    /**
     * Function with at least one stream argument. {@link #evaluate} walks
     * all arguments via {@link StreamOperator#evalChild}, accumulating
     * subscriptions, and applies the function once every argument has a value.
     * Applying the function is synchronous and adds no subscriptions.
     */
    record StreamFunction(
            FullyQualifiedName functionName,
            ResolvedFunction function,
            List<CompiledExpression> arguments,
            SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val     attributeDependencies = new AttributeDependencies();
            boolean seenUnbound           = false;
            val     argValues             = new ArrayList<Value>(arguments.size());
            for (val arg : arguments) {
                switch (evalChild(arg, ctx, attributeDependencies)) {
                case Unbound ignored -> seenUnbound = true;
                case Value value     -> argValues.add(value);
                }
            }
            if (seenUnbound) {
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }
            return new StreamEvaluation(locatedAt(location, function.apply(argValues)), attributeDependencies);
        }
    }

}
