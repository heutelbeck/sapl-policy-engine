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
import io.sapl.ast.BinaryOperator;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.operators.ArithmeticOperators;
import io.sapl.compiler.operators.BooleanOperators;
import io.sapl.compiler.operators.ComparisonOperators;
import io.sapl.compiler.operators.HasOperators;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.Map;

import static io.sapl.api.model.ValueIdentity.areIdentical;
import static io.sapl.ast.BinaryOperatorType.*;

@UtilityClass
public class BinaryOperationCompiler {

    static final String ERROR_UNIMPLEMENTED_BINARY_OPERATOR = "Unimplemented binary operator: %s.";

    static final Map<BinaryOperatorType, BinaryOperation> BINARY_OPERATIONS = Map.ofEntries(
            // Arithmetic
            Map.entry(ADD, ArithmeticOperators::add), Map.entry(SUB, ArithmeticOperators::subtract),
            Map.entry(MUL, ArithmeticOperators::multiply), Map.entry(DIV, ArithmeticOperators::divide),
            Map.entry(MOD, ArithmeticOperators::modulo),
            // Numeric comparison
            Map.entry(LT, ArithmeticOperators::lessThan), Map.entry(LE, ArithmeticOperators::lessThanOrEqual),
            Map.entry(GT, ArithmeticOperators::greaterThan), Map.entry(GE, ArithmeticOperators::greaterThanOrEqual),
            // Equality
            Map.entry(EQ, (a, b, location) -> ComparisonOperators.equals(a, b)),
            Map.entry(NE, (a, b, location) -> ComparisonOperators.notEquals(a, b)),
            // Membership
            Map.entry(IN, ComparisonOperators::isContainedIn), Map.entry(ANY_IN, ComparisonOperators::anyIn),
            Map.entry(ALL_IN, ComparisonOperators::allIn),
            // Key membership (has operator)
            Map.entry(HAS_ONE, HasOperators::hasOne), Map.entry(HAS_ANY, HasOperators::hasAny),
            Map.entry(HAS_ALL, HasOperators::hasAll),
            // XOR (the only non-short-circuit Boolean operator)
            Map.entry(XOR, BooleanOperators::xor));

    private static final OperandChecks NUMBERS = new OperandChecks(ArithmeticOperators::numberOperand,
            ArithmeticOperators::numberOperand);

    // The checks of the strict operators whose known operand of a refused kind
    // decides the error alone. Every other operator waits for both operands.
    static final Map<BinaryOperatorType, OperandChecks> OPERAND_CHECKS = Map.ofEntries(
            Map.entry(ADD, new OperandChecks(ArithmeticOperators::leftOperandOfAdd, OperandCheck.NONE)),
            Map.entry(SUB, NUMBERS), Map.entry(MUL, NUMBERS), Map.entry(DIV, NUMBERS), Map.entry(MOD, NUMBERS),
            Map.entry(LT, NUMBERS), Map.entry(LE, NUMBERS), Map.entry(GT, NUMBERS), Map.entry(GE, NUMBERS),
            Map.entry(XOR, new OperandChecks(BooleanOperators::booleanOperand, BooleanOperators::booleanOperand)));

    public CompiledExpression compile(BinaryOperator binaryOperation, CompilationContext ctx) {
        val special = tryCompileSpecialCase(binaryOperation, ctx);
        if (special != null) {
            return special;
        }

        val operatorType = binaryOperation.op();
        val op           = BINARY_OPERATIONS.get(operatorType);
        if (op == null) {
            throw new SaplCompilerException(ERROR_UNIMPLEMENTED_BINARY_OPERATOR.formatted(operatorType),
                    binaryOperation);
        }
        val left  = ExpressionCompiler.compile(binaryOperation.left(), ctx);
        val right = ExpressionCompiler.compile(binaryOperation.right(), ctx);
        if (left instanceof ErrorValue) {
            return left;
        }
        if (right instanceof ErrorValue) {
            return right;
        }
        return dispatchToShape(operatorType, op, left, right, binaryOperation.location());
    }

