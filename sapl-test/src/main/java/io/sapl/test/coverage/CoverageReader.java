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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.sapl.api.coverage.CoverageItemHits;
import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.pdp.Decision;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;

/**
 * Reads coverage data from NDJSON (Newline Delimited JSON) files.
 * <p>
 * Parses coverage data written by CoverageWriter and reconstructs
 * TestCoverageRecord objects or aggregates them into AggregatedCoverageData.
 */
@Slf4j
public class CoverageReader {

    private static final String     COVERAGE_FILENAME        = "coverage.ndjson";
    private static final JsonMapper MAPPER                   = JsonMapper.builder().build();
    static final String             WARN_SKIPPING_BAD_RECORD = "Skipping corrupt coverage record: {}";

    private final Path outputDirectory;

    /**
     * Creates a reader for the specified output directory.
     *
     * @param outputDirectory the directory containing coverage files
     */
    public CoverageReader(Path outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    /**
     * Reads all test coverage records from the NDJSON file.
     *
     * @return list of test coverage records
     * @throws IOException if reading or parsing fails
     */
    public List<TestCoverageRecord> readAllRecords() throws IOException {
        val file    = getCoverageFilePath();
        val records = new ArrayList<TestCoverageRecord>();

        if (!Files.exists(file)) {
            return records;
        }

        val lines = Files.readAllLines(file);
        for (val line : lines) {
            if (line.isBlank()) {
                continue;
            }
            try {
                records.add(fromJson(line));
            } catch (RuntimeException | IOException e) {
                log.warn(WARN_SKIPPING_BAD_RECORD, e.getMessage());
            }
        }

        return records;
    }

    /**
     * Reads and aggregates all coverage data from the NDJSON file.
     *
     * @return aggregated coverage data
     * @throws IOException if reading or parsing fails
     */
    public AggregatedCoverageData readAggregated() throws IOException {
        val aggregated = new AggregatedCoverageData();
        for (val coverageRecord : readAllRecords()) {
            aggregated.merge(coverageRecord);
        }
        return aggregated;
    }

    /**
     * Returns the path to the coverage file.
     *
     * @return the coverage file path
     */
    public Path getCoverageFilePath() {
        return outputDirectory.resolve(COVERAGE_FILENAME);
    }

    /**
     * Checks if the coverage file exists.
     *
     * @return true if coverage data exists
     */
    public boolean coverageFileExists() {
        return Files.exists(getCoverageFilePath());
    }

    /**
     * Reads one line of the coverage file, also when the line is kept outside
     * the file.
     *
     * @param json one line of JSON as {@link CoverageWriter#toJson} writes it
     * @return the coverage record
     * @throws IOException if the line is no valid record
     */
    public static TestCoverageRecord fromJson(String json) throws IOException {
        val node           = MAPPER.readTree(json);
        val testId         = node.path("testIdentifier").asString("unnamed-test");
        val coverageRecord = new TestCoverageRecord(testId);

        parseDecisions(node, coverageRecord);
        parsePolicies(node, coverageRecord);

        return coverageRecord;
    }

    /**
     * Parses decision counts and records them.
     */
    private static void parseDecisions(JsonNode node, TestCoverageRecord coverageRecord) {
        val decisions   = node.path("decisions");
        val evaluations = node.path("evaluationCount").asInt(0);

        for (val decision : Decision.values()) {
            val count = decisions.path(decision.name()).asInt(0);
            for (int i = 0; i < count; i++) {
                coverageRecord.recordDecision(decision);
            }
        }

        // Adjust if evaluationCount differs from sum of decisions
        val recordedEvaluations = coverageRecord.getEvaluationCount();
        if (evaluations > recordedEvaluations) {
            val diff = evaluations - recordedEvaluations;
            for (int i = 0; i < diff; i++) {
                coverageRecord.recordDecision(Decision.INDETERMINATE);
            }
        }

        val errors = node.path("errorCount").asInt(0);
        for (int i = 0; i < errors; i++) {
            coverageRecord.recordError();
        }
    }

    /**
     * Parses policy coverage data.
     */
    private static void parsePolicies(JsonNode node, TestCoverageRecord coverageRecord) {
        val policies = node.path("policies");
        if (!policies.isArray()) {
            return;
        }

        for (val policy : policies) {
            val coverage = parsePolicyCoverage(policy);
            coverageRecord.addPolicyCoverage(coverage);
        }
    }

    /**
     * Parses a single policy coverage entry.
     */
    private static PolicyCoverageData parsePolicyCoverage(JsonNode node) {
        val documentName = node.path("documentName").asString("unknown");
        val documentType = node.path("documentType").asString("policy");
        val filePath     = node.has("filePath") ? node.path("filePath").asString() : null;

        val coverage = new PolicyCoverageData(documentName, null, documentType);
        if (filePath != null) {
            coverage.setFilePath(filePath);
        }
        if (node.has("sourceHash")) {
            coverage.setSourceHash(node.path("sourceHash").asInt(0));
        }

        parseItems(node, coverage);

        return coverage;
    }

    /**
     * Adds the coverage items of a document from the coverage file. An item of
     * an unknown kind is left out, and so is a result of an unknown name.
     *
     * @param policyNode the document in the coverage file
     * @param coverage the coverage of the document
     */
    static void parseItems(JsonNode policyNode, PolicyCoverageData coverage) {
        val items = policyNode.path("items");
        if (!items.isArray()) {
            return;
        }
        for (val item : items) {
            val kind = byName(CoverageItemKind.class, item.path("kind").asString(""));
            if (kind != null) {
                coverage.addItemHits(parseItem(kind, item));
            }
        }
    }

    private static CoverageItemHits parseItem(CoverageItemKind kind, JsonNode item) {
        val startLine = item.path("startLine").asInt(1);
        val endLine   = item.path("endLine").asInt(startLine);
        val branches  = EnumSet.noneOf(CoverageResult.class);
        for (val branch : item.path("branches")) {
            val result = byName(CoverageResult.class, branch.asString(""));
            if (result != null) {
                branches.add(result);
            }
        }
        val hits = new EnumMap<CoverageResult, Integer>(CoverageResult.class);
        for (val entry : item.path("hits").properties()) {
            val result = byName(CoverageResult.class, entry.getKey());
            val count  = entry.getValue().asInt(0);
            if (result != null && count > 0) {
                hits.put(result, count);
            }
        }
        return new CoverageItemHits(kind, startLine, endLine, item.path("startChar").asInt(0),
                item.path("endChar").asInt(0), branches, hits);
    }

    private static <E extends Enum<E>> E byName(Class<E> type, String name) {
        for (val constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        return null;
    }

    /**
     * Creates a default coverage reader using target/sapl-coverage directory.
     *
     * @return a new CoverageReader
     */
    public static CoverageReader createDefault() {
        return new CoverageReader(Path.of("target", "sapl-coverage"));
    }

}
