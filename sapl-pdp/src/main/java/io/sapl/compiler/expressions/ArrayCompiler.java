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

import io.sapl.api.model.*;
import io.sapl.ast.ArrayExpression;
import io.sapl.ast.Expression;
import io.sapl.compiler.index.SemanticHashing;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.*;

import static io.sapl.api.model.StreamOperator.evalChild;

/**
 * Compiles array literal expressions using the PRECOMPILED pattern.
 * Elements that evaluate to UndefinedValue are dropped from the result.
 */
@UtilityClass
public class ArrayCompiler {

    public static CompiledExpression compile(ArrayExpression expr, CompilationContext ctx) {
        return compileExpressionsToArray(expr.elements(), expr.location(), ctx);
    }

    public static CompiledExpression compileExpressionsToArray(List<Expression> elements, SourceLocation location,
            CompilationContext ctx) {
        if (elements.isEmpty()) {
            return Value.EMPTY_ARRAY;
        }

        val                compiled   = new ArrayList<CompiledExpression>(elements.size());
        CompiledExpression firstError = null;
        boolean            allValues  = true;
        boolean            hasStream  = false;
        for (val element : elements) {
            val result = ExpressionCompiler.compile(element, ctx);
            if (firstError == null && result instanceof ErrorValue) {
                firstError = result;
            }
            if (result instanceof StreamOperator) {
                hasStream = true;
                allValues = false;
            } else if (!(result instanceof Value)) {
                allValues = false;
            }
            compiled.add(result);
        }

        if (firstError != null) {
            return firstError;
        }
        if (allValues) {
            return foldValues(compiled);
        }
        if (hasStream) {
            return new StreamArray(compiled);
        }
        return new PureArray(compiled, location);
    }

    private static Value foldValues(List<CompiledExpression> compiled) {
        val builder = ArrayValue.builder();
        for (val e : compiled) {
            val v = (Value) e;
            if (!(v instanceof UndefinedValue)) {
                builder.add(v);
            }
        }
        return builder.build();
    }

    /**
     * Array with all pure elements (values and pure operators, no streams).
     */
    record PureArray(List<CompiledExpression> elements, SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(PureArray.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val builder = ArrayValue.builder();
            for (val element : elements) {
                val value = element instanceof Value v ? v : ((PureOperator) element).evaluate(ctx);
                if (value instanceof ErrorValue) {
                    return value;
                }
                if (!(value instanceof UndefinedValue)) {
                    builder.add(value);
                }
            }
            return builder.build();
        }

        @Override
        public boolean isDependingOnSubscription() {
            for (val element : elements) {
                if (element instanceof PureOperator p && p.isDependingOnSubscription()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean isRelativeExpression() {
            for (val element : elements) {
                if (element instanceof PureOperator p && p.isRelativeExpression()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public long semanticHash() {
            long hash = KIND;
            for (val element : elements) {
                val elementHash = element instanceof Value v ? SemanticHashing.valueHash(v)
                        : ((PureOperator) element).semanticHash();
                hash = SemanticHashing.ordered(hash, elementHash);
            }
            return hash;
        }
    }

    /**
     * Evaluates every compiled element via {@link StreamOperator#evalChild},
     * accumulating subscriptions even past any encountered
     * {@link ErrorValue}. Holds the first error and returns it after the
     * full walk completes. Drops {@link UndefinedValue} elements per array
     * literal semantics. An unbound child makes the array unbound. On a
     * clean walk with no error, returns the assembled array.
     * Precedence at the end: error &gt; unbound &gt; built array.
     */
    record StreamArray(List<CompiledExpression> compiledElements) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val     attributeDependencies = new AttributeDependencies();
            boolean seenUnbound           = false;
            Value   firstError            = null;
            val     builder               = ArrayValue.builder();
            for (val element : compiledElements) {
                switch (evalChild(element, ctx, attributeDependencies)) {
                case Unbound ignored        -> seenUnbound = true;
                case ErrorValue error       -> firstError = firstError == null ? error : firstError;
                case UndefinedValue ignored -> { /* An undefined element is left out. */ }
                case Value value            -> builder.add(value);
                }
            }
            if (firstError != null) {
                return new StreamEvaluation(firstError, attributeDependencies);
            }
            if (seenUnbound) {
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }
            return new StreamEvaluation(builder.build(), attributeDependencies);
        }
    }
}
