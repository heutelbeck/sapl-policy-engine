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
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.operators.ArithmeticOperators;
import io.sapl.compiler.operators.BooleanOperators;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.api.model.ValueIdentity.areIdentical;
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
        return compile(xd.operands(), ctx, xd.location(), BinaryOperatorType.XOR, BooleanOperators::xor,
                BooleanOperators::booleanOperand);
    }

    public CompiledExpression compileProduct(Product p, CompilationContext ctx) {
        return compile(p.operands(), ctx, p.location(), BinaryOperatorType.MUL, ArithmeticOperators::multiply,
                ArithmeticOperators::numberOperand);
    }

    private CompiledExpression compile(List<Expression> operands, CompilationContext ctx, SourceLocation location,
            BinaryOperatorType opType, BinaryOperation op, OperandCheck check) {

        // Compile all operands and categorize by strata
        val values  = new ArrayList<Value>();
        val pures   = new ArrayList<PureOperator>();
        val streams = new ArrayList<StreamOperator>();

        for (val operand : operands) {
            val compiled = ExpressionCompiler.compile(operand, ctx);
            switch (compiled) {
            case Value v          -> values.add(v);
            case PureOperator p   -> pures.add(p);
            case StreamOperator s -> streams.add(s);
            }
        }

        // Fold values at compile time (cheapest stratum)
        Value valueResult = foldValues(values, op, location);
        if (valueResult instanceof ErrorValue) {
            return valueResult; // Compile-time error. No need to evaluate anything else.
        }

        // Determine return type based on remaining strata
        if (pures.isEmpty() && streams.isEmpty()) {
            // All values. Return folded result.
            return valueResult != null ? valueResult : Value.error(ERROR_EMPTY_NARY_EXPRESSION);
        }

        if (streams.isEmpty()) {
            // Values + Pures only: return PureOperator
            boolean dependsOnSubscription = pures.stream().anyMatch(PureOperator::isDependingOnSubscription);
            boolean isRelative            = pures.stream().anyMatch(PureOperator::isRelativeExpression);
            return new NaryPure(opType, op, valueResult, pures, location, dependsOnSubscription, isRelative);
        }

        // Has streams: return StreamOperator
        return new NaryStream(op, check, valueResult, pures, streams, location);
    }

    /**
     * Fold all Value operands at compile time.
     *
     * @return null if values is empty, the folded result otherwise.
     * Returns ErrorValue if any value is an error or type mismatch occurs.
     */
    private Value foldValues(List<Value> values, BinaryOperation op, SourceLocation location) {
        Value result = null;
        for (val value : values) {
            result = folded(result, value, op, location);
            if (result instanceof ErrorValue) {
                return result;
            }
        }
        return result;
    }

    /**
     * Folds an operand into what the operands before it gave. An operand that
     * failed stays that error.
     *
     * @return the operand itself if it is the first or an error, the operation
     * applied to both otherwise
     */
    private static Value folded(@Nullable Value result, Value operand, BinaryOperation op, SourceLocation location) {
        if (result == null || operand instanceof ErrorValue) {
            return operand;
        }
        return op.apply(result, operand, location);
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
            result = folded(result, pure.evaluate(ctx), op, location);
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
            if (opType == XOR) {
                return SemanticOperands.exclusiveOrHash(this);
            }
            // A product of three or more numbers is rounded after every step, so its order
            // counts.
            val kind        = (long) opType.hashCode();
            val childHashes = pures.stream().mapToLong(PureOperator::semanticHash).toArray();
            if (valueResult == null) {
                return SemanticHashing.ordered(kind, childHashes);
            }
            val allHashes = new long[childHashes.length + 1];
            allHashes[0] = SemanticHashing.valueHash(valueResult);
            System.arraycopy(childHashes, 0, allHashes, 1, childHashes.length);
            return SemanticHashing.ordered(kind, allHashes);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            if (opType == XOR) {
                return SemanticOperands.areEqualExclusiveOrs(this, other);
            }
            return other instanceof NaryPure nary && opType == nary.opType
                    && areIdentical(valueResult, nary.valueResult) && areEqualInOrder(pures, nary.pures);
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
    }

    /**
     * N-ary operation with at least one Stream operand.
     * <p>
     * At runtime:
     * 1. Evaluates all pures first (before walking any streams)
     * 2. If pure evaluation fails, returns error without walking streams
     * 3. Walks every stream operand against the snapshot, accumulating
     * attribute dependencies even past an error
     * 4. Folds stream values with the pre-combined result from values+pures
     * 5. While an operand has no value, one of a kind the operator refuses
     * decides the error alone
     */
    record NaryStream(
            BinaryOperation op,
            OperandCheck check,
            Value valueResult,
            List<PureOperator> pures,
            List<StreamOperator> streams,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();

            val preCombined = evaluateAndFoldPures(valueResult, pures, op, location, ctx);
            if (preCombined instanceof ErrorValue) {
                return new StreamEvaluation(preCombined, attributeDependencies);
            }

            val state = foldStreams(ctx, preCombined, attributeDependencies);

            if (state.firstError != null) {
                return new StreamEvaluation(state.firstError, attributeDependencies);
            }
            if (state.seenUnbound) {
                // The operands folded before the first one without a value are not yet
                // checked. The first of them is taken over unchecked.
                val decided = state.result == null ? null : check.errorOf(state.result, location);
                if (decided != null) {
                    return new StreamEvaluation(decided, attributeDependencies);
                }
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }
            if (state.result == null) {
                return new StreamEvaluation(Value.error(ERROR_EMPTY_NARY_EXPRESSION), attributeDependencies);
            }
            return new StreamEvaluation(state.result, attributeDependencies);
        }

        private FoldState foldStreams(EvaluationContext ctx, Value preCombined,
                AttributeDependencies attributeDependencies) {
            Value   result      = preCombined;
            boolean seenUnbound = false;
            Value   firstError  = null;
            for (val s : streams) {
                val folding = firstError == null && !seenUnbound;
                switch (evalChild(s, ctx, attributeDependencies)) {
                case Unbound ignored          -> seenUnbound = true;
                case ErrorValue error         -> firstError = firstError == null ? error : firstError;
                case Value value when folding -> {
                    result = folded(result, value, op, location);
                    if (result instanceof ErrorValue) {
                        firstError = result;
                    }
                }
                case Value value              -> {
                    // After an error or an unbound value the remaining values are not combined.
                    // After an unbound value, one of a kind the operator refuses decides the
                    // error alone.
                    if (firstError == null) {
                        firstError = check.errorOf(value, location);
                    }
                }
                }
            }
            return new FoldState(result, firstError, seenUnbound);
        }

        private record FoldState(Value result, Value firstError, boolean seenUnbound) {}
    }
}
