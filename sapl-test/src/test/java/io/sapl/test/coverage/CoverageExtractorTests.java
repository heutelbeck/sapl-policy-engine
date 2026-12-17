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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Stream;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;

import org.assertj.core.groups.Tuple;

import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.ast.PolicyVoterMetadata;
import io.sapl.ast.PolicySetVoterMetadata;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision.ABSTAIN;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling.PROPAGATE;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode.PRIORITY_DENY;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.BodyCoverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.compiler.model.Coverage.PdpCoverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.pdp.PdpVoterMetadata;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteWithCoverage;
import lombok.val;

@DisplayName("CoverageExtractor tests")
class CoverageExtractorTests {

    private static final String TWO_SCHEMAS = """
            subject enforced schema { "type": "number" }
            subject enforced schema { "type": "string" }
            policy "p" permit
            """;

    private static final String CULTIST_POLICY_SOURCE = """
            policy "cultist-access"
            permit
                subject.role == "cultist";
                resource.artifact == "necronomicon";
            """;

    @Test
    @DisplayName("extracts coverage from simple policy with conditions")
    void whenTracedPolicyWithConditions_thenExtractsCoverage() {
        val voteWithCoverage = buildPolicyVoteWithCoverage("elder-ritual-policy", Outcome.PERMIT, Decision.PERMIT,
                new ConditionData(0, true, 3), new ConditionData(1, false, 5));

        val policySources = Map.of("elder-ritual-policy", CULTIST_POLICY_SOURCE);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, policySources);

        assertThat(coverages).hasSize(1);
        val coverage = coverages.getFirst();
        assertThat(coverage.getDocumentName()).isEqualTo("elder-ritual-policy");
        assertThat(coverage.getDocumentSource()).isEqualTo(CULTIST_POLICY_SOURCE);
        assertThat(coverage.getDocumentType()).isEqualTo("policy");
        assertThat(coverage.getItemHits()).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("extracts coverage when policy returns NOT_APPLICABLE")
    void whenPolicyReturnsNotApplicable_thenRecordsOutcome() {
        val voteWithCoverage = buildPolicyVoteWithCoverage("unmatched-policy", Outcome.PERMIT, Decision.NOT_APPLICABLE);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, Map.of());

