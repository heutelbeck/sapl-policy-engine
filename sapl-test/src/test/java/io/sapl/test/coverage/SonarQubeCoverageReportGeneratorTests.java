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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lombok.val;

@DisplayName("SonarQube coverage report generator tests")
class SonarQubeCoverageReportGeneratorTests {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("generates empty coverage when no coverage file exists")
    void whenNoCoverageFile_thenGeneratesEmptyCoverage() throws IOException {
        val generator = new SonarQubeCoverageReportGenerator(tempDir);

        val xml = generator.generate();

        assertThat(xml).contains("<coverage version=\"1\"").doesNotContain("<file");
    }

    @Test
    @DisplayName("generates coverage XML from NDJSON data")
    void whenCoverageDataExists_thenGeneratesXml() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"elder-access","documentType":"policy","filePath":"policies/elder.sapl","items":[{"kind":"CONDITION","startLine":5,"endLine":5,"branches":["TRUE","FALSE"],"hits":{"TRUE":1,"FALSE":1}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("<coverage version=\"1\"").contains("<file path=\"policies/elder.sapl\"")
                .contains("lineNumber=\"5\"").contains("branchesToCover=\"2\"").contains("coveredBranches=\"2\"");
    }

    @Test
    @DisplayName("aggregates coverage from multiple test records")
    void whenMultipleTestRecords_thenAggregatesCoverage() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"ritual-policy","documentType":"policy","filePath":"policies/ritual.sapl","items":[{"kind":"CONDITION","startLine":3,"endLine":3,"branches":["TRUE","FALSE"],"hits":{"TRUE":1}}]}]}
                        {"testIdentifier":"test-2","policies":[{"documentName":"ritual-policy","documentType":"policy","filePath":"policies/ritual.sapl","items":[{"kind":"CONDITION","startLine":3,"endLine":3,"branches":["TRUE","FALSE"],"hits":{"FALSE":1}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("coveredBranches=\"2\"");
    }

    @Test
    @DisplayName("skips policies without file path")
    void whenPolicyHasNoFilePath_thenSkipsIt() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"no-path-policy","documentType":"policy","forExpressionTrueHits":1,"forExpressionFalseHits":0}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).doesNotContain("<file").doesNotContain("no-path-policy");
    }

    @Test
    @DisplayName("handles multiple policies in single record")
    void whenMultiplePoliciesInRecord_thenGeneratesAllFiles() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"cthulhu-access","documentType":"policy","filePath":"policies/cthulhu.sapl","forExpressionTrueHits":1,"forExpressionFalseHits":0},{"documentName":"dagon-access","documentType":"policy","filePath":"policies/dagon.sapl","forExpressionTrueHits":1,"forExpressionFalseHits":0}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("policies/cthulhu.sapl").contains("policies/dagon.sapl");
    }

    @Test
    @DisplayName("writes coverage XML to file")
    void whenGenerateToFile_thenWritesXmlFile() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","forExpressionTrueHits":1,"forExpressionFalseHits":0}]}
                        """);

        val outputPath = tempDir.resolve("output").resolve("coverage.xml");
        val generator  = new SonarQubeCoverageReportGenerator(tempDir);
        generator.generateToFile(outputPath);

        assertThat(outputPath).exists();
        assertThat(Files.readString(outputPath)).contains("<coverage version=\"1\"");
    }

    @Test
    @DisplayName("reports the for-expression of a set only on its own line, not on the first line of the file")
    void whenSetHasItsForExpressionBelowAnImportThenOnlyTheLinesOfItsBranchesAreReported() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"guarded > writes","policies":[{"documentName":"guarded","documentType":"set","filePath":"sonarline/s.sapl","items":[{"kind":"POLICY_SET","startLine":3,"endLine":3,"startChar":0,"endChar":0,"branches":["PERMIT","NOT_APPLICABLE"],"hits":{"NOT_APPLICABLE":1}},{"kind":"FOR_EXPRESSION","startLine":5,"endLine":5,"startChar":4,"endChar":20,"branches":["TRUE","FALSE"],"hits":{"FALSE":1}}],"lineCount":6,"sourceHash":2019779946}]}
                        {"testIdentifier":"guarded > reads","policies":[{"documentName":"guarded","documentType":"set","filePath":"sonarline/s.sapl","items":[{"kind":"POLICY_SET","startLine":3,"endLine":3,"startChar":0,"endChar":0,"branches":["PERMIT","NOT_APPLICABLE"],"hits":{"PERMIT":1}},{"kind":"FOR_EXPRESSION","startLine":5,"endLine":5,"startChar":4,"endChar":20,"branches":["TRUE","FALSE"],"hits":{"TRUE":1}},{"kind":"POLICY","startLine":6,"endLine":6,"startChar":0,"endChar":0,"branches":["PERMIT"],"hits":{"PERMIT":1}}],"lineCount":6,"sourceHash":2019779946}]}
                        """);

        val xml = new SonarQubeCoverageReportGenerator(tempDir).generate();

        assertThat(xml).doesNotContain("lineNumber=\"1\"").contains("lineNumber=\"3\"").contains("lineNumber=\"5\"")
                .contains("lineNumber=\"6\"");
    }

    @Test
    @DisplayName("includes branch coverage data for conditions")
    void whenConditionsHaveBranches_thenIncludesBranchData() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","items":[{"kind":"CONDITION","startLine":7,"endLine":7,"branches":["TRUE","FALSE"],"hits":{"TRUE":3}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("lineNumber=\"7\"").contains("branchesToCover=\"2\"")
                .contains("coveredBranches=\"1\"");
    }

    @Test
    @DisplayName("reports each line with the same branches and the same covered state as the HTML report")
    void whenCoverageIsReportedThenSonarAndHtmlAgreeOnEveryLine() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"guarded","documentType":"set","filePath":"guarded.sapl","items":[{"kind":"POLICY","startLine":1,"endLine":1,"startChar":0,"endChar":0,"branches":["PERMIT"],"hits":{"PERMIT":1}},{"kind":"FOR_EXPRESSION","startLine":3,"endLine":4,"startChar":4,"endChar":10,"branches":["TRUE","FALSE"],"hits":{"FALSE":1}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("lineNumber=\"1\" covered=\"true\" branchesToCover=\"1\" coveredBranches=\"1\"")
                .contains("lineNumber=\"3\" covered=\"true\" branchesToCover=\"2\" coveredBranches=\"1\"")
                .contains("lineNumber=\"4\" covered=\"true\" branchesToCover=\"2\" coveredBranches=\"1\"");
    }

    @Test
    @DisplayName("reports a branch that no test reached as an uncovered line")
    void whenBranchWasNeverHitThenItIsReportedAsUncoveredLine() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","items":[{"kind":"CONDITION","startLine":9,"endLine":9,"startChar":4,"endChar":10,"branches":["TRUE","FALSE"],"hits":{}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("lineNumber=\"9\" covered=\"false\" branchesToCover=\"2\" coveredBranches=\"0\"");
    }

    @Test
    @DisplayName("emits a single aggregated lineToCover when two conditions share a source line")
    void whenTwoConditionsOnSameLine_thenSingleAggregatedLineToCover() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","items":[{"kind":"CONDITION","startLine":5,"endLine":5,"startChar":4,"endChar":10,"branches":["TRUE","FALSE"],"hits":{"TRUE":1,"FALSE":1}},{"kind":"CONDITION","startLine":5,"endLine":5,"startChar":20,"endChar":30,"branches":["TRUE","FALSE"],"hits":{"TRUE":1}}]}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(countOccurrences(xml, "lineNumber=\"5\"")).isOne();
        assertThat(xml).contains("lineNumber=\"5\" covered=\"true\" branchesToCover=\"4\" coveredBranches=\"3\"");
    }

    @Test
    @DisplayName("createDefault uses target/sapl-coverage directory")
    void whenCreateDefault_thenUsesTargetDirectory() {
        val generator = SonarQubeCoverageReportGenerator.createDefault();

        assertThat(generator).isNotNull();
    }

    @Test
    @DisplayName("skips blank lines in NDJSON file")
    void whenBlankLinesInNdjson_thenSkipsThem() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","forExpressionTrueHits":1,"forExpressionFalseHits":0}]}

                        {"testIdentifier":"test-2","policies":[{"documentName":"test","documentType":"policy","filePath":"test.sapl","forExpressionTrueHits":1,"forExpressionFalseHits":0}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("<coverage version=\"1\"").contains("test.sapl");
    }

    @Test
    @DisplayName("handles missing policies array gracefully")
    void whenNoPoliciesArray_thenGeneratesEmptyFile() throws IOException {
        writeCoverageNdjson("""
                {"testIdentifier":"test-1"}
                """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).contains("<coverage version=\"1\"").doesNotContain("<file");
    }

    @Test
    @DisplayName("handles missing documentName gracefully")
    void whenMissingDocumentName_thenSkipsPolicy() throws IOException {
        writeCoverageNdjson(
                """
                        {"testIdentifier":"test-1","policies":[{"documentType":"policy","filePath":"test.sapl","forExpressionTrueHits":1}]}
                        """);

        val generator = new SonarQubeCoverageReportGenerator(tempDir);
        val xml       = generator.generate();

        assertThat(xml).doesNotContain("<file");
    }

    private void writeCoverageNdjson(String content) throws IOException {
        Files.writeString(tempDir.resolve("coverage.ndjson"), content);
    }

    private static int countOccurrences(String haystack, String needle) {
        var count = 0;
        var index = haystack.indexOf(needle);
        while (index >= 0) {
            count++;
            index = haystack.indexOf(needle, index + needle.length());
        }
        return count;
    }
}