    private CompiledExpression tryCompileSpecialCase(BinaryOperator binaryOperation, CompilationContext ctx) {
        val operatorType = binaryOperation.op();
        if (operatorType == REGEX) {
            return RegexCompiler.compile(binaryOperation, ctx);
        }
        if (operatorType == SUBTEMPLATE) {
            return SubtemplateCompiler.compile(binaryOperation, ctx);
        }
        if (ctx.unrollInOperator() && operatorType == IN) {
            return InArrayUnrollingCompiler.compile(binaryOperation, ctx);
        }
        if ((operatorType == ANY_IN || operatorType == ALL_IN) && binaryOperation.left() instanceof ArrayExpression arr
                && arr.elements().size() == 1) {
            return compile(new BinaryOperator(IN, arr.elements().getFirst(), binaryOperation.right(),
                    binaryOperation.location()), ctx);
        }
        if (operatorType.isBooleanAndOr()) {
            return StratifiedBooleanOperationCompiler.compile(binaryOperation, ctx);
        }
        return null;
    }

    static CompiledExpression dispatchToShape(BinaryOperatorType operatorType, BinaryOperation op,
            CompiledExpression left, CompiledExpression right, SourceLocation loc) {
        if (left instanceof Value lv && right instanceof Value rv) {
            return op.apply(lv, rv, loc);
        }
        if (left instanceof StreamOperator || right instanceof StreamOperator) {
            val checks = OPERAND_CHECKS.getOrDefault(operatorType, OperandChecks.NONE);
            return new BinaryStream(op, checks, left, right, loc);
        }
        return buildPureBinary(operatorType, op, left, right, loc);
    }

    private static PureOperator buildPureBinary(BinaryOperatorType operatorType, BinaryOperation op,
            CompiledExpression left, CompiledExpression right, SourceLocation loc) {
        if (left instanceof Value lv) {
            val rp = (PureOperator) right;
            return new BinaryValuePure(operatorType, op, lv, rp, loc, rp.isDependingOnSubscription(),
                    rp.isRelativeExpression());
        }
        val lp = (PureOperator) left;
        if (right instanceof Value rv) {
            return new BinaryPureValue(operatorType, op, lp, rv, loc, lp.isDependingOnSubscription(),
                    lp.isRelativeExpression());
        }
        val rp = (PureOperator) right;
        return new BinaryPurePure(operatorType, op, lp, rp, loc,
                lp.isDependingOnSubscription() || rp.isDependingOnSubscription(),
                lp.isRelativeExpression() || rp.isRelativeExpression());
    }

