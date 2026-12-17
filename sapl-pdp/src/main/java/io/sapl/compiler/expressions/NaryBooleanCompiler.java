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
import static java.util.Collections.nCopies;
import static io.sapl.compiler.expressions.Connective.CONJUNCTION;
import static io.sapl.compiler.expressions.Connective.DISJUNCTION;
import static io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler.errorOf;

/**
 * Compiles N-ary Boolean operators: Conjunction ({@code &&}, {@code &}) and
 * Disjunction ({@code ||}, {@code |}).
 * <p>
 * Both operators use the same compilation strategy, parameterized by the
 * {@link Connective}.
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
        return compile(compiled, nCopies(compiled.size(), c.location()), c.location(), CONJUNCTION, c.isEager());
    }

    /**
     * Compiles a Disjunction ({@code a || b || c || ...} or
     * {@code a | b | c | ...}). Short-circuits on first {@code true}.
     */
    public static CompiledExpression compileDisjunction(Disjunction d, CompilationContext ctx) {
        val compiled = d.operands().stream().map(o -> ExpressionCompiler.compile(o, ctx)).toList();
        return compile(compiled, nCopies(compiled.size(), d.location()), d.location(), DISJUNCTION, d.isEager());
    }

    /**
     * Compiles the lazy conjunction of compiled operands. Used by
     * {@link io.sapl.compiler.policy.PolicyCompiler} for implicit AND of
     * policy body conditions.
     */
    public static CompiledExpression compileLazyConjunction(List<CompiledExpression> operands,
            SourceLocation location) {
        return compile(operands, nCopies(operands.size(), location), location, CONJUNCTION, false);
    }

    /**
     * Compiles the lazy conjunction of compiled operands that are written at
     * places of their own, as the conditions of a policy body are. An operand
     * that is no Boolean is an error at its own place.
     *
     * @param operands the compiled operands
     * @param operandLocations where each operand is written, in the order of
     * the operands
     * @param location where the conjunction as a whole is written
     * @return the compiled conjunction
     */
    public static CompiledExpression compileLazyConjunction(List<CompiledExpression> operands,
            List<SourceLocation> operandLocations, SourceLocation location) {
        return compile(operands, operandLocations, location, CONJUNCTION, false);
    }

    /**
     * Compiles the lazy disjunction of compiled operands that are written at
     * places of their own, as the schemas of one subscription element are. An
     * operand that is no Boolean is an error at its own place.
     *
     * @param operands the compiled operands
     * @param operandLocations where each operand is written, in the order of
     * the operands
     * @param location where the disjunction as a whole is written
     * @return the compiled disjunction
     */
    public static CompiledExpression compileLazyDisjunction(List<CompiledExpression> operands,
            List<SourceLocation> operandLocations, SourceLocation location) {
        return compile(operands, operandLocations, location, DISJUNCTION, false);
    }

    private static CompiledExpression compile(List<CompiledExpression> operands, List<SourceLocation> operandLocations,
            SourceLocation location, Connective connective, boolean isEager) {

        // Fold values at compile time, split remainder into pure and stream buckets.
        // Kleene strong 3-valued logic: only the dominator folds
        // the whole node. A constant error or non-Boolean does not fold. The first
        // of them is kept so a later pure or stream dominator can still win.
        val   dominator       = connective.dominator();
        val   pures           = new ArrayList<PureOperator>();
        val   pureLocations   = new ArrayList<SourceLocation>();
        val   streams         = new ArrayList<StreamOperator>();
        val   streamLocations = new ArrayList<SourceLocation>();
        Value constantError   = null;
        for (var i = 0; i < operands.size(); i++) {
            val operandLocation = operandLocations.get(i);
            switch (operands.get(i)) {
            case Value v when dominator.equals(v) -> {
                return dominator;
            }
            case Value v                          -> {
                if (constantError == null) {
                    constantError = errorOf(v, operandLocation);
                }
            }
            case PureOperator pure                -> {
                pures.add(pure);
                pureLocations.add(operandLocation);
            }
            case StreamOperator stream            -> {
                streams.add(stream);
                streamLocations.add(operandLocation);
            }
            }
        }

        if (pures.isEmpty() && streams.isEmpty()) {
            return constantError != null ? constantError : connective.identity();
        }

        // The constant error is the first pure operand, so it is reported before
        // any error found at evaluation.
        if (constantError != null) {
            pures.addFirst(new ConstantErrorPredicate(constantError, location));
            pureLocations.addFirst(location);
        }

        if (streams.isEmpty()) {
            val dependsOnSubscription = pures.stream().anyMatch(PureOperator::isDependingOnSubscription);
            val isRelative            = pures.stream().anyMatch(PureOperator::isRelativeExpression);
            return new NaryBooleanPure(pures, pureLocations, connective, location, dependsOnSubscription, isRelative);
        }

        if (isEager) {
            return new NaryBooleanStreamEager(pures, pureLocations, streams, streamLocations, connective, location);
        }
        return new NaryBooleanStreamLazy(pures, pureLocations, streams, streamLocations, connective, location);
    }

    /**
     * N-ary Boolean with only Pure operands. Simple loop at runtime,
     * short-circuits on the dominator.
     */
    record NaryBooleanPure(
            List<PureOperator> operands,
            List<SourceLocation> operandLocations,
            Connective connective,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return evaluatePures(operands, operandLocations, connective, ctx);
        }

        // Eager and lazy AND/OR produce the same hash because on the pure
        // stratum they evaluate identically. The isEager flag only affects
        // the streaming stratum.
        @Override
        public long semanticHash() {
            return SemanticOperands.connectiveHash(operands, connective);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return SemanticOperands.areEqualConnectives(operands, connective, other);
        }

        @Override
        public BooleanExpression booleanExpression() {
            val children = operands.stream().map(PureOperator::booleanExpression).toList();
            if (connective == CONJUNCTION) {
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
            List<SourceLocation> pureLocations,
            List<StreamOperator> streams,
            List<SourceLocation> streamLocations,
            Connective connective,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val dominator             = connective.dominator();
            val attributeDependencies = new AttributeDependencies();
            val pureResult            = evaluatePures(pures, pureLocations, connective, ctx);
            if (dominator.equals(pureResult)) {
                return new StreamEvaluation(dominator, attributeDependencies);
            }
            Value firstError = pureResult instanceof ErrorValue ? pureResult : null;
            for (var i = 0; i < streams.size(); i++) {
                switch (evalChild(streams.get(i), ctx, attributeDependencies)) {
                case Unbound unbound -> {
                    return new StreamEvaluation(unbound, attributeDependencies);
                }
                case Value value     -> {
                    if (dominator.equals(value)) {
                        return new StreamEvaluation(dominator, attributeDependencies);
                    }
                    if (firstError == null && !(value instanceof BooleanValue)) {
                        firstError = errorOf(value, streamLocations.get(i));
                    }
                }
                }
            }
            return new StreamEvaluation(firstError != null ? firstError : connective.identity(), attributeDependencies);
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
            List<SourceLocation> pureLocations,
            List<StreamOperator> streams,
            List<SourceLocation> streamLocations,
            Connective connective,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val dominator             = connective.dominator();
            val attributeDependencies = new AttributeDependencies();
            val pureResult            = evaluatePures(pures, pureLocations, connective, ctx);
            if (dominator.equals(pureResult)) {
                return new StreamEvaluation(dominator, attributeDependencies);
            }
            Value   firstError       = pureResult instanceof ErrorValue ? pureResult : null;
            boolean seenShortCircuit = false;
            boolean seenUnbound      = false;
            for (var i = 0; i < streams.size(); i++) {
                switch (evalChild(streams.get(i), ctx, attributeDependencies)) {
                case Unbound unbound -> seenUnbound = true;
                case Value value     -> {
                    if (dominator.equals(value)) {
                        seenShortCircuit = true;
                    } else if (firstError == null && !(value instanceof BooleanValue)) {
                        firstError = errorOf(value, streamLocations.get(i));
                    }
                }
                }
            }
            if (seenShortCircuit) {
                return new StreamEvaluation(dominator, attributeDependencies);
            }
            if (seenUnbound) {
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }
            return new StreamEvaluation(firstError != null ? firstError : connective.identity(), attributeDependencies);
        }
    }

    /**
     * Walks the pure stratum in order under Kleene semantics. Returns the
     * dominator as soon as an operand yields it.
     * Otherwise it returns the first error encountered, or the identity when
     * there is none. A pure error does not end the walk, because a later
     * operand may still yield the dominator.
     */
    private static Value evaluatePures(List<PureOperator> pures, List<SourceLocation> pureLocations,
            Connective connective, EvaluationContext ctx) {
        val   dominator  = connective.dominator();
        Value firstError = null;
        for (var i = 0; i < pures.size(); i++) {
            val v = pures.get(i).evaluate(ctx);
            if (dominator.equals(v)) {
                return dominator;
            }
            if (firstError == null && !(v instanceof BooleanValue)) {
                firstError = errorOf(v, pureLocations.get(i));
            }
        }
        return firstError != null ? firstError : connective.identity();
    }

}
