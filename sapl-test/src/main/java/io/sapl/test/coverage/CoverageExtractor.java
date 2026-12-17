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

import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.BodyCoverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.DocumentCoverage;
import io.sapl.compiler.model.Coverage.PdpCoverage;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionResult;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.document.VoteWithCoverage;
import io.sapl.compiler.model.Coverage.ConditionItem;
import io.sapl.compiler.model.Coverage.ForExpressionItem;
import io.sapl.compiler.model.Coverage.OutcomeItem;
import io.sapl.compiler.model.Coverage.PolicySetOutcomeItem;
import io.sapl.compiler.model.Coverage.SchemaItem;
import io.sapl.compiler.policyset.CompiledPolicySet;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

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

        if (docCoverage instanceof PdpCoverage pdpCoverage) {
            return extractFromContainedDocuments(pdpCoverage.documentCoverages(), policySources);
        }

        return List.of(extractDocumentCoverage(docCoverage, policySources));
    }

    private static List<PolicyCoverageData> extractFromContainedDocuments(List<DocumentCoverage> documents,
            Map<String, String> policySources) {
        val results = new ArrayList<PolicyCoverageData>(documents.size());
        for (val nestedCoverage : documents) {
            results.add(extractDocumentCoverage(nestedCoverage, policySources));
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

    private static PolicyCoverageData extractDocumentCoverage(DocumentCoverage docCoverage,
            Map<String, String> policySources) {
        return switch (docCoverage) {
        case PolicyCoverage pc     -> extractPolicyCoverage(pc, policySources);
        case PolicySetCoverage psc -> extractPolicySetCoverage(psc, policySources);
        case PdpCoverage pdpc      -> throw new IllegalStateException(ERROR_PDP_COVERAGE_CONTAINED.formatted(pdpc));
        };
    }

    private static PolicyCoverageData extractPolicyCoverage(PolicyCoverage policyCoverage,
            Map<String, String> policySources) {
        val voter    = policyCoverage.voter();
        val name     = voter.name();
        val source   = policySources.getOrDefault(name, "");
        val coverage = new PolicyCoverageData(name, source, TYPE_POLICY);

        // Extract condition hits from body coverage
        extractBodyCoverage(policyCoverage.bodyCoverage(), coverage);

        // Record policy outcome
        recordPolicyOutcome(policyCoverage, coverage);

        return coverage;
    }

    private static PolicyCoverageData extractPolicySetCoverage(PolicySetCoverage psCoverage,
            Map<String, String> policySources) {
        val voter    = psCoverage.voter();
        val name     = voter.name();
        val source   = policySources.getOrDefault(name, "");
        val coverage = new PolicyCoverageData(name, source, TYPE_SET);

        extractSchemaHits(psCoverage.schemaHits(), coverage);
        extractForExpressionHit(psCoverage.forExpressionHit(), coverage);

        // Extract and merge nested policies' coverage into this set's coverage
        for (val nestedDoc : psCoverage.policyCoverages()) {
            extractNestedDocumentCoverage(nestedDoc, coverage);
        }

        recordOutcome(CoverageItemKind.POLICY_SET, psCoverage.location(), psCoverage.decision(), coverage);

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
    private static void extractNestedDocumentCoverage(DocumentCoverage nestedDoc, PolicyCoverageData setCoverage) {
        switch (nestedDoc) {
        case PolicyCoverage policyCoverage -> {
            // Extract body coverage (conditions) into parent set
            extractBodyCoverage(policyCoverage.bodyCoverage(), setCoverage);
            // Record nested policy outcome at the position of the policy
            recordPolicyOutcome(policyCoverage, setCoverage);
        }
        case PolicySetCoverage nestedSet   -> {
            // Extract nested set's schemas and for-expression
            extractSchemaHits(nestedSet.schemaHits(), setCoverage);
            extractForExpressionHit(nestedSet.forExpressionHit(), setCoverage);
            // Flatten nested set's policies into parent (don't recurse deeper)
            for (val innerDoc : nestedSet.policyCoverages()) {
                extractNestedDocumentCoverage(innerDoc, setCoverage);
            }
        }
        case PdpCoverage pdpc              ->
            throw new IllegalStateException(ERROR_PDP_COVERAGE_NESTED.formatted(pdpc));
        }
    }

    // A for-expression that was not evaluated, or a set without one, gives no
    // hit.
    private static void extractForExpressionHit(Coverage.ForExpressionHit forExpressionHit,
            PolicyCoverageData coverage) {
        if (forExpressionHit instanceof ForExpressionResult(var match, var location) && location != null) {
            recordHit(CoverageItemKind.FOR_EXPRESSION, location, expressionResult(match), coverage);
        }
    }

    private static void extractBodyCoverage(BodyCoverage bodyCoverage, PolicyCoverageData coverage) {
        if (bodyCoverage == null) {
            return;
        }
        extractSchemaHits(bodyCoverage.schemaHits(), coverage);
        for (val hit : bodyCoverage.hits()) {
            extractExpressionHit(CoverageItemKind.CONDITION, hit, coverage);
        }
    }

    private static void extractSchemaHits(List<ConditionHit> schemaHits, PolicyCoverageData coverage) {
        for (val hit : schemaHits) {
            extractExpressionHit(CoverageItemKind.SCHEMA, hit, coverage);
        }
    }

    private static void extractExpressionHit(CoverageItemKind kind, ConditionHit hit, PolicyCoverageData coverage) {
        val location = hit.location();
        if (location != null) {
            recordHit(kind, location, expressionResult(hit.result()), coverage);
        } else {
            coverage.recordHit(kind, 0, 0, 0, 0, expressionResult(hit.result()));
        }
    }

    // An expression gives true or false. Any other value is an error.
    private static CoverageResult expressionResult(Value value) {
        if (value instanceof BooleanValue(boolean result)) {
            return CoverageResult.of(result);
        }
        return CoverageResult.ERROR;
    }

    private static void recordHit(CoverageItemKind kind, SourceLocation location, CoverageResult result,
            PolicyCoverageData coverage) {
        coverage.recordHit(kind, location.line(), endLine(location), startChar(location), endChar(location), result);
    }

    private static void recordPolicyOutcome(PolicyCoverage policyCoverage, PolicyCoverageData coverage) {
        recordOutcome(CoverageItemKind.POLICY, policyCoverage.location(), policyCoverage.decision(), coverage);
    }

    // The outcome of a document is counted at the position the document starts
    // at, with the vote of the document itself, not the decision of the PDP. A
    // document without a decision was not evaluated to the end and gives no
    // hit.
    private static void recordOutcome(CoverageItemKind kind, @Nullable SourceLocation location,
            @Nullable Decision decision, PolicyCoverageData coverage) {
        if (decision == null) {
            return;
        }
        val line      = location != null ? location.line() : 1;
        val startChar = location != null ? startChar(location) : 0;
        coverage.recordHit(kind, line, line, startChar, startChar, CoverageResult.of(decision));
    }

    /**
     * The coverage of a document before any evaluation: each enforced schema,
     * condition, for-expression and outcome of the document with its branches
     * and without hits. A report then shows what no evaluation reaches as not covered.
     *
     * @param document the compiled document
     * @return the coverage of the document with each of its items
     */
    public static PolicyCoverageData extractCoverageItems(CompiledDocument document) {
        val items    = document.coverageItems();
        val source   = items.isEmpty() ? "" : items.getFirst().location().documentSource();
        val type     = document instanceof CompiledPolicySet ? TYPE_SET : TYPE_POLICY;
        val coverage = new PolicyCoverageData(document.metadata().name(), source, type);
        for (val item : items) {
            val location = item.location();
            switch (item) {
            case SchemaItem ignored           -> registerItem(CoverageItemKind.SCHEMA, item, coverage);
            case ConditionItem ignored        -> registerItem(CoverageItemKind.CONDITION, item, coverage);
            case ForExpressionItem ignored    -> registerItem(CoverageItemKind.FOR_EXPRESSION, item, coverage);
            case PolicySetOutcomeItem ignored -> coverage.registerItem(CoverageItemKind.POLICY_SET, location.line(),
                    location.line(), startChar(location), startChar(location), item.branches());
            case OutcomeItem ignored          -> coverage.registerItem(CoverageItemKind.POLICY, location.line(),
                    location.line(), startChar(location), startChar(location), item.branches());
            }
        }
        return coverage;
    }

    private static void registerItem(CoverageItemKind kind, Coverage.CoverageItem item, PolicyCoverageData coverage) {
        val location = item.location();
        coverage.registerItem(kind, location.line(), endLine(location), startChar(location), endChar(location),
                item.branches());
    }

    // Positions are reported with 1-based lines and 0-based characters.
    private static int endLine(SourceLocation location) {
        return location.endLine() > 0 ? location.endLine() : location.line();
    }

    private static int startChar(SourceLocation location) {
        return location.column() > 0 ? location.column() - 1 : 0;
    }

    private static int endChar(SourceLocation location) {
        return location.endColumn() > 0 ? location.endColumn() - 1 : 0;
    }
}
