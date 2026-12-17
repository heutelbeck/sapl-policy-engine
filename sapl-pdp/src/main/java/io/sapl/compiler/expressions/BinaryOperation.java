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
import io.sapl.compiler.expressions.BinaryOperationCompiler.OperandChecks;
import lombok.val;

import static io.sapl.api.model.StreamOperator.evalChild;

/**
 * Binary op functional interface.
 * <p>
 * JIT optimization: Because the implementations are a closed set,
 * the JVM can use a type-check + jump table instead of indirect dispatch.
 * This achieves near-VIRTUAL_INLINED performance without record explosion.
 * <p>
 * Each implementor is the apply function. The default {@link #evalEager}
 * method drives a binary stream-operator node end-to-end against its
 * children: walks left and right via
 * {@link io.sapl.api.model.StreamOperator#evalChild} accumulating
 * subscriptions from any stream children, holds the first
 * {@link ErrorValue}, is unbound at the end if a child was unbound, and
 * otherwise calls {@link #apply}.
 */
@FunctionalInterface
public interface BinaryOperation {
    Value apply(Value left, Value right, SourceLocation location);

    /**
     * Eager binary evaluation: walks both children to accumulate the
     * maximum subscription set, holds the first {@link ErrorValue},
     * returns it after the full walk. An unbound child makes the result
     * unbound, unless the other child is a value its check refuses. On a
     * clean walk with no error, applies the op.
     * Precedence at the end: error &gt; refused operand &gt; unbound &gt;
     * applied result.
     *
     * @param left the left operand expression
     * @param right the right operand expression
     * @param checks the checks that decide the error on one known operand
     * @param location the source location for error reporting
     * @param ctx the evaluation context
     * @return the evaluation result with accumulated subscriptions
     */
    default StreamEvaluation evalEager(CompiledExpression left, CompiledExpression right, OperandChecks checks,
            SourceLocation location, EvaluationContext ctx) {
        val attributeDependencies = new AttributeDependencies();
        val leftResult            = evalChild(left, ctx, attributeDependencies);
        val rightResult           = evalChild(right, ctx, attributeDependencies);
        if (leftResult instanceof ErrorValue) {
            return new StreamEvaluation(leftResult, attributeDependencies);
        }
        if (rightResult instanceof ErrorValue) {
            return new StreamEvaluation(rightResult, attributeDependencies);
        }
        if (leftResult instanceof Value leftValue && rightResult instanceof Value rightValue) {
            return new StreamEvaluation(apply(leftValue, rightValue, location), attributeDependencies);
        }
        // One operand has no value yet. A known operand of a kind the operator refuses
        // decides the error alone. Both operands stay subscribed.
        Value decided = null;
        if (leftResult instanceof Value leftValue) {
            decided = checks.left().errorOf(leftValue, location);
        } else if (rightResult instanceof Value rightValue) {
            decided = checks.right().errorOf(rightValue, location);
        }
        if (decided != null) {
            return new StreamEvaluation(decided, attributeDependencies);
        }
        return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
    }
}
