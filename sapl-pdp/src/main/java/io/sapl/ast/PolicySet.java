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
package io.sapl.ast;

import io.sapl.api.model.SourceLocation;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.compiler.expressions.SaplCompilerException;
import lombok.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A policy set document containing multiple policies.
 *
 * @param imports import statements, empty list if none
 * @param name the name of the policy set
 * @param documentId the id of the document, derived from the name
 * @param combiningAlgorithm how the votes of the policies are combined
 * @param outcome the effects the policy set can vote for
 * @param hasConstraints whether a policy of the set has obligations, advice or
 * a transformation
 * @param forExpression optional for-expression (the 'for' clause), null if none
 * @param forExpressionLocation where the for-expression is written, null if there
 * is none. The expression itself may be located at a part of it, as parentheses
 * and folded negations do not belong to it
 * @param schemaCondition the schemas of the document as one condition, null
 * if it declares none
 * @param variables variable definitions at policy set level, empty list if none
 * @param policies the policies in this set, at least one required
 * @param location source location
 */
public record PolicySet(
        @NonNull List<Import> imports,
        @NonNull String name,
        @NonNull String documentId,
        @NonNull CombiningAlgorithm combiningAlgorithm,
        @NonNull Outcome outcome,
        boolean hasConstraints,
        @Nullable Expression forExpression,
        @Nullable SourceLocation forExpressionLocation,
        @Nullable SchemaCondition schemaCondition,
        @NonNull List<VariableDefinition> variables,
        @NonNull List<Policy> policies,
        @NonNull SourceLocation location) implements SaplDocument {

    static final String ERROR_REQUIRES_AT_LEAST_ONE_POLICY = "Policy set must contain at least one policy.";

    public PolicySet {
        imports   = List.copyOf(imports);
        variables = List.copyOf(variables);
        policies  = List.copyOf(policies);
        if (policies.isEmpty()) {
            throw new SaplCompilerException(ERROR_REQUIRES_AT_LEAST_ONE_POLICY, location);
        }
    }
}
