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
package io.sapl.compiler.policyset;

import io.sapl.api.model.*;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.ast.Expression;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.compiler.expressions.NaryBooleanCompiler;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.List;

@UtilityClass
public class ForExpressionCompiler {
    static final String ERROR_FOR_EXPRESSION_RELATIVE_ACCESSOR = "The for-expression contains a top-level relative value accessor (@ or #) outside of any expression that may set its value.";
    static final String ERROR_FOR_EXPRESSION_STATIC            = "The for-expression statically evaluates to an error: %s";
    static final String ERROR_FOR_EXPRESSION_STREAM_OPERATOR   = "The for-expression must not contain attributes operators <>!.";

    public CompiledExpression compileForExpressionWithSchemas(Expression forExpression,
            CompiledExpression schemaValidator, CompilationContext ctx) {
        val compiledForExpression = compileForExpression(forExpression, ctx);
        if (schemaValidator != null) {
            if (forExpression == null) {
                return schemaValidator;
            }
            return StratifiedBooleanOperationCompiler.compile(schemaValidator, compiledForExpression,
                    BinaryOperatorType.LAZY_AND, forExpression.location());
        }

        return compiledForExpression;
    }

    /**
     * Compiles the for-expression of a policy set alone, without its schemas.
     *
     * @param forExpression the for-expression, or null if the set has none
     * @param ctx the compilation context
     * @return the compiled for-expression, {@code TRUE} if the set has none
     * @throws SaplCompilerException if the for-expression is an error known when
     * compiling, reads a relative value outside of an expression that sets it,
     * or reads attributes
     */
    public CompiledExpression compileForExpression(Expression forExpression, CompilationContext ctx) {
        // A for-expression is a single Boolean condition. Wrapping it in a one-operand n-ary
        // AND coerces a non-Boolean result to a type error (identical to a body
        // condition) while leaving the Boolean structure transparent to the index.
        if (forExpression == null) {
            return Value.TRUE;
        }
        val compiledForExpression = NaryBooleanCompiler.compileLazyConjunction(
                List.of(ExpressionCompiler.compile(forExpression, ctx)), forExpression.location());
        if (compiledForExpression instanceof ErrorValue error) {
            throw new SaplCompilerException(ERROR_FOR_EXPRESSION_STATIC.formatted(error.message()),
                    forExpression.location());
        }
        if (compiledForExpression instanceof PureOperator po && po.isRelativeExpression()) {
            throw new SaplCompilerException(ERROR_FOR_EXPRESSION_RELATIVE_ACCESSOR, forExpression.location());
        }
        if (compiledForExpression instanceof StreamOperator) {
            throw new SaplCompilerException(ERROR_FOR_EXPRESSION_STREAM_OPERATOR, forExpression.location());
        }
        return compiledForExpression;
    }
}
