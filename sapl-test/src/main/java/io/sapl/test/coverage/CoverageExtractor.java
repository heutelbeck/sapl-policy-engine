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
package io.sapl.test.coverage;

import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Effect;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.BodyCoverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.DocumentCoverage;
import io.sapl.compiler.model.Coverage.PdpCoverage;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionResult;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteWithCoverage;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Extracts coverage data from traced authorization decisions.
 * <p>
 * Traverses the typed coverage structure produced by the PDP when running with
 * coverage enabled to extract condition hits and for-expression match information.
 */
@UtilityClass
public class CoverageExtractor {

    static final String ERROR_PDP_COVERAGE_CONTAINED = "PdpCoverage is the top-level wrapper and cannot appear as a contained document. Got: %s";
    static final String ERROR_PDP_COVERAGE_NESTED    = "PdpCoverage is the top-level wrapper and cannot appear nested in a PolicySetCoverage. Got: %s";

    // Each enforced schema is a condition of its own, with a true and a false
    // branch as a written condition has.
    private static final long SCHEMA_STATEMENT_ID = 0;

    private static final String TYPE_POLICY = "policy";
    private static final String TYPE_SET    = "set";

    /**
     * Extracts coverage data from a VoteWithCoverage.
     *
     * @param voteWithCoverage the vote with coverage information
     * @param policySources map of policy names to their source code (for HTML
     * reporting)
     * @return list of policy coverage data for all contributing documents
     */
    public static List<PolicyCoverageData> extractCoverage(VoteWithCoverage voteWithCoverage,
            Map<String, String> policySources) {
        val docCoverage = voteWithCoverage.coverage();
        val vote        = voteWithCoverage.vote();

        if (docCoverage instanceof PdpCoverage pdpCoverage) {
            return extractFromContainedDocuments(pdpCoverage.documentCoverages(), vote, policySources);
        }

        return List.of(extractDocumentCoverage(docCoverage, vote, policySources));
    }

    private static List<PolicyCoverageData> extractFromContainedDocuments(List<DocumentCoverage> documents, Vote vote,
            Map<String, String> policySources) {
        val results = new ArrayList<PolicyCoverageData>(documents.size());
        for (val nestedCoverage : documents) {
            results.add(extractDocumentCoverage(nestedCoverage, vote, policySources));
        }
        return results;
    }

    /**
     * Checks if a VoteWithCoverage contains meaningful coverage data.
     *
     * @param voteWithCoverage the vote with coverage to check
     * @return true if coverage data is present
     */
    public static boolean hasCoverageData(VoteWithCoverage voteWithCoverage) {
        return voteWithCoverage.coverage() != null;
    }

    private static PolicyCoverageData extractDocumentCoverage(DocumentCoverage docCoverage, Vote vote,
            Map<String, String> policySources) {
        return switch (docCoverage) {
        case PolicyCoverage pc     -> extractPolicyCoverage(pc, vote, policySources);
        case PolicySetCoverage psc -> extractPolicySetCoverage(psc, vote, policySources);
        case PdpCoverage pdpc      -> throw new IllegalStateException(ERROR_PDP_COVERAGE_CONTAINED.formatted(pdpc));
        };
    }

    private static PolicyCoverageData extractPolicyCoverage(PolicyCoverage policyCoverage, Vote vote,
            Map<String, String> policySources) {
        val voter    = policyCoverage.voter();
        val name     = voter.name();
        val source   = policySources.getOrDefault(name, "");
        val coverage = new PolicyCoverageData(name, source, TYPE_POLICY);

        // Extract condition hits from body coverage
        extractBodyCoverage(policyCoverage.bodyCoverage(), coverage);

        // Record policy outcome
        recordPolicyOutcome(voter, vote, policyCoverage.bodyCoverage(), coverage);

        return coverage;
    }

    private static PolicyCoverageData extractPolicySetCoverage(PolicySetCoverage psCoverage, Vote vote,
            Map<String, String> policySources) {
        val voter    = psCoverage.voter();
        val name     = voter.name();
        val source   = policySources.getOrDefault(name, "");
        val coverage = new PolicyCoverageData(name, source, TYPE_SET);

        extractSchemaHits(psCoverage.schemaHits(), coverage);

        // Extract for-expression hit for the policy set's "for" clause
        extractForExpressionHit(psCoverage.forExpressionHit(), coverage);

        // Extract and merge nested policies' coverage into this set's coverage
        for (val nestedDoc : psCoverage.policyCoverages()) {
            extractNestedDocumentCoverage(nestedDoc, vote, coverage);
        }

        // Record policy set outcome
        recordPolicySetOutcome(voter, vote, coverage);

        return coverage;
    }

    /**
     * Extracts coverage from a nested document and merges it into the parent set's
     * coverage.
     * <p>
     * Nested policies share the same source file as their containing set, so their
     * coverage is merged into the set's PolicyCoverageData with correct line
     * numbers.
     */
    private static void extractNestedDocumentCoverage(DocumentCoverage nestedDoc, Vote vote,
            PolicyCoverageData setCoverage) {
        switch (nestedDoc) {
        case PolicyCoverage(var voter, var bodyCoverage) -> {
            // Extract body coverage (conditions) into parent set
            extractBodyCoverage(bodyCoverage, setCoverage);
            // Record nested policy outcome
            recordPolicyOutcome(voter, vote, bodyCoverage, setCoverage);
        }
        case PolicySetCoverage nestedSet                 -> {
            // Extract nested set's schemas and for-expression
            extractSchemaHits(nestedSet.schemaHits(), setCoverage);
            extractForExpressionHit(nestedSet.forExpressionHit(), setCoverage);
            // Flatten nested set's policies into parent (don't recurse deeper)
            for (val innerDoc : nestedSet.policyCoverages()) {
                extractNestedDocumentCoverage(innerDoc, vote, setCoverage);
            }
        }
        case PdpCoverage pdpc                            ->
            throw new IllegalStateException(ERROR_PDP_COVERAGE_NESTED.formatted(pdpc));
        }
    }

