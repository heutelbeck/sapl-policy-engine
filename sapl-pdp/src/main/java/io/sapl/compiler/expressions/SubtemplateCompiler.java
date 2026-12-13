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
import lombok.experimental.UtilityClass;
import lombok.val;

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

    static final String ERROR_TEMPLATE_READS_ATTRIBUTES = "The template of a subtemplate must not read attributes.";

    public static CompiledExpression compile(BinaryOperator binaryOperation, CompilationContext ctx) {
        val parent   = ExpressionCompiler.compile(binaryOperation.left(), ctx);
        val template = ExpressionCompiler.compile(binaryOperation.right(), ctx);
        val loc      = binaryOperation.location();

        return switch (template) {
        case StreamOperator ignored                                       ->
            throw new SaplCompilerException(ERROR_TEMPLATE_READS_ATTRIBUTES, binaryOperation.right().location());
        case CompiledExpression ignored when parent instanceof ErrorValue -> parent;
        case ErrorValue error                                             -> error;
        case Value constantTemplate                                       ->
            compileConstantTemplate(parent, constantTemplate, loc);
        case PureOperator pureTemplate                                    ->
            compilePureTemplate(parent, pureTemplate, loc);
        };
    }

    private static CompiledExpression compileConstantTemplate(CompiledExpression parent, Value template,
            SourceLocation loc) {
        return switch (parent) {
        case Value pv          -> applyConstantTemplate(pv, template);
        case PureOperator pp   -> new SubtemplatePureValue(pp, template, loc);
        case StreamOperator ps -> new SubtemplateStreamValue(ps, template, loc);
        };
    }

    // A template that needs no subscription makes an operator on a value parent that
    // the expression compiler folds into its value.
    private static CompiledExpression compilePureTemplate(CompiledExpression parent, PureOperator template,
            SourceLocation loc) {
        return switch (parent) {
        case UndefinedValue undefined -> undefined;
        case Value pv                 -> new SubtemplateValuePure(pv, template, loc);
        case PureOperator pp          -> new SubtemplatePurePure(pp, template, loc);
        case StreamOperator ps        -> new SubtemplateStreamPure(ps, template, loc);
        };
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
        // Scalar: apply template once with @ = parent, # undefined
        val elemCtx = ctx.withRelativeValue(parent);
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
