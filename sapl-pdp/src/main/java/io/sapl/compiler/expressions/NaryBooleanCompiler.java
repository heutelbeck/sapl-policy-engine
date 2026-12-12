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
import io.sapl.ast.Conjunction;
import io.sapl.ast.Disjunction;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler.errorOf;

/**
 * Compiles N-ary Boolean operators: Conjunction ({@code &&}, {@code &}) and
 * Disjunction ({@code ||}, {@code |}).
 * <p>
 * Both operators use the same compilation strategy, parameterized by the
 * shortCircuitValue: FALSE for AND, TRUE for OR. The identity is the other
 * Boolean.
 * <p>
 * Compilation strategy:
 * <ol>
 * <li>Compile all operands, fold Values at compile time</li>
 * <li>Split remaining operands into pure and stream buckets</li>
 * <li>If all Pures: return {@link NaryBooleanPure} (simple loop at
 * runtime)</li>
 * <li>If any Streams: return one of two stream variants. The lazy variant
 * walks operands in order, short-circuiting on the first short-circuit value
 * and skipping remaining stream subtrees. The eager variant walks every
 * stream operand against the snapshot to accumulate all attribute
 * dependencies.</li>
 * </ol>
 * <p>
 * The order of the operands of AND and OR decides only which error is reported
 * when no operand dominates. So operands can be reordered by cost stratum.
 */
@UtilityClass
public class NaryBooleanCompiler {

    /**
     * Compiles a Conjunction ({@code a && b && c && ...} or
     * {@code a & b & c & ...}). Short-circuits on first {@code false}.
     */
    public static CompiledExpression compileConjunction(Conjunction c, CompilationContext ctx) {
        val compiled = c.operands().stream().map(o -> ExpressionCompiler.compile(o, ctx)).toList();
        return compile(compiled, c.location(), Value.FALSE, c.isEager());
    }

    /**
     * Compiles a Disjunction ({@code a || b || c || ...} or
     * {@code a | b | c | ...}). Short-circuits on first {@code true}.
     */
    public static CompiledExpression compileDisjunction(Disjunction d, CompilationContext ctx) {
        val compiled = d.operands().stream().map(o -> ExpressionCompiler.compile(o, ctx)).toList();
        return compile(compiled, d.location(), Value.TRUE, d.isEager());
    }

    /**
     * Compiles an n-ary Boolean with lazy semantics. Used by
     * {@link io.sapl.compiler.policy.PolicyCompiler} for implicit AND of
     * policy body conditions.
     */
    public static CompiledExpression compile(List<CompiledExpression> operands, SourceLocation location,
            Value shortCircuitValue) {
        return compile(operands, location, shortCircuitValue, false);
    }

    private static CompiledExpression compile(List<CompiledExpression> operands, SourceLocation location,
            Value shortCircuitValue, boolean isEager) {

        // Fold values at compile time, split remainder into pure and stream buckets.
        // Kleene strong 3-valued logic: only the dominator (shortCircuitValue) folds
        // the whole node. A constant error or non-Boolean does not fold. The first
        // of them is kept so a later pure or stream dominator can still win.
        val   pures         = new ArrayList<PureOperator>();
        val   streams       = new ArrayList<StreamOperator>();
        Value constantError = null;
        for (val op : operands) {
            switch (op) {
            case Value v when shortCircuitValue.equals(v) -> {
                return shortCircuitValue;
            }
            case Value v                                  -> {
                if (constantError == null) {
                    constantError = errorOf(v, location);
                }
            }
            case PureOperator pure                        -> pures.add(pure);
            case StreamOperator stream                    -> streams.add(stream);
            }
        }

        if (pures.isEmpty() && streams.isEmpty()) {
            return constantError != null ? constantError : identityOf(shortCircuitValue);
        }

        // The constant error is the first pure operand, so it is reported before
        // any error found at evaluation.
        if (constantError != null) {
            pures.addFirst(new ConstantErrorPredicate(constantError, location));
        }

        if (streams.isEmpty()) {
            val dependsOnSubscription = pures.stream().anyMatch(PureOperator::isDependingOnSubscription);
            val isRelative            = pures.stream().anyMatch(PureOperator::isRelativeExpression);
            return new NaryBooleanPure(pures, shortCircuitValue, location, dependsOnSubscription, isRelative);
        }

        if (isEager) {
            return new NaryBooleanStreamEager(pures, streams, shortCircuitValue, location);
        }
        return new NaryBooleanStreamLazy(pures, streams, shortCircuitValue, location);
    }

    /**
     * N-ary Boolean with only Pure operands. Simple loop at runtime,
     * short-circuits on shortCircuitValue.
     */
    record NaryBooleanPure(
            List<PureOperator> operands,
            Value shortCircuitValue,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return evaluatePures(operands, shortCircuitValue, location, ctx);
        }

