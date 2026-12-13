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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.ast.ArrayExpression;
import io.sapl.ast.BinaryOperator;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.ast.Expression;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static io.sapl.ast.BinaryOperatorType.EQ;
import static io.sapl.ast.BinaryOperatorType.IN;
import static io.sapl.ast.BinaryOperatorType.LAZY_OR;
import static io.sapl.compiler.expressions.BinaryOperationCompiler.BINARY_OPERATIONS;
import static io.sapl.compiler.expressions.BinaryOperationCompiler.dispatchToShape;

/**
 * Unrolls {@code needle in [a, b]} into {@code needle == a || needle == b}.
 * <p>
 * The policy index matches the comparisons one by one, and a disjunction
 * evaluates its cheapest operands first. A haystack is unrolled if it is
 * written as an array whose elements are all known when compiling and none of
 * them is an error. An element that is undefined is left out, as an array
 * leaves it out.
 * <p>
 * Any other haystack is looked up as a whole. An element that is an error
 * makes the lookup an error whatever the needle is, and the comparisons would
 * hide it behind the first that holds.
 */
@UtilityClass
class InArrayUnrollingCompiler {

    /**
     * Compiles an {@code in} operation, unrolled where its haystack allows it.
     *
     * @param inOperator the {@code in} operation
     * @param ctx the compilation context
     * @return the compiled operation
     */
    static CompiledExpression compile(BinaryOperator inOperator, CompilationContext ctx) {
        val location = inOperator.location();
        val needle   = ExpressionCompiler.compile(inOperator.left(), ctx);
        if (needle instanceof ErrorValue) {
            // The haystack is compiled all the same, so that what it must not hold is
            // refused.
            ExpressionCompiler.compile(inOperator.right(), ctx);
            return needle;
        }
        // A needle that reads an attribute is not unrolled. The policy index matches
        // no operand that reads an attribute, so the comparisons would gain nothing
        // and each of them would evaluate the needle again.
        val constants = needle instanceof StreamOperator ? null : constantsOf(inOperator.right(), ctx);
        if (constants == null) {
            val haystack = ExpressionCompiler.compile(inOperator.right(), ctx);
            if (haystack instanceof ErrorValue) {
                return haystack;
            }
            return apply(IN, needle, haystack, location);
        }
        if (constants.isEmpty()) {
            // No comparison is left to evaluate the needle, which may be an error at
            // evaluation.
            return apply(IN, needle, Value.EMPTY_ARRAY, location);
        }
        var anyHolds = apply(EQ, needle, constants.getFirst(), location);
        for (val constant : constants.subList(1, constants.size())) {
            anyHolds = StratifiedBooleanOperationCompiler.compile(anyHolds, apply(EQ, needle, constant, location),
                    LAZY_OR, location);
        }
        return anyHolds;
    }

    private static CompiledExpression apply(BinaryOperatorType operator, CompiledExpression left,
            CompiledExpression right, SourceLocation location) {
        return dispatchToShape(operator, BINARY_OPERATIONS.get(operator), left, right, location);
    }

    /**
     * @return the defined elements of a haystack written as an array, or
     * {@code null} if it is not written as an array or one of its elements is an
     * error or not known when compiling
     */
    private static @Nullable List<Value> constantsOf(Expression haystack, CompilationContext ctx) {
        if (!(haystack instanceof ArrayExpression(var elements, var ignoredLocation))) {
            return null;
        }
        val constants = new ArrayList<Value>(elements.size());
        for (val element : elements) {
            val compiled = ExpressionCompiler.compile(element, ctx);
            if (!(compiled instanceof Value constant) || constant instanceof ErrorValue) {
                return null;
            }
            if (!(constant instanceof UndefinedValue)) {
                constants.add(constant);
            }
        }
        return constants;
    }

}
