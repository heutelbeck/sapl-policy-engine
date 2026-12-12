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
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.*;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.util.DummyEvaluationContextFactory;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static io.sapl.api.model.StreamOperator.evalChild;

/**
 * Compiles navigation steps using cost-stratified evaluation.
 * <p>
 * Steps navigate into their base expression's value. The compiler handles
 * three strata:
 * <ul>
 * <li>{@link Value}: Apply step at compile time (constant folding)</li>
 * <li>{@link PureOperator}: Wrap in PureOperator that applies step at
 * runtime</li>
 * <li>{@link StreamOperator}: Wrap in StreamOperator that applies step to each
 * emission</li>
 * </ul>
 */
@UtilityClass
public class StepCompiler {

    private static final int MAX_RECURSION_DEPTH                   = 500;
    static final String      ERROR_ATTR_UNION_ON_INVALID           = "Cannot apply attribute union to %s.";
    static final String      ERROR_CONDITION_NON_BOOLEAN           = "Condition must evaluate to Boolean, got %s.";
    static final String      ERROR_CONDITION_ON_INVALID            = "Cannot apply condition step to %s.";
    static final String      ERROR_CONDITION_STREAMING_UNSUPPORTED = "Condition step with streaming condition not yet supported.";
    static final String      ERROR_EXPR_STEP_INVALID_TYPE          = "Expression step requires number or string, got %s.";
    static final String      ERROR_EXPR_STEP_STREAMING_UNSUPPORTED = "Expression step with streaming expression not yet supported.";
    static final String      ERROR_HANDLED_ABOVE                   = "Handled above.";
    static final String      ERROR_INDEX_NOT_REPRESENTABLE         = "Array subscript '%s' is not a valid integer index.";
    static final String      ERROR_INDEX_ON_NON_ARRAY              = "Cannot apply index step to %s.";
    static final String      ERROR_INDEX_OUT_OF_BOUNDS             = "Array index out of bounds: %d (size: %d).";
    static final String      ERROR_INDEX_UNION_ON_INVALID          = "Cannot apply index union to %s.";
    static final String      ERROR_MAX_RECURSION_DEPTH_INDEX       = "Maximum nesting depth exceeded during recursive index step.";
    static final String      ERROR_MAX_RECURSION_DEPTH_KEY         = "Maximum nesting depth exceeded during recursive key step.";
    static final String      ERROR_MAX_RECURSION_DEPTH_WILDCARD    = "Maximum nesting depth exceeded during recursive wildcard step.";
    static final String      ERROR_SLICE_ON_NON_ARRAY              = "Cannot apply slice to %s.";
    static final String      ERROR_WILDCARD_ON_INVALID             = "Cannot apply wildcard step to %s.";

    public CompiledExpression compile(Step step, CompilationContext ctx) {
        return switch (step) {
        case KeyStep ks                -> compileKeyStep(ks, ctx);
        case IndexStep is              -> compileIndexStep(is, ctx);
        case WildcardStep ws           -> compileWildcardStep(ws, ctx);
        case IndexUnionStep ius        -> compileIndexUnionStep(ius, ctx);
        case AttributeUnionStep as     -> compileAttributeUnionStep(as, ctx);
        case SliceStep ss              -> compileSliceStep(ss, ctx);
        case ExpressionStep es         -> compileExpressionStep(es, ctx);
        case ConditionStep cs          -> compileConditionStep(cs, ctx);
        case RecursiveKeyStep rks      -> compileRecursiveKeyStep(rks, ctx);
        case RecursiveIndexStep ris    -> compileRecursiveIndexStep(ris, ctx);
        case RecursiveWildcardStep rws -> compileRecursiveWildcardStep(rws, ctx);
        case AttributeStep as          -> AttributeCompiler.compileAttributeStep(as, ctx);
        };
    }

