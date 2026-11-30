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

import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPurePure;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPureValue;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryValuePure;
import io.sapl.compiler.expressions.NaryBooleanCompiler.NaryBooleanPure;
import io.sapl.compiler.expressions.NaryOperatorCompiler.NaryPure;
import io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler.LazyAndPurePure;
import io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler.LazyOrPurePure;
import io.sapl.compiler.index.SemanticHashing;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

import static io.sapl.api.model.ValueIdentity.areIdentical;
import static io.sapl.ast.BinaryOperatorType.XOR;

/**
 * Hash and equality of AND, OR and XOR, for which neither the order nor the
 * parentheses of the operands matter: {@code (a && b) && c} has the operands
 * {@code a}, {@code b} and {@code c}. Only hash and equality see the operands
 * this way. What is evaluated, and where errors are reported, stays as written.
 */
@UtilityClass
class SemanticOperands {

    static long connectiveHash(List<PureOperator> operands, Value dominator) {
        return hash(SemanticHashing.valueHash(dominator), connectiveOperands(operands, dominator));
    }

    static boolean areEqualConnectives(List<PureOperator> operands, Value dominator, @Nullable PureOperator other) {
        val otherOperands = connectiveOperandsOf(other, dominator);
        return otherOperands != null && areEqualConnectives(operands, otherOperands, dominator);
    }

    static boolean areEqualConnectives(List<PureOperator> mine, List<? extends CompiledExpression> yours,
            Value dominator) {
        return areEqualInAnyOrder(connectiveOperands(mine, dominator), connectiveOperands(yours, dominator));
    }

    static long exclusiveOrHash(PureOperator exclusiveOr) {
        return hash(XOR.hashCode(), flattened(List.of(exclusiveOr), SemanticOperands::exclusiveOrOperandsOf));
    }

    static boolean areEqualExclusiveOrs(PureOperator exclusiveOr, @Nullable PureOperator other) {
        return exclusiveOrOperandsOf(other) != null
                && areEqualInAnyOrder(flattened(List.of(exclusiveOr), SemanticOperands::exclusiveOrOperandsOf),
                        flattened(List.of(other), SemanticOperands::exclusiveOrOperandsOf));
    }

    private static List<CompiledExpression> connectiveOperands(List<? extends CompiledExpression> operands,
            Value dominator) {
        return flattened(operands, operand -> connectiveOperandsOf(operand, dominator));
    }

    private static @Nullable List<? extends CompiledExpression> connectiveOperandsOf(
            @Nullable CompiledExpression expression, Value dominator) {
        return switch (expression) {
        case LazyAndPurePure and when Value.FALSE.equals(dominator)                                              ->
            List.of(and.p1(), and.p2());
        case LazyOrPurePure or when Value.TRUE.equals(dominator)                                                 ->
            List.of(or.p1(), or.p2());
        case NaryBooleanPure nary when nary.pendingError() == null && nary.shortCircuitValue().equals(dominator) ->
            nary.operands();
        case null, default                                                                                       ->
            null;
        };
    }

    private static @Nullable List<? extends CompiledExpression> exclusiveOrOperandsOf(
            @Nullable CompiledExpression expression) {
        return switch (expression) {
        case BinaryPurePure xor when xor.opType() == XOR  -> List.of(xor.lp(), xor.rp());
        case BinaryValuePure xor when xor.opType() == XOR -> List.of(xor.lv(), xor.rp());
        case BinaryPureValue xor when xor.opType() == XOR -> List.of(xor.lp(), xor.rv());
        case NaryPure xor when xor.opType() == XOR        -> {
            val operands = new ArrayList<CompiledExpression>(xor.pures());
            if (xor.valueResult() != null) {
                operands.add(xor.valueResult());
            }
            yield operands;
        }
        case null, default                                -> null;
        };
    }

    private static List<CompiledExpression> flattened(List<? extends CompiledExpression> operands,
            Function<CompiledExpression, @Nullable List<? extends CompiledExpression>> operandsOf) {
        val result = new ArrayList<CompiledExpression>();
        addFlattened(operands, operandsOf, result);
        return result;
    }

    private static void addFlattened(List<? extends CompiledExpression> operands,
            Function<CompiledExpression, @Nullable List<? extends CompiledExpression>> operandsOf,
            List<CompiledExpression> result) {
        for (val operand : operands) {
            val inner = operandsOf.apply(operand);
            if (inner == null) {
                result.add(operand);
            } else {
                addFlattened(inner, operandsOf, result);
            }
        }
    }

    private static long hash(long kind, List<CompiledExpression> operands) {
        return SemanticHashing.commutative(kind, operands.stream().mapToLong(SemanticOperands::hashOf).toArray());
    }

    private static long hashOf(CompiledExpression operand) {
        return operand instanceof PureOperator pure ? pure.semanticHash() : SemanticHashing.valueHash((Value) operand);
    }

    // Two different operands with the same hash may be paired wrongly. Then the
    // operators count as different, which is safe.
    private static boolean areEqualInAnyOrder(List<CompiledExpression> mine, List<CompiledExpression> yours) {
        if (mine.size() != yours.size()) {
            return false;
        }
        val byHash      = Comparator.comparingLong(SemanticOperands::hashOf);
        val sortedMine  = mine.stream().sorted(byHash).toList();
        val sortedYours = yours.stream().sorted(byHash).toList();
        for (var i = 0; i < sortedMine.size(); i++) {
            if (!areEqual(sortedMine.get(i), sortedYours.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean areEqual(CompiledExpression mine, CompiledExpression yours) {
        if (mine instanceof PureOperator pure) {
            return yours instanceof PureOperator other && pure.semanticEquals(other);
        }
        return yours instanceof Value other && areIdentical((Value) mine, other);
    }

}