        // Eager and lazy AND/OR produce the same hash because on the pure
        // stratum they evaluate identically. The isEager flag only affects
        // the streaming stratum.
        @Override
        public long semanticHash() {
            return SemanticOperands.connectiveHash(operands, shortCircuitValue);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return SemanticOperands.areEqualConnectives(operands, shortCircuitValue, other);
        }

        @Override
        public BooleanExpression booleanExpression() {
            val children = operands.stream().map(PureOperator::booleanExpression).toList();
            if (Value.FALSE.equals(shortCircuitValue)) {
                return new BooleanExpression.And(children);
            }
            return new BooleanExpression.Or(children);
        }
    }

    /**
     * N-ary Boolean with Stream operands, lazy ({@code &&}, {@code ||})
     * variant. {@code evaluate(ctx)} applies stratified short-circuit: pures
     * first (free), then streams in order via {@link StreamOperator#evalChild}.
     * Subsequent streams are skipped (and their attribute dependencies are not
     * added) once a short-circuit value is seen.
     */
    record NaryBooleanStreamLazy(
            List<PureOperator> pures,
            List<StreamOperator> streams,
            Value shortCircuitValue,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val pureResult            = evaluatePures(pures, shortCircuitValue, location, ctx);
            if (shortCircuitValue.equals(pureResult)) {
                return new StreamEvaluation(shortCircuitValue, attributeDependencies);
            }
            Value firstError = pureResult instanceof ErrorValue ? pureResult : null;
            for (val s : streams) {
                switch (evalChild(s, ctx, attributeDependencies)) {
                case Unbound unbound -> {
                    return new StreamEvaluation(unbound, attributeDependencies);
                }
                case Value value     -> {
                    if (shortCircuitValue.equals(value)) {
                        return new StreamEvaluation(shortCircuitValue, attributeDependencies);
                    }
                    if (firstError == null) {
                        firstError = errorOf(value, location);
                    }
                }
                }
            }
            return new StreamEvaluation(firstError != null ? firstError : identityOf(shortCircuitValue),
                    attributeDependencies);
        }
    }

    /**
     * N-ary Boolean with Stream operands, eager ({@code &}, {@code |})
     * variant. {@code evaluate(ctx)} applies stratified short-circuit only on
     * the pure stratum (pures first, free). On the stream stratum every child
     * is walked via {@link StreamOperator#evalChild} so all attribute
     * dependencies are accumulated. A short-circuit value wins while other
     * children are unbound. An error is the result only once all are bound.
     */
    record NaryBooleanStreamEager(
            List<PureOperator> pures,
            List<StreamOperator> streams,
            Value shortCircuitValue,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val pureResult            = evaluatePures(pures, shortCircuitValue, location, ctx);
            if (shortCircuitValue.equals(pureResult)) {
                return new StreamEvaluation(shortCircuitValue, attributeDependencies);
            }
            Value   firstError       = pureResult instanceof ErrorValue ? pureResult : null;
            boolean seenShortCircuit = false;
            boolean seenUnbound      = false;
            for (val s : streams) {
                switch (evalChild(s, ctx, attributeDependencies)) {
                case Unbound unbound -> seenUnbound = true;
                case Value value     -> {
                    if (shortCircuitValue.equals(value)) {
                        seenShortCircuit = true;
                    } else if (firstError == null) {
                        firstError = errorOf(value, location);
                    }
                }
                }
            }
            if (seenShortCircuit) {
                return new StreamEvaluation(shortCircuitValue, attributeDependencies);
            }
            if (seenUnbound) {
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }
            return new StreamEvaluation(firstError != null ? firstError : identityOf(shortCircuitValue),
                    attributeDependencies);
        }
    }

    /**
     * Walks the pure stratum in order under Kleene semantics. Returns the
     * dominating {@code shortCircuitValue} as soon as an operand yields it.
     * Otherwise it returns the first error encountered, or the identity when
     * there is none. A pure error does not end the walk, because a later
     * operand may still yield the dominator.
     */
    private static Value evaluatePures(List<PureOperator> pures, Value shortCircuitValue, SourceLocation location,
            EvaluationContext ctx) {
        Value firstError = null;
        for (val p : pures) {
            val v = p.evaluate(ctx);
            if (shortCircuitValue.equals(v)) {
                return shortCircuitValue;
            }
            if (firstError == null) {
                firstError = errorOf(v, location);
            }
        }
        return firstError != null ? firstError : identityOf(shortCircuitValue);
    }

    private static Value identityOf(Value shortCircuitValue) {
        return Value.FALSE.equals(shortCircuitValue) ? Value.TRUE : Value.FALSE;
    }

}