    public record BinaryPurePure(
            BinaryOperatorType opType,
            BinaryOperation op,
            PureOperator lp,
            PureOperator rp,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {
        @Override
        public Value evaluate(EvaluationContext ctx) {
            val lv = lp.evaluate(ctx);
            if (lv instanceof ErrorValue) {
                return lv;
            }
            val rv = rp.evaluate(ctx);
            if (rv instanceof ErrorValue) {
                return rv;
            }
            return op.apply(lv, rv, location);
        }

        @Override
        public long semanticHash() {
            if (opType == XOR) {
                return SemanticOperands.exclusiveOrHash(this);
            }
            return SemanticHashing.binaryOp(opType, lp.semanticHash(), rp.semanticHash());
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            if (opType == XOR) {
                return SemanticOperands.areEqualExclusiveOrs(this, other);
            }
            return other instanceof BinaryPurePure(var otherType, var ignoredOp, var otherLeft, var otherRight, var ignoredLocation, var ignoredDependency, var ignoredRelative)
                    && (opType == otherType && areSemanticallyEqual(otherLeft, otherRight)
                            || opType.swapped() == otherType && areSemanticallyEqual(otherRight, otherLeft));
        }

        private boolean areSemanticallyEqual(PureOperator otherLeft, PureOperator otherRight) {
            return lp.semanticEquals(otherLeft) && rp.semanticEquals(otherRight);
        }
    }

    public record BinaryValuePure(
            BinaryOperatorType opType,
            BinaryOperation op,
            Value lv,
            PureOperator rp,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {
        @Override
        public Value evaluate(EvaluationContext ctx) {
            val rv = rp.evaluate(ctx);
            if (rv instanceof ErrorValue) {
                return rv;
            }
            return op.apply(lv, rv, location);
        }

        @Override
        public long semanticHash() {
            if (opType == XOR) {
                return SemanticOperands.exclusiveOrHash(this);
            }
            return SemanticHashing.binaryOp(opType, SemanticHashing.valueHash(lv), rp.semanticHash());
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            if (opType == XOR) {
                return SemanticOperands.areEqualExclusiveOrs(this, other);
            }
            return switch (other) {
            case BinaryValuePure(var otherType, var ignoredOp, var otherValue, var otherOperand, var ignoredLocation, var ignoredDependency, var ignoredRelative) ->
                opType == otherType && areIdentical(lv, otherValue) && rp.semanticEquals(otherOperand);
            case BinaryPureValue(var otherType, var ignoredOp, var otherOperand, var otherValue, var ignoredLocation, var ignoredDependency, var ignoredRelative) ->
                opType.swapped() == otherType && areIdentical(lv, otherValue) && rp.semanticEquals(otherOperand);
            case null,
                    default                                                                                                                                       ->
                false;
            };
        }
    }

    public record BinaryPureValue(
            BinaryOperatorType opType,
            BinaryOperation op,
            PureOperator lp,
            Value rv,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {
        @Override
        public Value evaluate(EvaluationContext ctx) {
            val lv = lp.evaluate(ctx);
            if (lv instanceof ErrorValue) {
                return lv;
            }
            return op.apply(lv, rv, location);
        }

        @Override
        public long semanticHash() {
            if (opType == XOR) {
                return SemanticOperands.exclusiveOrHash(this);
            }
            return SemanticHashing.binaryOp(opType, lp.semanticHash(), SemanticHashing.valueHash(rv));
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            if (opType == XOR) {
                return SemanticOperands.areEqualExclusiveOrs(this, other);
            }
            return switch (other) {
            case BinaryPureValue(var otherType, var ignoredOp, var otherOperand, var otherValue, var ignoredLocation, var ignoredDependency, var ignoredRelative) ->
                opType == otherType && areIdentical(rv, otherValue) && lp.semanticEquals(otherOperand);
            case BinaryValuePure(var otherType, var ignoredOp, var otherValue, var otherOperand, var ignoredLocation, var ignoredDependency, var ignoredRelative) ->
                opType.swapped() == otherType && areIdentical(rv, otherValue) && lp.semanticEquals(otherOperand);
            case null,
                    default                                                                                                                                       ->
                false;
            };
        }
    }

    /**
     * The checks of the left and the right operand of a strict operator.
     *
     * @param left the check of the left operand
     * @param right the check of the right operand
     */
    public record OperandChecks(OperandCheck left, OperandCheck right) {
        /** Checks of an operator that waits for both operands. */
        public static final OperandChecks NONE = new OperandChecks(OperandCheck.NONE, OperandCheck.NONE);
    }

    /**
     * Stream-stratum binary operation. At least one of {@code left} or
     * {@code right} is a {@link StreamOperator}. {@link #evaluate}
     * delegates to {@link BinaryOperation#evalEager} which walks both
     * children to accumulate the maximum subscription set, holds the
     * first error from either side, and returns it after the full walk.
     * A known operand of a kind the operator refuses decides the error
     * before the other operand has a value.
     */
    public record BinaryStream(
            BinaryOperation op,
            OperandChecks checks,
            CompiledExpression left,
            CompiledExpression right,
            SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            return op.evalEager(left, right, checks, location, ctx);
        }
    }

}