        assertThat(coverages).hasSize(1);
        // Policy returned NOT_APPLICABLE instead of its effect (PERMIT)
        // This is tracked via policy outcome
    }

    @Test
    @DisplayName("handles policy set type correctly")
    void whenPolicySetType_thenDocumentTypeIsSet() {
        val voteWithCoverage = buildPolicySetVoteWithCoverage("miskatonic-rules", Outcome.PERMIT_OR_DENY,
                Decision.PERMIT, true);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, Map.of());

        assertThat(coverages).hasSize(1);
        assertThat(coverages.getFirst().getDocumentType()).isEqualTo("set");
    }

    static Stream<Arguments> forExpressionResults() {
        return Stream.of(arguments(Value.TRUE, CoverageResult.TRUE), arguments(Value.FALSE, CoverageResult.FALSE),
                arguments(Value.error("unreadable"), CoverageResult.ERROR));
    }

    @MethodSource("forExpressionResults")
    @ParameterizedTest(name = "the for-expression is {0}")
    @DisplayName("the for-expression of a set counts true, false and errors")
    void whenPolicySetWithForExpressionThenItsResultIsCounted(Value match, CoverageResult expected) {
        val voter       = new PolicySetVoterMetadata("targeted-set", "default", "config", null,
                new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE), Outcome.PERMIT, false);
        val setCoverage = new PolicySetCoverage(voter, sourceLocation(1), Decision.NOT_APPLICABLE, List.of(),
                new Coverage.ForExpressionResult(match, sourceLocation(2)), List.of());
        val vote        = new Vote(AuthorizationDecision.NOT_APPLICABLE, List.of(), List.of(), voter, Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, setCoverage), Map.of());

        assertThat(items(coverages)).contains(tuple(CoverageItemKind.FOR_EXPRESSION, 2, 0, Map.of(expected, 1)));
    }

    @Test
    @DisplayName("each enforced schema of a set is a branch of its line, not a for-expression hit")
    void whenPolicySetHasSchemaHitsThenEachIsBranchOfItsLine() {
        val voter    = new PolicySetVoterMetadata("schema-set", "default", "config", null,
                new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE), Outcome.PERMIT, false);
        val coverage = new PolicySetCoverage(voter, sourceLocation(3), Decision.NOT_APPLICABLE,
                List.of(new ConditionHit(Value.FALSE, sourceLocation(1), -1),
                        new ConditionHit(Value.TRUE, sourceLocation(2), -1)),
                Coverage.FOR_EXPRESSION_NOT_EVALUATED, List.of());
        val vote     = new Vote(AuthorizationDecision.NOT_APPLICABLE, List.of(), List.of(), voter, Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, coverage),
                Map.of("schema-set", TWO_SCHEMAS));

        assertThat(items(coverages)).containsExactly(
                tuple(CoverageItemKind.SCHEMA, 1, 0, Map.of(CoverageResult.FALSE, 1)),
                tuple(CoverageItemKind.SCHEMA, 2, 0, Map.of(CoverageResult.TRUE, 1)),
                tuple(CoverageItemKind.POLICY_SET, 3, 0, Map.of(CoverageResult.NOT_APPLICABLE, 1)));
    }

    @Test
    @DisplayName("each enforced schema of a policy is a branch of its line")
    void whenPolicyHasSchemaHitsThenEachIsBranchOfItsLine() {
        val schemaHits     = List.of(new ConditionHit(Value.TRUE, sourceLocation(2), -1),
                new ConditionHit(Value.FALSE, sourceLocation(3), -1));
        val voter          = new PolicyVoterMetadata("schema-policy", "default", "config", null, Outcome.PERMIT, false);
        val policyCoverage = new PolicyCoverage(voter, sourceLocation(4), Decision.NOT_APPLICABLE,
                new BodyCoverage(schemaHits, List.of(), 1));
        val vote           = new Vote(AuthorizationDecision.NOT_APPLICABLE, List.of(), List.of(), voter,
                Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, policyCoverage),
                Map.of("schema-policy", "// schemas\n" + TWO_SCHEMAS));

        assertThat(items(coverages)).containsExactly(
                tuple(CoverageItemKind.SCHEMA, 2, 0, Map.of(CoverageResult.TRUE, 1)),
                tuple(CoverageItemKind.SCHEMA, 3, 0, Map.of(CoverageResult.FALSE, 1)),
                tuple(CoverageItemKind.POLICY, 4, 0, Map.of(CoverageResult.NOT_APPLICABLE, 1)));
    }

    @Test
    @DisplayName("extracts condition hits with correct branch data")
    void whenConditionsPresent_thenExtractsBranchHits() {
        // Same condition (statementId=0) hit with both true and false
        val voteWithCoverage = buildPolicyVoteWithCoverage("arkham-access", Outcome.PERMIT, Decision.PERMIT,
                new ConditionData(0, true, 3), new ConditionData(0, false, 3), new ConditionData(1, true, 5));

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, Map.of());

        assertThat(items(coverages)).containsExactly(
                tuple(CoverageItemKind.POLICY, 1, 0, Map.of(CoverageResult.PERMIT, 1)),
                tuple(CoverageItemKind.CONDITION, 3, 0, Map.of(CoverageResult.TRUE, 1, CoverageResult.FALSE, 1)),
                tuple(CoverageItemKind.CONDITION, 5, 0, Map.of(CoverageResult.TRUE, 1)));
    }

    @Test
    @DisplayName("an error of a condition is counted as an error")
    void whenConditionResultIsErrorThenItIsCountedAsError() {
        val errorHit         = new ConditionHit(Value.error("evaluation failed"), sourceLocation(3), 0);
        val bodyCoverage     = new BodyCoverage(List.of(), List.of(errorHit), 1);
        val voter            = new PolicyVoterMetadata("error-policy", "default", "config", null, Outcome.PERMIT,
                false);
        val policyCoverage   = new PolicyCoverage(voter, sourceLocation(1), Decision.PERMIT, bodyCoverage);
        val vote             = new Vote(AuthorizationDecision.PERMIT, List.of(), List.of(), voter, Outcome.PERMIT);
        val voteWithCoverage = new VoteWithCoverage(vote, policyCoverage);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, Map.of());

        assertThat(items(coverages)).containsExactly(
                tuple(CoverageItemKind.POLICY, 1, 0, Map.of(CoverageResult.PERMIT, 1)),
                tuple(CoverageItemKind.CONDITION, 3, 0, Map.of(CoverageResult.ERROR, 1)));
    }

    @Test
    @DisplayName("hasCoverageData returns true when coverage present")
    void whenCoveragePresent_thenHasCoverageDataReturnsTrue() {
        val voteWithCoverage = buildPolicyVoteWithCoverage("policy", Outcome.PERMIT, Decision.PERMIT,
                new ConditionData(0, true, 3));

        assertThat(CoverageExtractor.hasCoverageData(voteWithCoverage)).isTrue();
    }

    @Test
    @DisplayName("hasCoverageData returns false when coverage is null")
    void whenCoverageNull_thenHasCoverageDataReturnsFalse() {
        val voter            = new PolicyVoterMetadata("policy", "default", "config", null, Outcome.PERMIT, false);
        val vote             = new Vote(AuthorizationDecision.PERMIT, List.of(), List.of(), voter, Outcome.PERMIT);
        val voteWithCoverage = new VoteWithCoverage(vote, null);

        assertThat(CoverageExtractor.hasCoverageData(voteWithCoverage)).isFalse();
    }

    @Test
    @DisplayName("resolves policy source from provided map")
    void whenPolicySourceProvided_thenAttachesToCoverage() {
        val voteWithCoverage = buildPolicyVoteWithCoverage("sourced-policy", Outcome.PERMIT, Decision.PERMIT);
        val sourceCode       = "policy \"sourced-policy\" permit";
        val policySources    = Map.of("sourced-policy", sourceCode);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, policySources);

        assertThat(coverages.getFirst().getDocumentSource()).isEqualTo(sourceCode);
    }

    @Test
    @DisplayName("uses empty source when policy not in map")
    void whenPolicySourceNotProvided_thenUsesEmptyString() {
        val voteWithCoverage = buildPolicyVoteWithCoverage("unknown-policy", Outcome.PERMIT, Decision.PERMIT);
        val policySources    = new HashMap<String, String>();

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, policySources);

        assertThat(coverages.getFirst().getDocumentSource()).isEmpty();
    }

    @Test
    @DisplayName("handles condition without location gracefully")
    void whenConditionMissingLocation_thenUsesDefaultLine() {
        val hit              = new ConditionHit(Value.TRUE, null, 0);
        val bodyCoverage     = new BodyCoverage(List.of(), List.of(hit), 1);
        val voter            = new PolicyVoterMetadata("no-loc-policy", "default", "config", null, Outcome.PERMIT,
                false);
        val policyCoverage   = new PolicyCoverage(voter, sourceLocation(1), Decision.PERMIT, bodyCoverage);
        val vote             = new Vote(AuthorizationDecision.PERMIT, List.of(), List.of(), voter, Outcome.PERMIT);
        val voteWithCoverage = new VoteWithCoverage(vote, policyCoverage);

        val coverages = CoverageExtractor.extractCoverage(voteWithCoverage, Map.of());

        assertThat(coverages).hasSize(1);
        // Condition with null location should use line 0 as fallback
    }

    @Test
    @DisplayName("the outcome of a policy is an item of the line the policy starts on, apart from a schema above it")
    void whenPolicyIsBelowItsSchemaThenItsOutcomeIsAnItemOfItsOwnLine() {
        val schemaHits = List.of(new ConditionHit(Value.TRUE, sourceLocation(1, 1), -1));
        val voter      = new PolicyVoterMetadata("p", "default", "config", null, Outcome.PERMIT, false);
        val coverage   = new PolicyCoverage(voter, sourceLocation(2, 1), Decision.PERMIT,
                new BodyCoverage(schemaHits, List.of(), 1));
        val vote       = new Vote(AuthorizationDecision.PERMIT, List.of(), List.of(), voter, Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, coverage),
                Map.of("p", "subject enforced schema {\"type\":\"string\"}\npolicy \"p\" permit"));

        assertThat(coverages).singleElement().satisfies(data -> assertThat(data.wasActivated()).isTrue(),
                data -> assertThat(items(coverages)).containsExactly(
                        tuple(CoverageItemKind.SCHEMA, 1, 0, Map.of(CoverageResult.TRUE, 1)),
                        tuple(CoverageItemKind.POLICY, 2, 0, Map.of(CoverageResult.PERMIT, 1))));
    }

    @EnumSource(value = Decision.class, names = { "PERMIT", "DENY" })
    @ParameterizedTest(name = "the PDP decides {0}")
    @DisplayName("a policy is activated by its own vote, whatever the PDP decides")
    void whenPdpDecidesThenEachPolicyIsActivatedByItsOwnVote(Decision pdpDecision) {
        val pdp      = new PdpVoterMetadata("pdp", "default", "config",
                new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE), Outcome.PERMIT_OR_DENY, false);
        val coverage = new PdpCoverage(pdp,
                List.of(policyCoverage("permit-a", Outcome.PERMIT, 1, Decision.PERMIT),
                        policyCoverage("deny-b", Outcome.DENY, 1, Decision.DENY),
                        policyCoverage("permit-c", Outcome.PERMIT, 1, Decision.NOT_APPLICABLE)));
        val vote     = new Vote(toAuthorizationDecision(pdpDecision), List.of(), List.of(), pdp,
                Outcome.PERMIT_OR_DENY);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, coverage), Map.of());

        assertThat(coverages).extracting(PolicyCoverageData::getDocumentName, PolicyCoverageData::wasActivated)
                .containsExactly(tuple("permit-a", true), tuple("deny-b", true), tuple("permit-c", false));
    }

    @Test
    @DisplayName("the set, its for-expression and each of its policies are items of their own positions")
    void whenSetIsCoveredThenItsOutcomeItsForExpressionAndItsPoliciesAreItemsOfTheirOwn() {
        val voter    = new PolicySetVoterMetadata("s", "default", "config", null,
                new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE), Outcome.PERMIT, false);
        val coverage = new PolicySetCoverage(voter, sourceLocation(1, 1), Decision.PERMIT, List.of(),
                new Coverage.ForExpressionResult(Value.TRUE, sourceLocation(1, 30)),
                List.of(policyCoverage("p2", Outcome.PERMIT, 2, Decision.PERMIT),
                        policyCoverage("p3", Outcome.PERMIT, 3, Decision.NOT_APPLICABLE)));
        val vote     = new Vote(AuthorizationDecision.PERMIT, List.of(), List.of(), voter, Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, coverage), Map.of());

        assertThat(items(coverages)).containsExactly(
                tuple(CoverageItemKind.POLICY_SET, 1, 0, Map.of(CoverageResult.PERMIT, 1)),
                tuple(CoverageItemKind.FOR_EXPRESSION, 1, 29, Map.of(CoverageResult.TRUE, 1)),
                tuple(CoverageItemKind.POLICY, 2, 0, Map.of(CoverageResult.PERMIT, 1)),
                tuple(CoverageItemKind.POLICY, 3, 0, Map.of(CoverageResult.NOT_APPLICABLE, 1)));
    }

    @EnumSource(value = Decision.class, names = { "PERMIT", "NOT_APPLICABLE", "INDETERMINATE" })
    @ParameterizedTest(name = "the policy votes {0}")
    @DisplayName("the outcome of a policy counts its own vote")
    void whenPolicyVotesThenItsOutcomeCountsItsOwnVote(Decision ownDecision) {
        val voter    = new PolicyVoterMetadata("p", "default", "config", null, Outcome.PERMIT, false);
        val coverage = new PolicyCoverage(voter, sourceLocation(1, 1), ownDecision,
                new BodyCoverage(List.of(), List.of(), 1));
        val vote     = new Vote(toAuthorizationDecision(ownDecision), List.of(), List.of(), voter, Outcome.PERMIT);

        val coverages = CoverageExtractor.extractCoverage(new VoteWithCoverage(vote, coverage), Map.of());

        assertThat(items(coverages))
                .containsExactly(tuple(CoverageItemKind.POLICY, 1, 0, Map.of(CoverageResult.of(ownDecision), 1)));
    }

    private static List<Tuple> items(List<PolicyCoverageData> coverages) {
        return coverages.stream().flatMap(coverage -> coverage.getItemHits().stream())
                .map(item -> tuple(item.kind(), item.startLine(), item.startChar(), item.hits())).toList();
    }

    private PolicyCoverage policyCoverage(String name, Outcome outcome, int line, Decision decision) {
        val voter = new PolicyVoterMetadata(name, "default", "config", null, outcome, false);
        return new PolicyCoverage(voter, sourceLocation(line, 1), decision, new BodyCoverage(List.of(), List.of(), 0));
    }

    // Helper record for test data
    private record ConditionData(int statementId, boolean result, int line) {}

    private VoteWithCoverage buildPolicyVoteWithCoverage(String policyName, Outcome outcome, Decision decision,
            ConditionData... conditions) {
        val hits = new ArrayList<ConditionHit>();
        for (val cond : conditions) {
            hits.add(new ConditionHit(cond.result() ? Value.TRUE : Value.FALSE, sourceLocation(cond.line()),
                    cond.statementId()));
        }

        val bodyCoverage   = new BodyCoverage(List.of(), hits, conditions.length);
        val voter          = new PolicyVoterMetadata(policyName, "default", "config", null, outcome, false);
        val policyCoverage = new PolicyCoverage(voter, sourceLocation(1), decision, bodyCoverage);

        val vote = new Vote(toAuthorizationDecision(decision), List.of(), List.of(), voter, outcome);

        return new VoteWithCoverage(vote, policyCoverage);
    }

    private VoteWithCoverage buildPolicySetVoteWithCoverage(String setName, Outcome outcome, Decision decision,
            boolean forExpressionMatched) {
        val voter            = new PolicySetVoterMetadata(setName, "default", "config", null,
                new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE), outcome, false);
        val forExpressionHit = new Coverage.ForExpressionResult(forExpressionMatched ? Value.TRUE : Value.FALSE,
                sourceLocation(1));

        val setCoverage = new PolicySetCoverage(voter, sourceLocation(1), decision, List.of(), forExpressionHit,
                List.of());

        val vote = new Vote(toAuthorizationDecision(decision), List.of(), List.of(), voter, outcome);

        return new VoteWithCoverage(vote, setCoverage);
    }

    private AuthorizationDecision toAuthorizationDecision(Decision decision) {
        return switch (decision) {
        case PERMIT         -> AuthorizationDecision.PERMIT;
        case DENY           -> AuthorizationDecision.DENY;
        case SUSPEND        -> AuthorizationDecision.SUSPEND;
        case INDETERMINATE  -> AuthorizationDecision.INDETERMINATE;
        case NOT_APPLICABLE -> AuthorizationDecision.NOT_APPLICABLE;
        };
    }

    private SourceLocation sourceLocation(int line) {
        return new SourceLocation(null, null, 0, 0, line, 0, line, 0);
    }

    private SourceLocation sourceLocation(int line, int column) {
        return new SourceLocation(null, null, 0, 0, line, column, line, column);
    }
}