    private CompiledExpression compileKeyStep(KeyStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val key  = step.key();
        val loc  = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyKeyStep(v, key);
        case PureOperator p   -> new KeyStepPure(p, key, loc);
        case StreamOperator s -> new KeyStepStream(s, key, loc);
        };
    }

    static Value applyKeyStep(Value base, String key) {
        return switch (base) {
        case ErrorValue e    -> e;
        case ObjectValue obj -> {
            val result = obj.get(key);
            yield result != null ? result : Value.UNDEFINED;
        }
        case ArrayValue arr  -> projectKeyOverArray(arr, key);
        default              -> Value.UNDEFINED;
        };
    }

    private static Value projectKeyOverArray(ArrayValue arr, String key) {
        val builder = ArrayValue.builder();
        for (val element : arr) {
            if (element instanceof ObjectValue obj) {
                val value = obj.get(key);
                if (value != null) {
                    builder.add(value);
                }
            }
        }
        return builder.build();
    }

    record KeyStepPure(PureOperator base, String key, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(KeyStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyKeyStep(base.evaluate(ctx), key);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), SemanticHashing.textHash(key));
        }
    }

    record KeyStepStream(StreamOperator base, String key, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      -> new StreamEvaluation(applyKeyStep(value, key), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileIndexStep(IndexStep step, CompilationContext ctx) {
        val base  = ExpressionCompiler.compile(step.base(), ctx);
        val index = step.index();
        val loc   = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyIndexStep(v, index, loc);
        case PureOperator p   -> new IndexStepPure(p, index, loc);
        case StreamOperator s -> new IndexStepStream(s, index, loc);
        };
    }

    static Value applyIndexStep(Value base, int index, SourceLocation loc) {
        return switch (base) {
        case ErrorValue e   -> e;
        case ArrayValue arr -> {
            int normalizedIndex = index >= 0 ? index : arr.size() + index;
            if (normalizedIndex < 0 || normalizedIndex >= arr.size()) {
                yield Value.errorAt(loc, ERROR_INDEX_OUT_OF_BOUNDS, index, arr.size());
            }
            yield arr.get(normalizedIndex);
        }
        default             -> Value.errorAt(loc, ERROR_INDEX_ON_NON_ARRAY, ValueKindNames.of(base));
        };
    }

    record IndexStepPure(PureOperator base, int index, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(IndexStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyIndexStep(base.evaluate(ctx), index, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), index);
        }
    }

    record IndexStepStream(StreamOperator base, int index, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyIndexStep(value, index, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileWildcardStep(WildcardStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val loc  = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyWildcardStep(v, loc);
        case PureOperator p   -> new WildcardStepPure(p, loc);
        case StreamOperator s -> new WildcardStepStream(s, loc);
        };
    }

    static Value applyWildcardStep(Value base, SourceLocation loc) {
        return switch (base) {
        case ErrorValue e    -> e;
        case ArrayValue arr  -> arr;
        case ObjectValue obj -> Value.ofArray(obj.values().toArray(Value[]::new));
        default              -> Value.errorAt(loc, ERROR_WILDCARD_ON_INVALID, ValueKindNames.of(base));
        };
    }

    record WildcardStepPure(PureOperator base, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(WildcardStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyWildcardStep(base.evaluate(ctx), location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash());
        }
    }

    record WildcardStepStream(StreamOperator base, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      -> new StreamEvaluation(applyWildcardStep(value, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileIndexUnionStep(IndexUnionStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        // A union selects by a set. One form of the set makes unions that select the
        // same one operand of the policy index.
        val indices = step.indices().stream().distinct().sorted().toList();
        val loc     = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyIndexUnionStep(v, indices, loc);
        case PureOperator p   -> new IndexUnionStepPure(p, indices, loc);
        case StreamOperator s -> new IndexUnionStepStream(s, indices, loc);
        };
    }

    static Value applyIndexUnionStep(Value base, List<Integer> indices, SourceLocation loc) {
        return switch (base) {
        case ErrorValue e   -> e;
        case ArrayValue arr -> {
            val size = arr.size();
            // Normalize indices and skip out-of-bounds (silently ignored per sapl-lang
            // behavior)
            val normalizedIndices = new ArrayList<Integer>();
            val seen              = new HashSet<Integer>();
            for (val index : indices) {
                int normalized = index >= 0 ? index : size + index;
                // Skip out-of-bounds indices silently
                if (normalized >= 0 && normalized < size && seen.add(normalized)) {
                    normalizedIndices.add(normalized);
                }
            }
            // Collect values in array order (preserving original array order)
            val builder       = ArrayValue.builder();
            val normalizedSet = new HashSet<>(normalizedIndices);
            for (int i = 0; i < size; i++) {
                if (normalizedSet.contains(i)) {
                    builder.add(arr.get(i));
                }
            }
            yield builder.build();
        }
        default             -> Value.errorAt(loc, ERROR_INDEX_UNION_ON_INVALID, ValueKindNames.of(base));
        };
    }

    record IndexUnionStepPure(PureOperator base, List<Integer> indices, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(IndexUnionStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyIndexUnionStep(base.evaluate(ctx), indices, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), indices.hashCode());
        }
    }

    record IndexUnionStepStream(StreamOperator base, List<Integer> indices, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyIndexUnionStep(value, indices, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileAttributeUnionStep(AttributeUnionStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        // A key written more than once selects once, at its first position.
        val attributes = step.attributes().stream().distinct().toList();
        val loc        = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyAttributeUnionStep(v, attributes, loc);
        case PureOperator p   -> new AttributeUnionStepPure(p, attributes, loc);
        case StreamOperator s -> new AttributeUnionStepStream(s, attributes, loc);
        };
    }

    static Value applyAttributeUnionStep(Value base, List<String> attributes, SourceLocation loc) {
        return switch (base) {
        case ErrorValue e    -> e;
        case ObjectValue obj -> {
            val builder = ArrayValue.builder();
            for (val attr : attributes) {
                if (obj.containsKey(attr)) {
                    builder.add(obj.get(attr));
                }
            }
            yield builder.build();
        }
        default              -> Value.errorAt(loc, ERROR_ATTR_UNION_ON_INVALID, ValueKindNames.of(base));
        };
    }

    record AttributeUnionStepPure(PureOperator base, List<String> attributes, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(AttributeUnionStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyAttributeUnionStep(base.evaluate(ctx), attributes, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), attributes.hashCode());
        }
    }

    record AttributeUnionStepStream(StreamOperator base, List<String> attributes, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyAttributeUnionStep(value, attributes, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileSliceStep(SliceStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val from = step.from();
        val to   = step.to();
        // A step that is not written is a step of one. One form makes slices that
        // select the same one operand of the policy index.
        val s   = Objects.requireNonNullElse(step.step(), 1);
        val loc = step.location();

        return switch (base) {
        case ErrorValue e      -> e;
        case Value v           -> applySliceStep(v, from, to, s, loc);
        case PureOperator p    -> new SliceStepPure(p, from, to, s, loc);
        case StreamOperator st -> new SliceStepStream(st, from, to, s, loc);
        };
    }

    static Value applySliceStep(Value base, Integer from, Integer to, Integer step, SourceLocation loc) {
        if (base instanceof ErrorValue e) {
            return e;
        }
        if (!(base instanceof ArrayValue arr)) {
            return Value.errorAt(loc, ERROR_SLICE_ON_NON_ARRAY, ValueKindNames.of(base));
        }

        val builder = ArrayValue.builder();
        slicePositions(arr.size(), from, to, step).forEach(position -> builder.add(arr.get(position)));
        return builder.build();
    }

    /**
     * The positions a slice selects in an array, in the order it selects them. A
     * negative bound counts from the end. A bound outside the array stands for
     * the end of the array it lies beyond. A step of zero selects nothing. The
     * positions are computed as long values, so that a step near the largest
     * index does not wrap around.
     *
     * @param size the size of the array
     * @param from the first position, or null if it is not written
     * @param to the position the slice ends before, or null if it is not written
     * @param step the distance between two positions, or null if it is not
     * written, which is a step of one
     * @return the selected positions
     */
    static IntStream slicePositions(int size, Integer from, Integer to, Integer step) {
        val stride = step == null ? 1L : step;
        if (stride == 0) {
            return IntStream.empty();
        }
        val forward = stride > 0;
        val lowest  = forward ? 0L : -1L;
        val highest = forward ? size : size - 1L;
        val first   = slicePosition(from, size, forward ? lowest : highest, lowest, highest);
        val end     = slicePosition(to, size, forward ? highest : lowest, lowest, highest);
        return LongStream
                .iterate(first, position -> forward ? position < end : position > end, position -> position + stride)
                .mapToInt(position -> (int) position);
    }

    private static long slicePosition(Integer bound, int size, long unwritten, long lowest, long highest) {
        if (bound == null) {
            return unwritten;
        }
        val position = bound >= 0 ? bound : (long) size + bound;
        return Math.clamp(position, lowest, highest);
    }

    record SliceStepPure(PureOperator base, Integer from, Integer to, Integer step, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(SliceStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applySliceStep(base.evaluate(ctx), from, to, step, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), Objects.hashCode(from), Objects.hashCode(to),
                    Objects.hashCode(step));
        }
    }

    record SliceStepStream(StreamOperator base, Integer from, Integer to, Integer step, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applySliceStep(value, from, to, step, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileExpressionStep(ExpressionStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val expr = ExpressionCompiler.compile(step.expression(), ctx);
        val loc  = step.location();

        if (base instanceof ErrorValue e)
            return e;
        if (expr instanceof ErrorValue e)
            return e;

        // If expression is streaming, result is streaming
        if (expr instanceof StreamOperator) {
            return Value.error(ERROR_EXPR_STEP_STREAMING_UNSUPPORTED);
        }

        return switch (base) {
        case Value baseVal             -> switch (expr) {
                                   case Value exprVal              -> applyExpressionStep(baseVal, exprVal, loc);
                                   case PureOperator exprOp        ->
                                       new ExpressionStepPure(baseVal, null, exprOp, loc);
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        case PureOperator baseOp       -> switch (expr) {
                                   case Value exprVal              ->
                                       new ExpressionStepPure(null, baseOp, exprVal, loc);
                                   case PureOperator exprOp        -> new ExpressionStepPurePure(baseOp, exprOp, loc);
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        case StreamOperator baseStream -> switch (expr) {
                                   case Value exprVal              ->
                                       new ExpressionStepStream(baseStream, exprVal, loc);
                                   case PureOperator exprOp        ->
                                       new ExpressionStepStreamPure(baseStream, exprOp, loc);
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        };
    }

    static Value applyExpressionStep(Value base, Value expr, SourceLocation loc) {
        if (base instanceof ErrorValue e)
            return e;
        if (expr instanceof ErrorValue e)
            return e;

        return switch (expr) {
        case NumberValue(BigDecimal num) -> {
            final int index;
            try {
                index = num.intValueExact();
            } catch (ArithmeticException ignored) {
                yield Value.errorAt(loc, ERROR_INDEX_NOT_REPRESENTABLE, expr);
            }
            yield applyIndexStep(base, index, loc);
        }
        case TextValue(String text)      -> applyKeyStep(base, text);
        default                          -> Value.errorAt(loc, ERROR_EXPR_STEP_INVALID_TYPE, ValueKindNames.of(expr));
        };
    }

    record ExpressionStepPure(Value baseValue, PureOperator baseOp, CompiledExpression expr, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(ExpressionStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val base    = baseValue != null ? baseValue : baseOp.evaluate(ctx);
            val exprVal = expr instanceof Value v ? v : ((PureOperator) expr).evaluate(ctx);
            return applyExpressionStep(base, exprVal, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            boolean baseDep = baseOp != null && baseOp.isDependingOnSubscription();
            boolean exprDep = expr instanceof PureOperator po && po.isDependingOnSubscription();
            return baseDep || exprDep;
        }

        @Override
        public boolean isRelativeExpression() {
            boolean baseRel = baseOp != null && baseOp.isRelativeExpression();
            boolean exprRel = expr instanceof PureOperator po && po.isRelativeExpression();
            return baseRel || exprRel;
        }

        @Override
        public long semanticHash() {
            long baseHash = baseValue != null ? SemanticHashing.valueHash(baseValue) : baseOp.semanticHash();
            long exprHash = expr instanceof PureOperator po ? po.semanticHash() : expr.hashCode();
            return SemanticHashing.ordered(KIND, baseHash, exprHash);
        }
    }

    record ExpressionStepPurePure(PureOperator base, PureOperator expr, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(ExpressionStepPurePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyExpressionStep(base.evaluate(ctx), expr.evaluate(ctx), location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription() || expr.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression() || expr.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), expr.semanticHash());
        }
    }

    record ExpressionStepStream(StreamOperator base, Value expr, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyExpressionStep(value, expr, location), attributeDependencies);
            };
        }
    }

    record ExpressionStepStreamPure(StreamOperator base, PureOperator expr, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      -> {
                val exprVal = expr.evaluate(ctx);
                yield new StreamEvaluation(applyExpressionStep(value, exprVal, location), attributeDependencies);
            }
            };
        }
    }

    public CompiledExpression compileConditionStep(ConditionStep step, CompilationContext compilationCtx) {
        val base      = ExpressionCompiler.compile(step.base(), compilationCtx);
        val condition = ExpressionCompiler.compile(step.condition(), compilationCtx);
        val loc       = step.location();

        if (base instanceof ErrorValue e)
            return e;
        if (condition instanceof ErrorValue e)
            return e;

        // If condition is streaming, result is streaming
        if (condition instanceof StreamOperator) {
            return Value.error(ERROR_CONDITION_STREAMING_UNSUPPORTED);
        }

        return switch (base) {
        case Value baseVal             -> switch (condition) {
                                   case Value condVal              ->
                                       applyConditionStep(baseVal, condVal, null, null, loc);
                                   case PureOperator condOp        -> {
                                       if (!condOp.isDependingOnSubscription()) {
                                           // Constant fold: condition only uses @ and #, can evaluate at compile time
                                           yield applyConditionStepAtCompileTime(baseVal, condOp, loc, compilationCtx);
                                       }
                                       // Condition depends on subscription, must defer to runtime
                                       yield new ConditionStepConstBasePure(baseVal, condOp, loc);
                                   }
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        case PureOperator baseOp       -> switch (condition) {
                                   case Value condVal              ->
                                       new ConditionStepPureConstCond(baseOp, condVal, loc);
                                   case PureOperator condOp        -> new ConditionStepPurePure(baseOp, condOp, loc);
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        case StreamOperator baseStream -> switch (condition) {
                                   case Value condVal              ->
                                       new ConditionStepStreamConstCond(baseStream, condVal, loc);
                                   case PureOperator condOp        ->
                                       new ConditionStepStreamPure(baseStream, condOp, loc);
                                   case StreamOperator ignored     ->
                                       throw new IllegalStateException(ERROR_HANDLED_ABOVE);
                                   };
        };
    }

    private static Value applyConditionStepAtCompileTime(Value base, PureOperator condition, SourceLocation loc,
            CompilationContext compilationCtx) {
        val baseCtx = DummyEvaluationContextFactory.dummyContext(compilationCtx);
        return applyConditionStep(base, null, condition, baseCtx, loc);
    }

    static Value applyConditionStep(Value base, Value constantCond, PureOperator condOp, EvaluationContext ctx,
            SourceLocation loc) {
        if (base instanceof ErrorValue e)
            return e;

        return switch (base) {
        case ArrayValue arr  -> filterElements(arr.size(), arr::get, Value::of, constantCond, condOp, ctx, loc);
        case ObjectValue obj -> {
            val entries = obj.entrySet().stream().toList();
            yield filterElements(entries.size(), i -> entries.get(i).getValue(), i -> Value.of(entries.get(i).getKey()),
                    constantCond, condOp, ctx, loc);
        }
        default              -> Value.errorAt(loc, ERROR_CONDITION_ON_INVALID, ValueKindNames.of(base));
        };
    }

    private static Value filterElements(int size, IntFunction<Value> elementAt, IntFunction<Value> keyAt,
            Value constantCond, PureOperator condOp, EvaluationContext ctx, SourceLocation loc) {
        val builder = ArrayValue.builder();
        for (int i = 0; i < size; i++) {
            val element = elementAt.apply(i);
            val elemCtx = ctx != null ? ctx.withRelativeValue(element, keyAt.apply(i)) : null;
            val result  = evaluateCondition(constantCond, condOp, elemCtx);
            if (result instanceof BooleanValue(boolean val)) {
                if (val)
                    builder.add(element);
            } else if (result instanceof ErrorValue) {
                return result;
            } else {
                return Value.errorAt(loc, ERROR_CONDITION_NON_BOOLEAN, ValueKindNames.of(result));
            }
        }
        return builder.build();
    }

    private static Value evaluateCondition(Value constantCond, PureOperator condOp, EvaluationContext elemCtx) {
        if (constantCond != null) {
            return constantCond;
        }
        if (condOp != null) {
            return condOp.evaluate(elemCtx);
        }
        return Value.FALSE;
    }

    record ConditionStepConstBasePure(Value base, PureOperator condition, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(ConditionStepConstBasePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyConditionStep(base, null, condition, ctx, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return condition.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return false;
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, SemanticHashing.valueHash(base), condition.semanticHash());
        }
    }

    record ConditionStepPureConstCond(PureOperator base, Value condition, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(ConditionStepPureConstCond.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyConditionStep(base.evaluate(ctx), condition, null, ctx, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), SemanticHashing.valueHash(condition));
        }
    }

    record ConditionStepPurePure(PureOperator base, PureOperator condition, SourceLocation location)
            implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(ConditionStepPurePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyConditionStep(base.evaluate(ctx), null, condition, ctx, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription() || condition.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), condition.semanticHash());
        }
    }

    record ConditionStepStreamConstCond(StreamOperator base, Value condition, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyConditionStep(value, condition, null, ctx, location), attributeDependencies);
            };
        }
    }

    record ConditionStepStreamPure(StreamOperator base, PureOperator condition, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyConditionStep(value, null, condition, ctx, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileRecursiveKeyStep(RecursiveKeyStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val key  = step.key();
        val loc  = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyRecursiveKeyStep(v, key, loc);
        case PureOperator p   -> new RecursiveKeyStepPure(p, key, loc);
        case StreamOperator s -> new RecursiveKeyStepStream(s, key, loc);
        };
    }

    static Value applyRecursiveKeyStep(Value base, String key, SourceLocation loc) {
        if (base instanceof ErrorValue e)
            return e;
        val builder = ArrayValue.builder();
        val result  = collectRecursiveKey(base, key, builder, 0);
        if (result != null) {
            return Value.errorAt(loc, ERROR_MAX_RECURSION_DEPTH_KEY);
        }
        return builder.build();
    }

    private static ErrorValue collectRecursiveKey(Value value, String key, ArrayValue.Builder builder, int depth) {
        if (depth > MAX_RECURSION_DEPTH) {
            return Value.error(ERROR_MAX_RECURSION_DEPTH_KEY);
        }
        switch (value) {
        case ObjectValue obj -> {
            if (obj.containsKey(key)) {
                builder.add(obj.get(key));
            }
            for (val v : obj.values()) {
                val error = collectRecursiveKey(v, key, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        case ArrayValue arr  -> {
            for (val element : arr) {
                val error = collectRecursiveKey(element, key, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        default              -> { /* scalars have no children */ }
        }
        return null;
    }

    record RecursiveKeyStepPure(PureOperator base, String key, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(RecursiveKeyStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyRecursiveKeyStep(base.evaluate(ctx), key, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), SemanticHashing.textHash(key));
        }
    }

    record RecursiveKeyStepStream(StreamOperator base, String key, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyRecursiveKeyStep(value, key, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileRecursiveIndexStep(RecursiveIndexStep step, CompilationContext ctx) {
        val base  = ExpressionCompiler.compile(step.base(), ctx);
        val index = step.index();
        val loc   = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyRecursiveIndexStep(v, index, loc);
        case PureOperator p   -> new RecursiveIndexStepPure(p, index, loc);
        case StreamOperator s -> new RecursiveIndexStepStream(s, index, loc);
        };
    }

    static Value applyRecursiveIndexStep(Value base, int index, SourceLocation loc) {
        if (base instanceof ErrorValue e)
            return e;
        val builder = ArrayValue.builder();
        val result  = collectRecursiveIndex(base, index, builder, 0);
        if (result != null) {
            return Value.errorAt(loc, ERROR_MAX_RECURSION_DEPTH_INDEX);
        }
        return builder.build();
    }

    private static ErrorValue collectRecursiveIndex(Value value, int index, ArrayValue.Builder builder, int depth) {
        if (depth > MAX_RECURSION_DEPTH) {
            return Value.error(ERROR_MAX_RECURSION_DEPTH_INDEX);
        }
        switch (value) {
        case ArrayValue arr  -> {
            int normalizedIndex = index >= 0 ? index : arr.size() + index;
            if (normalizedIndex >= 0 && normalizedIndex < arr.size()) {
                builder.add(arr.get(normalizedIndex));
            }
            for (val element : arr) {
                val error = collectRecursiveIndex(element, index, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        case ObjectValue obj -> {
            for (val v : obj.values()) {
                val error = collectRecursiveIndex(v, index, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        default              -> { /* scalars have no children */ }
        }
        return null;
    }

    record RecursiveIndexStepPure(PureOperator base, int index, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(RecursiveIndexStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyRecursiveIndexStep(base.evaluate(ctx), index, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash(), index);
        }
    }

    record RecursiveIndexStepStream(StreamOperator base, int index, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyRecursiveIndexStep(value, index, location), attributeDependencies);
            };
        }
    }

    public CompiledExpression compileRecursiveWildcardStep(RecursiveWildcardStep step, CompilationContext ctx) {
        val base = ExpressionCompiler.compile(step.base(), ctx);
        val loc  = step.location();

        return switch (base) {
        case ErrorValue e     -> e;
        case Value v          -> applyRecursiveWildcardStep(v, loc);
        case PureOperator p   -> new RecursiveWildcardStepPure(p, loc);
        case StreamOperator s -> new RecursiveWildcardStepStream(s, loc);
        };
    }

    static Value applyRecursiveWildcardStep(Value base, SourceLocation loc) {
        if (base instanceof ErrorValue e)
            return e;
        val builder = ArrayValue.builder();
        val result  = collectRecursiveWildcard(base, builder, 0);
        if (result != null) {
            return Value.errorAt(loc, ERROR_MAX_RECURSION_DEPTH_WILDCARD);
        }
        return builder.build();
    }

    private static ErrorValue collectRecursiveWildcard(Value value, ArrayValue.Builder builder, int depth) {
        if (depth > MAX_RECURSION_DEPTH) {
            return Value.error(ERROR_MAX_RECURSION_DEPTH_WILDCARD);
        }
        switch (value) {
        case ArrayValue arr  -> {
            for (val element : arr) {
                builder.add(element);
                val error = collectRecursiveWildcard(element, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        case ObjectValue obj -> {
            for (val v : obj.values()) {
                builder.add(v);
                val error = collectRecursiveWildcard(v, builder, depth + 1);
                if (error != null)
                    return error;
            }
        }
        default              -> { /* scalars have no children */ }
        }
        return null;
    }

    record RecursiveWildcardStepPure(PureOperator base, SourceLocation location) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(RecursiveWildcardStepPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return applyRecursiveWildcardStep(base.evaluate(ctx), location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return base.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return base.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, base.semanticHash());
        }
    }

    record RecursiveWildcardStepStream(StreamOperator base, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(base, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value value      ->
                new StreamEvaluation(applyRecursiveWildcardStep(value, location), attributeDependencies);
            };
        }
    }

}
