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
import io.sapl.ast.BinaryOperator;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.util.DummyEvaluationContextFactory;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.HashMap;
import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;

/**
 * Compiler for SAPL subtemplate expressions (:: operator).
 * <p>
 * Subtemplates apply a template expression to values, with implicit
 * array/object mapping. The template can reference:
 * <ul>
 * <li>{@code @}: the current element value</li>
 * <li>{@code #}: the current index (for arrays) or key (for objects)</li>
 * </ul>
 * <p>
 * <b>Operator Precedence:</b> The {@code ::} operator binds tighter than
 * arithmetic and comparison operators. Complex template expressions require
 * parentheses: {@code array :: (@ * 2)}, not {@code array :: @ * 2}.
 * <p>
 * Examples:
 * <ul>
 * <li>{@code [1, 2, 3] :: (@ * 2)} results in {@code [2, 4, 6]}</li>
 * <li>{@code [a, b, c] :: #} results in {@code [0, 1, 2]}</li>
 * <li>{@code [10, 20] :: (@ + #)} results in {@code [10, 21]}</li>
 * <li>{@code {"x": 1, "y": 2} :: #} results in {@code ["x", "y"]}</li>
 * <li>{@code 5 :: (@ * 2)} results in {@code 10}</li>
 * </ul>
 */
@UtilityClass
public class SubtemplateCompiler {

    static final String ERROR_HANDLED_ABOVE      = "Handled above.";
    static final String ERROR_STREAMING_TEMPLATE = "Subtemplate cannot contain streaming expressions.";

    public static CompiledExpression compile(BinaryOperator binaryOperation, CompilationContext ctx) {
        val parent   = ExpressionCompiler.compile(binaryOperation.left(), ctx);
        val template = ExpressionCompiler.compile(binaryOperation.right(), ctx);
        val loc      = binaryOperation.location();

        // Propagate errors
        if (parent instanceof ErrorValue) {
            return parent;
        }
        if (template instanceof ErrorValue) {
            return template;
        }

        // Streaming templates are not supported
        if (template instanceof StreamOperator) {
            return Value.errorAt(loc, ERROR_STREAMING_TEMPLATE);
        }

        return switch (parent) {
        case Value pv when pv instanceof UndefinedValue -> pv;
        case Value pv                                   -> compileValueParent(pv, template, loc, ctx);
        case PureOperator pp                            -> compilePureParent(pp, template, loc);
        case StreamOperator ps                          -> compileStreamParent(ps, template, loc);
        };
    }

    private CompiledExpression compileValueParent(Value parent, CompiledExpression template, SourceLocation loc,
            CompilationContext ctx) {
        return switch (template) {
        case Value tv               -> applyConstantTemplate(parent, tv);
        case PureOperator tp        -> {
            if (!tp.isDependingOnSubscription()) {
                // Constant fold: template only uses @ and #, can evaluate at compile time
                yield applyTemplateToValueAtCompileTime(parent, tp, ctx);
            }
            // Template depends on subscription, must defer to runtime
            yield new SubtemplateValuePure(parent, tp, loc);
        }
        case StreamOperator ignored -> throw new IllegalStateException(ERROR_HANDLED_ABOVE);
        };
    }

    private CompiledExpression compilePureParent(PureOperator parent, CompiledExpression template, SourceLocation loc) {
        return switch (template) {
        case Value tv               -> new SubtemplatePureValue(parent, tv, loc);
        case PureOperator tp        -> new SubtemplatePurePure(parent, tp, loc);
        case StreamOperator ignored -> throw new IllegalStateException(ERROR_HANDLED_ABOVE);
        };
    }

    private CompiledExpression compileStreamParent(StreamOperator parent, CompiledExpression template,
            SourceLocation loc) {
        return switch (template) {
        case Value tv               -> new SubtemplateStreamValue(parent, tv, loc);
        case PureOperator tp        -> new SubtemplateStreamPure(parent, tp, loc);
        case StreamOperator ignored -> throw new IllegalStateException(ERROR_HANDLED_ABOVE);
        };
    }

