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
import io.sapl.ast.*;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPurePure;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPureValue;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryValuePure;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.operators.ArithmeticOperators;
import io.sapl.compiler.operators.BooleanOperators;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.ast.BinaryOperatorType.XOR;

/**
 * Compiles N-ary operators: ExclusiveDisjunction (XOR), Product.
 * <p>
 * These operators cannot short-circuit (all operands must be evaluated),
 * but we still apply cost-stratified optimization:
 * <ul>
 * <li>Fold all Value operands at compile time</li>
 * <li>Evaluate Pure operands before walking Streams</li>
 * <li>Return error early without walking the stream stratum</li>
 * </ul>
 * <p>
 * Cost strata (cheapest first): Value, Pure, Stream
 * <p>
 * Operands are folded by strata, not in the order of the source. The result of
 * XOR does not depend on the order. The result of a product can, because it is
 * rounded after every step.
 */
@UtilityClass
public class NaryOperatorCompiler {

    static final String ERROR_EMPTY_NARY_EXPRESSION = "Empty N-ary expression.";

    public CompiledExpression compileXor(ExclusiveDisjunction xd, CompilationContext ctx) {
        return compile(xd.operands(), ctx, xd.location(), BinaryOperatorType.XOR, BooleanOperators::xor);
    }

    public CompiledExpression compileProduct(Product p, CompilationContext ctx) {
        return compile(p.operands(), ctx, p.location(), BinaryOperatorType.MUL, ArithmeticOperators::multiply);
    }

    private CompiledExpression compile(List<Expression> operands, CompilationContext ctx, SourceLocation location,
            BinaryOperatorType opType, BinaryOperation op) {

        return combine(operands.stream().map(operand -> ExpressionCompiler.compile(operand, ctx)).toList(), location,
                opType, op);
    }

    /**
     * Combines compiled operands. Operands of an exclusive or without streams that
     * are exclusive ors take part with their own operands, so that parentheses do
     * not make a difference.
     */
    static CompiledExpression combine(List<CompiledExpression> operands, SourceLocation location,
            BinaryOperatorType opType, BinaryOperation op) {

        // Categorize operands by strata
        val values  = new ArrayList<Value>();
        val pures   = new ArrayList<PureOperator>();
        val streams = new ArrayList<StreamOperator>();

        for (val operand : operands) {
            switch (operand) {
            case Value v                                                      -> values.add(v);
            case BinaryPurePure xor when opType == XOR && isExclusiveOr(xor)  -> {
                pures.add(xor.lp());
                pures.add(xor.rp());
            }
            case BinaryValuePure xor when opType == XOR && isExclusiveOr(xor) -> {
                values.add(xor.lv());
                pures.add(xor.rp());
            }
            case BinaryPureValue xor when opType == XOR && isExclusiveOr(xor) -> {
                values.add(xor.rv());
                pures.add(xor.lp());
            }
            case NaryPure xor when opType == XOR && isExclusiveOr(xor)        -> {
                if (xor.valueResult() != null) {
                    values.add(xor.valueResult());
                }
                pures.addAll(xor.pures());
            }
            case PureOperator p                                               -> pures.add(p);
            case StreamOperator s                                             -> streams.add(s);
            }
        }

        // Fold values at compile time (cheapest stratum)
        Value valueResult = foldValues(values, op, location);
        if (valueResult instanceof ErrorValue) {
            return valueResult; // Compile-time error - no need to evaluate anything else
        }

        // Determine return type based on remaining strata
        if (pures.isEmpty() && streams.isEmpty()) {
            // All values - return folded result
            return valueResult != null ? valueResult : Value.error(ERROR_EMPTY_NARY_EXPRESSION);
        }

        if (streams.isEmpty()) {
            // Values + Pures only: return PureOperator
            boolean dependsOnSubscription = pures.stream().anyMatch(PureOperator::isDependingOnSubscription);
            boolean isRelative            = pures.stream().anyMatch(PureOperator::isRelativeExpression);
            return new NaryPure(opType, op, valueResult, pures, location, dependsOnSubscription, isRelative);
        }

        // Has streams: return StreamOperator
        return new NaryStream(op, valueResult, pures, streams, location);
    }

    static boolean isExclusiveOr(CompiledExpression expression) {
        return switch (expression) {
        case BinaryPurePure binary  -> binary.opType() == XOR;
        case BinaryValuePure binary -> binary.opType() == XOR;
        case BinaryPureValue binary -> binary.opType() == XOR;
        case NaryPure nary          -> nary.opType() == XOR;
        default                     -> false;
        };
    }

    /**
     * Fold all Value operands at compile time.
     *
     * @return null if values is empty, the folded result otherwise.
     * Returns ErrorValue if any value is an error or type mismatch occurs.
     */
    private Value foldValues(List<Value> values, BinaryOperation op, SourceLocation location) {
        if (values.isEmpty()) {
            return null;
        }
        Value result = values.getFirst();
        if (result instanceof ErrorValue) {
            return result;
        }
        for (int i = 1; i < values.size(); i++) {
            result = op.apply(result, values.get(i), location);
            if (result instanceof ErrorValue) {
                return result;
            }
        }
        return result;
    }

