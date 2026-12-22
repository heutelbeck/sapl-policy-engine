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
package io.sapl.compiler.index.smtdd;

import io.sapl.api.model.*;
import io.sapl.api.model.BooleanFormula.*;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryPureValue;
import io.sapl.compiler.expressions.BinaryOperationCompiler.BinaryValuePure;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static io.sapl.util.SaplTesting.TEST_LOCATION;

/**
 * Shared test factory methods for SMTDD tests.
 */
@UtilityClass
class SmtddTestFixtures {

    public static final Map<Long, Value> OPERATOR_RESULTS = new ConcurrentHashMap<>();

    public static IndexPredicate eqPredicate(PureOperator operand, Value constant) {
        val hash       = operand.semanticHash() * 31 + constant.hashCode();
        val eqOperator = new BinaryPureValue(BinaryOperatorType.EQ,
                (leftVal, rightVal, loc) -> leftVal.equals(rightVal) ? Value.TRUE : Value.FALSE, operand, constant,
                TEST_LOCATION, operand.isDependingOnSubscription(), false);
        return new IndexPredicate(hash, eqOperator);
    }

    public static IndexPredicate nePredicate(PureOperator operand, Value constant) {
        val hash       = operand.semanticHash() * 31 + constant.hashCode() + 1;
        val neOperator = new BinaryPureValue(BinaryOperatorType.NE,
                (leftVal, rightVal, loc) -> leftVal.equals(rightVal) ? Value.FALSE : Value.TRUE, operand, constant,
                TEST_LOCATION, operand.isDependingOnSubscription(), false);
        return new IndexPredicate(hash, neOperator);
    }

    /**
     * Creates a BinaryPureValue IN predicate: pureOperand IN collection.
     * The collection is the constant (right-hand value).
     */
    public static IndexPredicate inPredicate(PureOperator operand, Value collection) {
        val hash       = operand.semanticHash() * 31 + collection.hashCode() + 2;
        val inOperator = new BinaryPureValue(BinaryOperatorType.IN, (leftVal, rightVal, loc) -> Value.FALSE, operand,
                collection, TEST_LOCATION, operand.isDependingOnSubscription(), false);
        return new IndexPredicate(hash, inOperator);
    }

    /**
     * Creates a BinaryValuePure HAS_ONE predicate: container HAS pureOperand.
     * The container (object) is the constant (left-hand value).
     */
    public static IndexPredicate hasPredicate(PureOperator operand, Value container) {
        val hash        = operand.semanticHash() * 31 + container.hashCode() + 3;
        val hasOperator = new BinaryValuePure(BinaryOperatorType.HAS_ONE, (leftVal, rightVal, loc) -> Value.FALSE,
                container, operand, TEST_LOCATION, operand.isDependingOnSubscription(), false);
        return new IndexPredicate(hash, hasOperator);
    }

    public static PureOperator stubOperand(long hash) {
        return new PureOperator() {
            @Override
            public Value evaluate(EvaluationContext ctx) {
                return OPERATOR_RESULTS.getOrDefault(hash, Value.FALSE);
            }

            @Override
            public SourceLocation location() {
                return TEST_LOCATION;
            }

            @Override
            public boolean isDependingOnSubscription() {
                return true;
            }

            @Override
            public long semanticHash() {
                return hash;
            }
        };
    }

    /**
     * Creates an operand that shares the given semanticHash with other colliding
     * operands but is only semanticEquals to itself. This models a 64-bit
     * semanticHash collision between two structurally different operands.
     */
    public static PureOperator collidingOperand(long hash) {
        return new PureOperator() {
            @Override
            public Value evaluate(EvaluationContext ctx) {
                return OPERATOR_RESULTS.getOrDefault(System.identityHashCode(this), Value.FALSE);
            }

            @Override
            public SourceLocation location() {
                return TEST_LOCATION;
            }

            @Override
            public boolean isDependingOnSubscription() {
                return true;
            }

            @Override
            public long semanticHash() {
                return hash;
            }

            @Override
            public boolean semanticEquals(PureOperator other) {
                return this == other;
            }
        };
    }

    public static BitSet bitsetOf(int... indices) {
        val bits = new BitSet();
        for (val index : indices) {
            bits.set(index);
        }
        return bits;
    }

    public static List<List<IndexPredicate>> extractPredicates(List<BooleanFormula> formulas) {
        val result = new ArrayList<List<IndexPredicate>>();
        for (val formula : formulas) {
            val predicates = new ArrayList<IndexPredicate>();
            collectPredicates(formula, predicates);
            result.add(predicates);
        }
        return result;
    }

    static void collectPredicates(BooleanFormula formula, List<IndexPredicate> result) {
        switch (formula) {
        case Constant ignored    -> {}
        case Atom(var predicate) -> {
            if (!result.contains(predicate)) {
                result.add(predicate);
            }
        }
        case Not(var operand)    -> collectPredicates(operand, result);
        case Or(var operands)    -> operands.forEach(op -> collectPredicates(op, result));
        case And(var operands)   -> operands.forEach(op -> collectPredicates(op, result));
        }
    }

}
