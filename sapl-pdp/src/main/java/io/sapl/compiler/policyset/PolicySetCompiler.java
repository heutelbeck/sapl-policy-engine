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

import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.ReservedIdentifiers;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.ast.Effect;
import io.sapl.ast.PolicySet;
import io.sapl.ast.PolicySetVoterMetadata;
import io.sapl.ast.VariableDefinition;
import io.sapl.compiler.combining.FirstVoteCompiler;
import io.sapl.compiler.combining.PriorityVoteCompiler;
import io.sapl.compiler.combining.UnanimousVoteCompiler;
import io.sapl.compiler.combining.UniqueVoteCompiler;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.document.VoteResultWithCoverage;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionHit;
import io.sapl.compiler.model.Coverage.ForExpressionResult;
import io.sapl.compiler.policy.CoverageVoter;
import io.sapl.compiler.policy.PolicyCompiler;
import io.sapl.compiler.policy.SchemaValidatorCompiler;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
        val isApplicable     = ForExpressionCompiler.compileForExpressionWithSchemas(policySet.forExpression(),
                schemaValidator, ctx);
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
        val coverageVoter         = new SchemaAndForExpressionHits(voterAndCoverage.coverageVoter(), schemaValidator,
                ForExpressionCompiler.compileForExpression(policySet.forExpression(), ctx),
                policySet.forExpressionLocation(), policySet.location(),
                outcomeResults(isApplicable, defaultDecision, compiledPolicies));
        return new CompiledPolicySet(isApplicable, voterAndCoverage.voter(), applicabilityAndVoter, coverageVoter,
                metadata);
    }

    /**
     * The results the outcome of a policy set has to cover: the effects of its
     * policies, the result of its default decision and not applicable if its
     * for-expression or its schemas can refuse a subscription. The default
     * decision is reached without an error only when no policy votes, so it is
     * required only if each policy can be not applicable. A default decision
     * of abstain gives not applicable.
     */
    private static Set<CoverageResult> outcomeResults(CompiledExpression isApplicable, DefaultDecision defaultDecision,
            List<? extends CompiledDocument> policies) {
        val results                = EnumSet.noneOf(CoverageResult.class);
        var everyPolicyCanNotApply = true;
        for (val policy : policies) {
            results.addAll(Coverage.effectResults(policy.metadata().outcome()));
            everyPolicyCanNotApply &= canBeNotApplicable(policy);
        }
        if (everyPolicyCanNotApply) {
            results.add(switch (defaultDecision) {
            case ABSTAIN -> CoverageResult.NOT_APPLICABLE;
            case DENY    -> CoverageResult.DENY;
            case PERMIT  -> CoverageResult.PERMIT;
            case SUSPEND -> CoverageResult.SUSPEND;
            });
        }
        if (!Value.TRUE.equals(isApplicable)) {
            results.add(CoverageResult.NOT_APPLICABLE);
        }
        return results;
    }

    private static boolean canBeNotApplicable(CompiledDocument policy) {
        return policy.coverageItems().stream().anyMatch(item -> item instanceof Coverage.OutcomeItem outcome
                && outcome.branches().contains(CoverageResult.NOT_APPLICABLE));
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

    /**
     * The coverage voter of a policy set with a hit for each enforced schema it
     * evaluates and the hit of its for-expression alone, and with where the set
     * is written and the decision of its vote. The vote and the coverage of
     * the policies come from the coverage voter of the combining algorithm,
     * which knows the schemas and the for-expression only together.
     */
    record SchemaAndForExpressionHits(
            CoverageVoter coverageVoter,
            CompiledExpression schemaValidator,
            CompiledExpression forExpression,
            @Nullable SourceLocation forExpressionLocation,
            SourceLocation location,
            Set<CoverageResult> outcomeResults) implements CoverageVoter {

        @Override
        public List<? extends CompiledDocument> documents() {
            return coverageVoter.documents();
        }

        @Override
        public List<Coverage.CoverageItem> coverageItems() {
            val items = new ArrayList<Coverage.CoverageItem>(SchemaValidatorCompiler.schemaItems(schemaValidator));
            items.add(new Coverage.PolicySetOutcomeItem(location, outcomeResults));
            if (forExpressionLocation != null) {
                items.add(new Coverage.ForExpressionItem(forExpressionLocation));
            }
            items.addAll(coverageVoter.coverageItems());
            return CoverageVoter.inWrittenOrder(items);
        }

        @Override
        public VoteResultWithCoverage evaluate(EvaluationContext ctx) {
            val result = coverageVoter.evaluate(ctx);
            if (!(result
                    .coverage() instanceof PolicySetCoverage(var voter, var ignoredLocation, var ignoredDecision, var ignoredSchemaHits, var ignoredForExpressionHit, var policyCoverages))) {
                return result;
            }
            val schemaHits = new ArrayList<ConditionHit>();
            val schemas    = schemaValidator instanceof PureOperator validator
                    ? SchemaValidatorCompiler.recordSchemaHits(validator, ctx, schemaHits)
                    : schemaValidator;
            val vote       = result.voteResult().vote();
            val decision   = vote == null ? null : vote.authorizationDecision().decision();
            return new VoteResultWithCoverage(result.voteResult(), new PolicySetCoverage(voter, location, decision,
                    schemaHits, forExpressionHit(schemas, ctx), policyCoverages));
        }

        // As in the applicability of the set, schemas that refuse the subscription
        // leave the for-expression unevaluated, also when the set has none.
        private ForExpressionHit forExpressionHit(CompiledExpression schemas, EvaluationContext ctx) {
            if (Value.FALSE.equals(schemas)) {
                return Coverage.FOR_EXPRESSION_NOT_EVALUATED;
            }
            if (forExpressionLocation == null) {
                return Coverage.NO_FOR_EXPRESSION;
            }
            return switch (forExpression) {
            case Value match            -> new ForExpressionResult(match, forExpressionLocation);
            case PureOperator operator  -> new ForExpressionResult(operator.evaluate(ctx), forExpressionLocation);
            case StreamOperator ignored -> Coverage.FOR_EXPRESSION_NOT_EVALUATED;
            };
        }
    }
}