    /**
     * Evaluates pure operators and folds them with an initial value using the given
     * operation.
     *
     * @return the folded result (may be null if initial is null and pures is
     * empty),
     * or ErrorValue if evaluation fails
     */
    private static Value evaluateAndFoldPures(Value initial, List<PureOperator> pures, BinaryOperation op,
            SourceLocation location, EvaluationContext ctx) {
        Value result = initial;
        for (val pure : pures) {
            val pv = pure.evaluate(ctx);
            if (pv instanceof ErrorValue) {
                return pv;
            }
            result = result == null ? pv : op.apply(result, pv, location);
            if (result instanceof ErrorValue) {
                return result;
            }
        }
        return result;
    }

    /**
     * N-ary operation with only Value and Pure operands (no streams).
     * <p>
     * At runtime: evaluates all pures, folding with the pre-computed valueResult.
     * Returns early on any error (type mismatch or propagated error).
     */
    record NaryPure(
            BinaryOperatorType opType,
            BinaryOperation op,
            Value valueResult,
            List<PureOperator> pures,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return evaluateAndFoldPures(valueResult, pures, op, location, ctx);
        }

        @Override
        public long semanticHash() {
            val kind        = (long) opType.hashCode();
            val childHashes = pures.stream().mapToLong(PureOperator::semanticHash).toArray();
            if (valueResult == null) {
                return combined(kind, childHashes);
            }
            val allHashes = new long[childHashes.length + 1];
            allHashes[0] = SemanticHashing.valueHash(valueResult);
            System.arraycopy(childHashes, 0, allHashes, 1, childHashes.length);
            return combined(kind, allHashes);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return other instanceof NaryPure(var otherType, var ignoredOp, var otherValue, var otherPures, var ignoredLocation, var ignoredDependency, var ignoredRelative)
                    && opType == otherType && Objects.equals(valueResult, otherValue)
                    && (isOrderIrrelevant() ? areEqualInAnyOrder(pures, otherPures)
                            : areEqualInOrder(pures, otherPures));
        }

        // A product of three or more numbers is rounded after every step, so its order
        // counts.
        private boolean isOrderIrrelevant() {
            return opType == BinaryOperatorType.XOR;
        }

        private long combined(long kind, long[] hashes) {
            return isOrderIrrelevant() ? SemanticHashing.commutative(kind, hashes)
                    : SemanticHashing.ordered(kind, hashes);
        }
    }

    private static boolean areEqualInOrder(List<PureOperator> mine, List<PureOperator> yours) {
        if (mine.size() != yours.size()) {
            return false;
        }
        for (var i = 0; i < mine.size(); i++) {
            if (!mine.get(i).semanticEquals(yours.get(i))) {
                return false;
            }
        }
        return true;
    }

    static boolean areEqualInAnyOrder(List<PureOperator> mine, List<PureOperator> yours) {
        if (mine.size() != yours.size()) {
            return false;
        }
        val unmatched = new ArrayList<>(yours);
        return mine.stream().allMatch(operand -> removeFirstEqual(unmatched, operand));
    }

    private static boolean removeFirstEqual(List<PureOperator> candidates, PureOperator operand) {
        for (var i = 0; i < candidates.size(); i++) {
            if (operand.semanticEquals(candidates.get(i))) {
                candidates.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * N-ary operation with at least one Stream operand.
     * <p>
     * At runtime:
     * 1. Evaluates all pures first (before walking any streams)
     * 2. If pure evaluation fails, returns error without walking streams
     * 3. Walks every stream operand against the snapshot, accumulating
     * dependencies even past an error
     * 4. Folds stream values with the pre-combined result from values+pures
     */
    record NaryStream(
            BinaryOperation op,
            Value valueResult,
            List<PureOperator> pures,
            List<StreamOperator> streams,
            SourceLocation location) implements StreamOperator {

        @Override
        public ExpressionResult evaluate(EvaluationContext ctx) {
            val deps = HashMap.<SubscriptionKey, List<Occurrence>>newHashMap(streams.size());

            val preCombined = evaluateAndFoldPures(valueResult, pures, op, location, ctx);
            if (preCombined instanceof ErrorValue) {
                return new ExpressionResult(preCombined, deps);
            }

            val state = foldStreams(ctx, preCombined, deps);

            if (state.firstError != null) {
                return new ExpressionResult(state.firstError, deps);
            }
            if (state.seenNull) {
                return new ExpressionResult(null, deps);
            }
            if (state.result == null) {
                return new ExpressionResult(Value.error(ERROR_EMPTY_NARY_EXPRESSION), deps);
            }
            return new ExpressionResult(state.result, deps);
        }

        private FoldState foldStreams(EvaluationContext ctx, Value preCombined,
                Map<SubscriptionKey, List<Occurrence>> deps) {
            Value   result     = preCombined;
            boolean seenNull   = false;
            Value   firstError = null;
            for (val s : streams) {
                val sv = evalChild(s, ctx, deps);
                if (sv == null) {
                    seenNull = true;
                } else if (sv instanceof ErrorValue err) {
                    if (firstError == null) {
                        firstError = err;
                    }
                } else if (firstError == null && !seenNull) {
                    result = result == null ? sv : op.apply(result, sv, location);
                    if (result instanceof ErrorValue) {
                        firstError = result;
                    }
                }
            }
            return new FoldState(result, firstError, seenNull);
        }

        private record FoldState(Value result, Value firstError, boolean seenNull) {}
    }
}