    private static void extractForExpressionHit(Coverage.ForExpressionHit forExpressionHit,
            PolicyCoverageData coverage) {
        switch (forExpressionHit) {
        case ForExpressionResult tr when tr.location() != null -> {
            val matched   = Value.TRUE.equals(tr.match());
            val location  = tr.location();
            val startLine = location.line();
            val endLine   = location.endLine() > 0 ? location.endLine() : startLine;
            coverage.recordForExpressionHit(matched, startLine, endLine);
        }
        case ForExpressionResult tr                            -> {
            // Fallback for ForExpressionResult with null location (first case handles non-null)
            val matched = Value.TRUE.equals(tr.match());
            coverage.recordForExpressionHit(matched);
        }
        case Coverage.NoForExpression ignored                  ->
            // A set without a for-expression matches every subscription its schemas
            // accept, so it counts as a matched for-expression.
            coverage.recordForExpressionHit(true);
        case Coverage.ForExpressionNotEvaluated ignored -> {
            // The for-expression was not evaluated (set not reached or refused by its schemas)
            // Don't record anything
        }
        }
    }

    private static void extractBodyCoverage(BodyCoverage bodyCoverage, PolicyCoverageData coverage) {
        if (bodyCoverage == null) {
            return;
        }
        extractSchemaHits(bodyCoverage.schemaHits(), coverage);
        for (val hit : bodyCoverage.hits()) {
            extractConditionHit(hit, coverage);
        }
    }

    private static void extractSchemaHits(List<ConditionHit> schemaHits, PolicyCoverageData coverage) {
        for (val hit : schemaHits) {
            extractConditionHit(new ConditionHit(hit.result(), hit.location(), SCHEMA_STATEMENT_ID), coverage);
        }
    }

    private static void extractConditionHit(ConditionHit hit, PolicyCoverageData coverage) {
        val result = hit.result();

        // Only record Boolean results. Skip errors.
        if (!(result instanceof BooleanValue(boolean boolValue))) {
            return;
        }

        val statementId = (int) hit.statementId();
        val location    = hit.location();

        if (location != null) {
            val startLine = location.line();
            val endLine   = location.endLine() > 0 ? location.endLine() : startLine;
            val startChar = location.column() > 0 ? location.column() - 1 : 0; // Convert 1-based to 0-based
            val endChar   = location.endColumn() > 0 ? location.endColumn() - 1 : 0;
            coverage.recordConditionHit(statementId, startLine, endLine, startChar, endChar, boolValue);
        } else {
            // No location. Use line 0 as fallback.
            coverage.recordConditionHit(statementId, 0, 0, 0, 0, boolValue);
        }
    }

    /**
     * Records policy outcome for coverage tracking.
     * <p>
     * Determines whether the policy returned its effect (PERMIT/DENY/SUSPEND) or
     * NOT_APPLICABLE, and records this for branch coverage.
     */
    private static void recordPolicyOutcome(VoterMetadata voter, Vote vote, BodyCoverage bodyCoverage,
            PolicyCoverageData coverage) {
        val outcome       = voter.outcome();
        val decision      = vote.authorizationDecision().decision();
        val hasConditions = bodyCoverage != null && bodyCoverage.numberOfConditions() > 0;

        // effectReturned: true if the actual decision matches the policy's
        // declared outcome
        val effectReturned = isEffectReturned(outcome, decision);

        // Use line 1 as default location for policy outcome (represents the policy as a
        // whole)
        coverage.recordPolicyOutcome(1, 1, 0, 0, effectReturned, hasConditions);
    }

    /**
     * Records policy set outcome for coverage tracking.
     */
    private static void recordPolicySetOutcome(VoterMetadata voter, Vote vote, PolicyCoverageData coverage) {
        val outcome  = voter.outcome();
        val decision = vote.authorizationDecision().decision();

        // Policy sets don't have conditions in the same sense, but we track their
        // outcome
        val effectReturned = isEffectReturned(outcome, decision);

        // Use line 1 as default location
        coverage.recordPolicyOutcome(1, 1, 0, 0, effectReturned, false);
    }

    /**
     * Determines if the actual decision matches the expected outcome (effect).
     * The outcome carries the effect set the policy was configured for. The
     * decision is what actually came out. They match iff the outcome's effect
     * set contains the decision-as-effect (and the decision is concrete).
     */
    private static boolean isEffectReturned(Outcome outcome, Decision decision) {
        return switch (decision) {
        case PERMIT                        -> outcome.contains(Effect.PERMIT);
        case DENY                          -> outcome.contains(Effect.DENY);
        case SUSPEND                       -> outcome.contains(Effect.SUSPEND);
        case INDETERMINATE, NOT_APPLICABLE -> false;
        };
    }
}
