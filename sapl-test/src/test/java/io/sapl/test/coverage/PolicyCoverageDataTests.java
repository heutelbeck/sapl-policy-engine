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

import static io.sapl.api.coverage.CoverageItemKind.CONDITION;
import static io.sapl.api.coverage.CoverageItemKind.POLICY;
import static io.sapl.api.coverage.CoverageItemKind.POLICY_SET;
import static io.sapl.api.coverage.CoverageItemKind.SCHEMA;
import static io.sapl.api.coverage.CoverageResult.DENY;
import static io.sapl.api.coverage.CoverageResult.ERROR;
import static io.sapl.api.coverage.CoverageResult.FALSE;
import static io.sapl.api.coverage.CoverageResult.INDETERMINATE;
import static io.sapl.api.coverage.CoverageResult.NOT_APPLICABLE;
import static io.sapl.api.coverage.CoverageResult.PERMIT;
import static io.sapl.api.coverage.CoverageResult.TRUE;
import static io.sapl.api.coverage.LineCoverageStatus.FULLY_COVERED;
import static io.sapl.api.coverage.LineCoverageStatus.IRRELEVANT;
import static io.sapl.api.coverage.LineCoverageStatus.NOT_COVERED;
import static io.sapl.api.coverage.LineCoverageStatus.PARTIALLY_COVERED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.coverage.CoverageItemHits;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.LineCoverageInfo;
import io.sapl.api.coverage.PolicyCoverageData;
import lombok.val;

@DisplayName("Coverage data of a document")
class PolicyCoverageDataTests {

    private static final String CULTIST_POLICY = """
            policy "cultist-access"
            permit
                subject.role == "cultist";
                resource.artifact == "necronomicon";
            """;

    private static final Set<CoverageResult> TRUE_AND_FALSE = Set.of(TRUE, FALSE);

    private static PolicyCoverageData cultistPolicy() {
        val coverage = new PolicyCoverageData("cultist-access", CULTIST_POLICY, "policy");
        coverage.registerItem(POLICY, 1, 1, 0, 0, Set.of(PERMIT, NOT_APPLICABLE));
        coverage.registerItem(CONDITION, 3, 3, 4, 29, TRUE_AND_FALSE);
        coverage.registerItem(CONDITION, 4, 4, 4, 39, TRUE_AND_FALSE);
        return coverage;
    }

    @Nested
    @DisplayName("Document")
    class Document {

        @Test
        @DisplayName("new coverage data carries the document and no items")
        void whenCreatedThenHasDocumentAndNoItems() {
            val coverage = new PolicyCoverageData("elder-policy", CULTIST_POLICY, "policy");

            assertThat(coverage).satisfies(c -> assertThat(c.getDocumentName()).isEqualTo("elder-policy"),
                    c -> assertThat(c.getDocumentSource()).isEqualTo(CULTIST_POLICY),
                    c -> assertThat(c.getDocumentType()).isEqualTo("policy"), c -> assertThat(c.getFilePath()).isNull(),
                    c -> assertThat(c.getItemHits()).isEmpty());
        }

        @Test
        @DisplayName("the file path can be set")
        void whenSetFilePathThenFilePathIsStored() {
            val coverage = new PolicyCoverageData("arkham-access", "", "policy");

            coverage.setFilePath("policies/arkham/access-control.sapl");

            assertThat(coverage.getFilePath()).isEqualTo("policies/arkham/access-control.sapl");
        }

        static Stream<Arguments> lineCountCases() {
            return Stream.of(arguments("source", CULTIST_POLICY, 4), arguments("empty source", "", 0),
                    arguments("no source", null, 0));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("lineCountCases")
        @DisplayName("the line count is the number of lines of the source")
        void whenSourceGivenThenLineCountKnown(String description, String source, int lineCount) {
            assertThat(new PolicyCoverageData("test", source, "policy").getLineCount()).isEqualTo(lineCount);
        }
    }

    @Nested
    @DisplayName("Covering items")
    class CoveringItems {

        @Test
        @DisplayName("a registered item counts as not covered until a hit at its position")
        void whenItemIsRegisteredThenItCountsAsNotCoveredUntilHit() {
            val coverage = cultistPolicy();
            val before   = branchCoverageRatio(coverage);
            coverage.recordHit(CONDITION, 3, 3, 4, 29, TRUE);

            assertThat(List.of(before, branchCoverageRatio(coverage))).containsExactly(0.0, 100.0 / 6);
        }

