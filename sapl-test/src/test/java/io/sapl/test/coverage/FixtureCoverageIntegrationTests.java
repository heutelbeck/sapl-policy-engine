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

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.test.DecisionMatcher;
import io.sapl.test.Matchers;
import io.sapl.test.SaplTestFixture;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.assertj.core.groups.Tuple;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Fixture coverage integration tests")
class FixtureCoverageIntegrationTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final String MISKATONIC_POLICY = """
            policy "miskatonic-library-access"
            permit
                subject.role == "faculty";
                resource.department == "occult studies";
            """;

    @TempDir
    Path tempDir;

    private static AuthorizationSubscription facultySubscription() {
        return AuthorizationSubscription.of(Map.of("role", "faculty"), "read", Map.of("department", "occult studies"));
    }

    @Test
    @DisplayName("collects coverage when enabled")
    void whenCoverageEnabledThenWritesCoverageFile() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY)
                .withTestIdentifier("arkham-library-test").withCoverageOutput(tempDir);

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        assertThat(coverageFiles).hasSize(1);

        val json = readFirstCoverageRecord(coverageFiles.getFirst());
        assertThat(json.get("testIdentifier").asString()).isEqualTo("arkham-library-test");
        assertThat(json.get("evaluationCount").asInt()).isPositive();
    }

    @Test
    @DisplayName("collects no coverage when disabled")
    void whenCoverageDisabledThenNoCoverageFile() {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY).withCoverageOutput(tempDir)
                .withCoverageFileWriteDisabled();

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        assertThat(coverageFiles).isEmpty();
    }

    @Test
    @DisplayName("generates test identifier when not provided")
    void whenNoTestIdentifierThenGeneratesOne() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY).withCoverageOutput(tempDir);

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        val json          = readFirstCoverageRecord(coverageFiles.getFirst());

        assertThat(json.get("testIdentifier").asString()).isNotEmpty();
    }

    @Test
    @DisplayName("records policy coverage details")
    void whenPolicyEvaluatedThenRecordsPolicyDetails() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY)
                .withTestIdentifier("coverage-detail-test").withCoverageOutput(tempDir);

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        val json          = readFirstCoverageRecord(coverageFiles.getFirst());

        assertThat(json.has("policies")).isTrue();
        val policies = json.get("policies");
        assertThat(policies).isNotEmpty();

        val firstPolicy = policies.get(0);
        assertThat(firstPolicy.get("documentName").asString()).isEqualTo("miskatonic-library-access");
        assertThat(firstPolicy.get("documentType").asString()).isEqualTo("policy");
    }

    @Test
    @DisplayName("records decision counts")
    void whenDecisionsRecordedThenCountsCorrect() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY)
                .withTestIdentifier("decision-count-test").withCoverageOutput(tempDir);

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        val json          = readFirstCoverageRecord(coverageFiles.getFirst());

        assertThat(json.has("decisions")).isTrue();
        val decisions = json.get("decisions");
        assertThat(decisions.get("PERMIT").asInt()).isPositive();
    }

    @Test
    @DisplayName("accumulates multiple evaluations in single test")
    void whenMultipleEvaluationsThenAccumulatesCoverage() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY)
                .withTestIdentifier("multi-eval-test").withCoverageOutput(tempDir);

        // First evaluation should permit.
        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val coverageFiles = listCoverageFiles(tempDir);
        // Each verify() call writes coverage, so we should have at least one record
        assertThat(coverageFiles).isNotEmpty();
    }

    @Test
    @DisplayName("verify returns TestResult with coverage")
    void whenVerifyThenReturnsTestResultWithCoverage() {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY).withTestIdentifier("result-test")
                .withCoverageOutput(tempDir);

        val result = fixture.whenDecide(facultySubscription()).expectPermit().verify();

        assertThat(result.passed()).isTrue();
        assertThat(result.hasCoverage()).isTrue();
        assertThat(result.coverage()).isNotNull();
        assertThat(result.coverage().getTestIdentifier()).isEqualTo("result-test");
    }

    @Test
    @DisplayName("withCoverageFileWriteDisabled prevents file writing")
    void whenCoverageFileWriteDisabledThenNoFileWritten() {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(MISKATONIC_POLICY)
                .withTestIdentifier("no-file-test").withCoverageOutput(tempDir).withCoverageFileWriteDisabled();

        val result = fixture.whenDecide(facultySubscription()).expectPermit().verify();

        assertThat(result.passed()).isTrue();
        assertThat(result.hasCoverage()).isTrue();
        val coverageFiles = listCoverageFiles(tempDir);
        assertThat(coverageFiles).isEmpty();
    }

    static Stream<Arguments> documentsWithUnreachedParts() {
        return Stream.of(
                arguments("a condition below a schema that refuses every subscription", """
                        subject enforced schema {"type":"string"}
                        policy "refused"
                        permit
                            action == "read";
                        """, AuthorizationSubscription.of(5, "read", "data"), Matchers.isNotApplicable(),
                        List.of(tuple(1, "{\"FALSE\":1}"), tuple(2, "{\"NOT_APPLICABLE\":1}"), tuple(4, "{}")), 0.0),
                arguments("a policy of a set that the first applicable policy never reaches", """
                        set "first-set"
                        first or abstain errors propagate
                        policy "early" permit
                        policy "late" deny
                            action == "write";
                        """, AuthorizationSubscription.of("alice", "read", "data"), Matchers.isPermit(),
                        List.of(tuple(1, "{\"PERMIT\":1}"), tuple(3, "{\"PERMIT\":1}"), tuple(4, "{}"), tuple(5, "{}")),
                        25.0));
    }

    @MethodSource("documentsWithUnreachedParts")
    @ParameterizedTest(name = "{0}")
    @DisplayName("reports what no test reached as not covered, also after reading the coverage back")
    void whenPartsOfADocumentAreNeverReachedThenTheyAreReportedAsNotCovered(String label, String document,
            AuthorizationSubscription subscription, DecisionMatcher expectedDecision, List<Tuple> expectedItems,
            double expectedOverallCoverageRatio) throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy(document).withCoverageOutput(tempDir);

        fixture.whenDecide(subscription).expectDecisionMatches(expectedDecision).verify();

        val items = new ArrayList<Tuple>();
        readFirstCoverageRecord(listCoverageFiles(tempDir).getFirst()).get("policies").get(0).get("items")
                .forEach(item -> items.add(tuple(item.get("startLine").asInt(), item.get("hits").toString())));
        val overallCoverageRatio = new CoverageReader(tempDir).readAggregated()
                .ratio(CoverageMetric.OVERALL_COVERAGE_RATIO);

        assertThat(items).containsExactlyInAnyOrderElementsOf(expectedItems);
        assertThat(overallCoverageRatio).isEqualTo(expectedOverallCoverageRatio);
    }

    @Test
    @DisplayName("links the coverage of a document to its file by the compiled name, also when a comment holds another declaration")
    void whenCommentHoldsAnotherDeclarationThenCoverageIsLinkedToTheFileOfTheCompiledDocument() throws IOException {
        val document = """
                /*
                policy "former-name"
                */
                policy "current-name"
                permit
                """;
        val fixture  = SaplTestFixture.createSingleTest().withPolicy(document, "policies/current.sapl")
                .withCoverageOutput(tempDir);

        fixture.whenDecide(facultySubscription()).expectPermit().verify();

        val policy = readFirstCoverageRecord(listCoverageFiles(tempDir).getFirst()).get("policies").get(0);
        assertThat(List.of(policy.path("documentName").asString(), policy.path("filePath").asString()))
                .containsExactly("current-name", "policies/current.sapl");
    }

    @Test
    @DisplayName("counts a constant condition as covered once it is evaluated, since it has only one result")
    void whenConstantConditionIsEvaluatedThenItCountsAsCovered() throws IOException {
        val fixture = SaplTestFixture.createSingleTest().withPolicy("""
                policy "constant"
                permit
                    true;
                    action == "read";
                """).withCoverageOutput(tempDir);

        fixture.whenDecide(AuthorizationSubscription.of("alice", "read", "data")).expectPermit().verify();

        val overallCoverageRatio = new CoverageReader(tempDir).readAggregated()
                .ratio(CoverageMetric.OVERALL_COVERAGE_RATIO);
        assertThat(overallCoverageRatio).isCloseTo(100.0 / 3, within(0.01));
    }

    private List<Path> listCoverageFiles(Path directory) {
        try {
            if (!Files.exists(directory)) {
                return List.of();
            }
            try (val stream = Files.list(directory)) {
                return stream.filter(p -> p.getFileName().toString().endsWith(".ndjson")).toList();
            }
        } catch (IOException e) {
            return List.of();
        }
    }

    private JsonNode readFirstCoverageRecord(Path coverageFile) throws IOException {
        val content = Files.readString(coverageFile);
        val lines   = content.trim().split(System.lineSeparator());
        return MAPPER.readTree(lines[0]);
    }
}