    private static CompiledExpression applyTemplateToValueAtCompileTime(Value parent, PureOperator template,
            CompilationContext compilationCtx) {
        val baseCtx = DummyEvaluationContextFactory.dummyContext(compilationCtx);
        return applyPureTemplate(parent, template, baseCtx);
    }

    /**
     * Applies a constant template value to parent. No context needed since template
     * is already evaluated. An undefined template leaves an array or object parent
     * with no elements, as an array leaves out an undefined element.
     */
    static Value applyConstantTemplate(Value parent, Value template) {
        if (parent instanceof UndefinedValue) {
            return parent;
        }
        if (parent instanceof ErrorValue) {
            return parent;
        }
        if (parent instanceof ArrayValue arr) {
            return repeated(template, arr.size());
        }
        if (parent instanceof ObjectValue obj) {
            return repeated(template, obj.size());
        }
        // Scalar: apply template once
        return template;
    }

    private static Value repeated(Value template, int count) {
        if (template instanceof UndefinedValue) {
            return Value.EMPTY_ARRAY;
        }
        val builder = ArrayValue.builder();
        for (int i = 0; i < count; i++) {
            builder.add(template);
        }
        return builder.build();
    }

    /**
     * Applies a pure template operator to parent, evaluating it for each element
     * with @ and # bound appropriately. A result that is undefined is left out, as
     * an array leaves out an undefined element.
     */
    static Value applyPureTemplate(Value parent, PureOperator template, EvaluationContext ctx) {
        if (parent instanceof UndefinedValue) {
            return parent;
        }
        if (parent instanceof ErrorValue) {
            return parent;
        }
        if (parent instanceof ArrayValue arr) {
            if (arr.isEmpty()) {
                return arr;
            }
            val builder = ArrayValue.builder();
            for (int i = 0; i < arr.size(); i++) {
                val element = arr.get(i);
                val elemCtx = ctx.withRelativeValue(element, Value.of(i));
                val result  = template.evaluate(elemCtx);
                if (result instanceof ErrorValue) {
                    return result;
                }
                if (!(result instanceof UndefinedValue)) {
                    builder.add(result);
                }
            }
            return builder.build();
        }
        if (parent instanceof ObjectValue obj) {
            if (obj.isEmpty()) {
                return Value.EMPTY_ARRAY;
            }
            val builder = ArrayValue.builder();
            for (val entry : obj.entrySet()) {
                val elemCtx = ctx.withRelativeValue(entry.getValue(), Value.of(entry.getKey()));
                val result  = template.evaluate(elemCtx);
                if (result instanceof ErrorValue) {
                    return result;
                }
                if (!(result instanceof UndefinedValue)) {
                    builder.add(result);
                }
            }
            return builder.build();
        }
        // Scalar: apply template once with @ = parent, # = 0
        val elemCtx = ctx.withRelativeValue(parent, Value.of(0));
        return template.evaluate(elemCtx);
    }

    record SubtemplateValuePure(Value parent, PureOperator template, SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(SubtemplateValuePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyPureTemplate(parent, template, ctx);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return template.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return false;
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, SemanticHashing.valueHash(parent), template.semanticHash());
        }
    }

    record SubtemplatePureValue(PureOperator parent, Value template, SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(SubtemplatePureValue.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val parentValue = parent.evaluate(ctx);
            return applyConstantTemplate(parentValue, template);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return parent.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return parent.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, parent.semanticHash(), SemanticHashing.valueHash(template));
        }
    }

    record SubtemplatePurePure(PureOperator parent, PureOperator template, SourceLocation location)
            implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(SubtemplatePurePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val parentValue = parent.evaluate(ctx);
            return applyPureTemplate(parentValue, template, ctx);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return parent.isDependingOnSubscription() || template.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return parent.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, parent.semanticHash(), template.semanticHash());
        }
    }

    record SubtemplateStreamValue(StreamOperator parent, Value template, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(parent, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyConstantTemplate(value, template), attributeDependencies);
            };
        }
    }

    record SubtemplateStreamPure(StreamOperator parent, PureOperator template, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(parent, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyPureTemplate(value, template, ctx), attributeDependencies);
            };
        }
    }

}