        @Test
        @DisplayName("errors are counted but cover nothing")
        void whenConditionOnlyFailsThenItIsCountedButNotCovered() {
            val coverage = cultistPolicy();
            coverage.recordHit(CONDITION, 3, 3, 4, 29, ERROR);
            coverage.recordHit(POLICY, 1, 1, 0, 0, INDETERMINATE);

            assertThat(coverage).satisfies(c -> assertThat(branchCoverageRatio(c)).isZero(),
                    c -> assertThat(c.getItemHits()).noneMatch(CoverageItemHits::isFullyCovered),
                    c -> assertThat(c.getLineCoverage().get(2).status()).isEqualTo(NOT_COVERED),
                    c -> assertThat(c.getLineCoverage().get(2).getSummary())
                            .isEqualTo("Condition, 0 of 2 branches: true 0, false 0, error 1"));
        }

        @Test
        @DisplayName("items on one line with different character positions are counted separately")
        void whenTwoConditionsOnSameLineThenCountedSeparately() {
            val coverage = new PolicyCoverageData("test", "", "policy");
            coverage.recordHit(CONDITION, 5, 5, 0, 20, TRUE);
            coverage.recordHit(CONDITION, 5, 5, 25, 50, FALSE);

            assertThat(coverage.getItemHits()).extracting(CoverageItemHits::startChar).containsExactly(0, 25);
        }

        @Test
        @DisplayName("the coverage does not depend on whether items share a line")
        void whenSameItemsDifferentLayoutThenSameCoverage() {
            val separateLines = new PolicyCoverageData("test", "", "policy");
            separateLines.registerItem(CONDITION, 5, 5, 0, 20, TRUE_AND_FALSE);
            separateLines.registerItem(CONDITION, 6, 6, 0, 30, TRUE_AND_FALSE);
            separateLines.recordHit(CONDITION, 5, 5, 0, 20, TRUE);
            val sameLine = new PolicyCoverageData("test", "", "policy");
            sameLine.registerItem(CONDITION, 5, 5, 0, 20, TRUE_AND_FALSE);
            sameLine.registerItem(CONDITION, 5, 5, 25, 50, TRUE_AND_FALSE);
            sameLine.recordHit(CONDITION, 5, 5, 0, 20, TRUE);

            assertThat(List.of(sameLine.getItemHits().size(), branchCoverageRatio(sameLine)))
                    .isEqualTo(List.of(separateLines.getItemHits().size(), branchCoverageRatio(separateLines)));
        }

        @Test
        @DisplayName("items are returned in the order they are written")
        void whenItemsRecordedOutOfOrderThenReturnedInWrittenOrder() {
            val coverage = new PolicyCoverageData("test", "", "policy");
            coverage.recordHit(CONDITION, 4, 4, 4, 30, TRUE);
            coverage.recordHit(POLICY, 2, 2, 0, 0, PERMIT);
            coverage.recordHit(SCHEMA, 1, 1, 0, 40, TRUE);

            assertThat(coverage.getItemHits()).extracting(CoverageItemHits::kind).containsExactly(SCHEMA, POLICY,
                    CONDITION);
        }
    }

    @Nested
    @DisplayName("Hit documents")
    class HitDocuments {

        static Stream<Arguments> policyCases() {
            return Stream.of(arguments("never reached", List.of(), false),
                    arguments("only not applicable", List.of(NOT_APPLICABLE), false),
                    arguments("only failed", List.of(INDETERMINATE), false),
                    arguments("returned its effect", List.of(NOT_APPLICABLE, PERMIT), true));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("policyCases")
        @DisplayName("a policy is hit when it returned its effect")
        void whenPolicyGaveResultsThenHitKnown(String description, List<CoverageResult> results, boolean hit) {
            val coverage = cultistPolicy();
            results.forEach(result -> coverage.recordHit(POLICY, 1, 1, 0, 0, result));

            assertThat(coverage.wasActivated()).isEqualTo(hit);
        }

        @Test
        @DisplayName("a policy set is hit by its own outcome, not by the outcomes of its policies")
        void whenOnlyAPolicyOfTheSetReturnedItsEffectThenTheSetIsNotHit() {
            val coverage = new PolicyCoverageData("guarded", "", "set");
            coverage.recordHit(POLICY_SET, 1, 1, 0, 0, NOT_APPLICABLE);
            coverage.recordHit(POLICY, 3, 3, 0, 0, PERMIT);

            assertThat(coverage.wasActivated()).isFalse();
        }
    }

    @Nested
    @DisplayName("Merging")
    class Merging {

