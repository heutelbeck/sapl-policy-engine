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

import io.sapl.api.model.ReservedIdentifiers;
import io.sapl.ast.Effect;
import io.sapl.ast.PolicySet;
import io.sapl.ast.PolicySetVoterMetadata;
import io.sapl.ast.VariableDefinition;
import io.sapl.compiler.combining.FirstVoteCompiler;
import io.sapl.compiler.combining.PriorityVoteCompiler;
import io.sapl.compiler.combining.UnanimousVoteCompiler;
import io.sapl.compiler.combining.UniqueVoteCompiler;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.policy.PolicyCompiler;
import io.sapl.compiler.policy.SchemaValidatorCompiler;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.HashSet;
import java.util.List;

@UtilityClass
public class PolicySetCompiler {

    public static final String ERROR_NAME_COLLISION        = "Name collision during compilation of policy set. The policy with the name \"%s\" is defined at least twice.";
    public static final String ERROR_VARIABLE_REDEFINITION = "Redefinition of variable %s not permitted.";

    public static CompiledPolicySet compilePolicySet(PolicySet policySet, CompilationContext ctx) {
        compilePolicySetVariables(policySet, ctx);
        val metadata         = new PolicySetVoterMetadata(policySet.name(), ctx.getPdpId(), ctx.getConfigurationId(),
                policySet.documentId(), policySet.combiningAlgorithm(), policySet.outcome(),
                policySet.hasConstraints());
        val compiledPolicies = policySet.policies().stream().map(policy -> PolicyCompiler.compilePolicy(policy, ctx))
                .toList();
        assertPolicyNamesAreUnique(compiledPolicies);
        val schemaValidator  = SchemaValidatorCompiler.compileValidator(policySet.schemaCondition(), ctx);
        val isApplicable     = TargetExpressionCompiler.compileTargetExpression(policySet.target(), schemaValidator,
                ctx);
        val algorithm        = policySet.combiningAlgorithm();
        val defaultDecision  = algorithm.defaultDecision();
        val errorHandling    = algorithm.errorHandling();
        val voterAndCoverage = switch (algorithm.votingMode()) {
                             case FIRST            -> FirstVoteCompiler.compilePolicySet(policySet, compiledPolicies,
                                     isApplicable, metadata, defaultDecision, errorHandling);
                             case PRIORITY_DENY    -> PriorityVoteCompiler.compilePolicySet(policySet, compiledPolicies,
                                     isApplicable, metadata, Effect.DENY, defaultDecision, errorHandling, ctx);
                             case PRIORITY_PERMIT  -> PriorityVoteCompiler.compilePolicySet(policySet, compiledPolicies,
                                     isApplicable, metadata, Effect.PERMIT, defaultDecision, errorHandling, ctx);
                             case PRIORITY_SUSPEND -> PriorityVoteCompiler.compilePolicySet(policySet, compiledPolicies,
                                     isApplicable, metadata, Effect.SUSPEND, defaultDecision, errorHandling, ctx);
                             case UNANIMOUS        ->
                                 UnanimousVoteCompiler.compilePolicySet(policySet, compiledPolicies, isApplicable,
                                         metadata, defaultDecision, errorHandling, false, ctx);
                             case UNANIMOUS_STRICT ->
                                 UnanimousVoteCompiler.compilePolicySet(policySet, compiledPolicies, isApplicable,
                                         metadata, defaultDecision, errorHandling, true, ctx);
                             case UNIQUE           -> UniqueVoteCompiler.compilePolicySet(policySet, compiledPolicies,
                                     isApplicable, metadata, defaultDecision, errorHandling, ctx);
                             };

        val applicabilityAndVoter = PolicySetUtil.compileApplicabilityAndVoter(isApplicable, voterAndCoverage.voter(),
                metadata);
        return new CompiledPolicySet(isApplicable, voterAndCoverage.voter(), applicabilityAndVoter,
                voterAndCoverage.coverageVoter(), metadata);
    }

    private static void assertPolicyNamesAreUnique(List<? extends CompiledDocument> compiledDocuments) {
        val usedNames = HashSet.<String>newHashSet(compiledDocuments.size());
        for (val compiledPolicy : compiledDocuments) {
            val name = compiledPolicy.metadata().name();
            if (!usedNames.add(name)) {
                throw new SaplCompilerException(ERROR_NAME_COLLISION.formatted(name));
            }
        }
    }

    private static void compilePolicySetVariables(PolicySet policySet, CompilationContext ctx) {
        for (VariableDefinition variableDefinition : policySet.variables()) {
            val name = variableDefinition.name();
            if (ReservedIdentifiers.RESERVED_IDENTIFIERS.contains(name)) {
                throw new SaplCompilerException(ERROR_VARIABLE_REDEFINITION.formatted(name),
                        variableDefinition.location());
            }
            SchemaValidatorCompiler.compileVariableSchemas(variableDefinition.schemas(), ctx);
            val compiledVariable = ExpressionCompiler.compile(variableDefinition.value(), ctx);
            if (!ctx.addGlobalPolicySetVariable(variableDefinition.name(), compiledVariable)) {
                throw new SaplCompilerException(ERROR_VARIABLE_REDEFINITION.formatted(name),
                        variableDefinition.location());
            }
        }
    }

}
