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
public class TargetExpressionCompiler {
    static final String ERROR_TARGET_RELATIVE_ACCESSOR = "The target expression contains a top-level relative value accessor (@ or #) outside of any expression that may set its value.";
    static final String ERROR_TARGET_STATIC            = "The target expression statically evaluates to an error: %s.";
    static final String ERROR_TARGET_STREAM_OPERATOR   = "Target expression must not contain attributes operators <>!.";

    public CompiledExpression compileTargetExpression(Expression targetExpression, CompiledExpression schemaValidator,
            CompilationContext ctx) {
        val compiledTarget = compileTarget(targetExpression, ctx);
        if (schemaValidator != null) {
            if (targetExpression == null) {
                return schemaValidator;
            }
            return StratifiedBooleanOperationCompiler.compile(schemaValidator, compiledTarget,
                    BinaryOperatorType.LAZY_AND, targetExpression.location());
        }

        return compiledTarget;
    }

    /**
     * Compiles the target of a policy set alone, without its schemas.
     *
     * @param targetExpression the target, or null if the set has none
     * @param ctx the compilation context
     * @return the compiled target, {@code TRUE} if the set has none
     * @throws SaplCompilerException if the target is an error known when
     * compiling, reads a relative value outside of an expression that sets it,
     * or reads attributes
     */
    public CompiledExpression compileTarget(Expression targetExpression, CompilationContext ctx) {
        // A target is a single Boolean condition. Wrapping it in a one-operand n-ary
        // AND coerces a non-Boolean result to a type error (identical to a body
        // condition) while leaving the Boolean structure transparent to the index.
        val compiledTarget = targetExpression == null ? Value.TRUE
                : NaryBooleanCompiler.compileLazyConjunction(List.of(ExpressionCompiler.compile(targetExpression, ctx)),
                        targetExpression.location());
        if (compiledTarget instanceof ErrorValue error) {
            throw new SaplCompilerException(ERROR_TARGET_STATIC.formatted(error), targetExpression.location());
        }
        if (compiledTarget instanceof PureOperator po && po.isRelativeExpression()) {
            throw new SaplCompilerException(ERROR_TARGET_RELATIVE_ACCESSOR, targetExpression.location());
        }
        if (compiledTarget instanceof StreamOperator) {
            throw new SaplCompilerException(ERROR_TARGET_STREAM_OPERATOR, targetExpression.location());
        }
        return compiledTarget;
    }
}