        @Test
        @DisplayName("merging coverage of the same document sums the hits of each item")
        void whenMergeSameDocumentThenHitsSummed() {
            val first  = cultistPolicy();
            val second = cultistPolicy();
            first.recordHit(CONDITION, 3, 3, 4, 29, TRUE);
            second.recordHit(CONDITION, 3, 3, 4, 29, TRUE);
            second.recordHit(CONDITION, 3, 3, 4, 29, FALSE);
            second.setFilePath("policies/cultist.sapl");

            first.merge(second);

            assertThat(first).satisfies(c -> assertThat(c.getItemHits()).hasSize(3),
                    c -> assertThat(c.getItemHits().get(1).hitCount(TRUE)).isEqualTo(2),
                    c -> assertThat(c.getItemHits().get(1).hitCount(FALSE)).isOne(),
                    c -> assertThat(c.getFilePath()).isEqualTo("policies/cultist.sapl"));
        }

        @Test
        @DisplayName("coverage of different documents cannot be merged")
        void whenMergeDifferentDocumentsThenThrows() {
            val first  = new PolicyCoverageData("first", "", "policy");
            val second = new PolicyCoverageData("second", "", "policy");

            assertThatThrownBy(() -> first.merge(second)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("Lines")
    class Lines {

        @Test
        @DisplayName("a line sums the branches of all items on it and lists each item")
        void whenTwoConditionsOnSameLineThenLineSumsThem() {
            val coverage = new PolicyCoverageData("test", "line1\nline2\nline3\nline4\nline5", "policy");
            coverage.registerItem(CONDITION, 5, 5, 0, 10, TRUE_AND_FALSE);
            coverage.registerItem(CONDITION, 5, 5, 15, 25, TRUE_AND_FALSE);
            coverage.recordHit(CONDITION, 5, 5, 0, 10, TRUE);
            coverage.recordHit(CONDITION, 5, 5, 15, 25, TRUE);
            coverage.recordHit(CONDITION, 5, 5, 15, 25, FALSE);

            assertThat(coverage.getLineCoverage().get(4)).satisfies(
                    info -> assertThat(info.coveredBranches()).isEqualTo(3),
                    info -> assertThat(info.totalBranches()).isEqualTo(4),
                    info -> assertThat(info.status()).isEqualTo(PARTIALLY_COVERED),
                    info -> assertThat(info.getSummary()).isEqualTo(
                            "Condition, 1 of 2 branches: true 1, false 0\nCondition, 2 of 2 branches: true 1, false 1"));
        }

        @Test
        @DisplayName("a policy set that returned only one of its effects is partially covered")
        void whenSetReturnedOneOfTwoEffectsThenItsLineIsPartiallyCovered() {
            val coverage = new PolicyCoverageData("guarded", "set \"guarded\"", "set");
            coverage.registerItem(POLICY_SET, 1, 1, 0, 0, Set.of(PERMIT, DENY));
            coverage.recordHit(POLICY_SET, 1, 1, 0, 0, PERMIT);

            assertThat(coverage.getLineCoverage()).singleElement().satisfies(
                    info -> assertThat(info.status()).isEqualTo(PARTIALLY_COVERED),
                    info -> assertThat(info.getSummary()).isEqualTo("Policy set, 1 of 2 branches: PERMIT 1, DENY 0"));
        }

        @Test
        @DisplayName("lines without items are irrelevant, also above the document")
        void whenSetIsBelowAnImportThenOnlyTheLinesOfItsItemsAreMarked() {
            val source   = "import standard.length\n\nset \"guarded\"\nfirst or abstain errors propagate\npolicy \"reads\" permit";
            val coverage = new PolicyCoverageData("guarded", source, "set");
            coverage.registerItem(POLICY_SET, 3, 3, 0, 0, Set.of(PERMIT));
            coverage.registerItem(POLICY, 5, 5, 0, 0, Set.of(PERMIT));
            coverage.recordHit(POLICY_SET, 3, 3, 0, 0, PERMIT);
            coverage.recordHit(POLICY, 5, 5, 0, 0, PERMIT);

            assertThat(coverage.getLineCoverage()).extracting(LineCoverageInfo::status).containsExactly(IRRELEVANT,
                    IRRELEVANT, FULLY_COVERED, IRRELEVANT, FULLY_COVERED);
        }

        @Test
        @DisplayName("the branch lines are only the lines with items, without the source")
        void whenNoSourceThenBranchLinesStillKnown() {
            val coverage = new PolicyCoverageData("test", null, "policy");
            coverage.recordHit(CONDITION, 7, 8, 4, 10, TRUE);

            assertThat(coverage).satisfies(c -> assertThat(c.getLineCoverage()).isEmpty(),
                    c -> assertThat(c.getLinesWithCoverageItems()).extracting(LineCoverageInfo::line).containsExactly(7,
                            8));
        }
    }

    private static double branchCoverageRatio(PolicyCoverageData coverage) {
        return CoverageMetric.BRANCH_COVERAGE_RATIO.ratioOf(List.of(coverage));
    }
}
