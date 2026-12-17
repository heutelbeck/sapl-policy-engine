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
package io.sapl.test.plain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.test.lang.SaplTestParser;
import lombok.val;

@DisplayName("ScenarioInterpreter")
class ScenarioInterpreterTests {

    private static final Path FIXTURE_COVERAGE_FILE = Path.of("target", "sapl-coverage", "coverage.ndjson");

    @Test
    @DisplayName("writes the coverage file a JUnit run leaves for the Maven plugin")
    void whenScenarioRunsForJUnitThenItsCoverageIsWrittenToTheCoverageFile() throws IOException {
        val testDoc     = new SaplTestDocument("junit", "junit", """
                requirement "access" {
                    given
                        - document "permit-all"
                    scenario "permit for the Maven plugin"
                        when "alice" attempts "read" on "data"
                        expect decision is permit;
                }
                """);
        val parseTree   = SaplTestParser.parse(testDoc.sourceCode());
        val config      = TestConfiguration.builder()
                .withSaplDocument(SaplDocument.of("permit-all", "policy \"permit-all\" permit")).build();
        val requirement = parseTree.requirement().getFirst();
        val sizeBefore  = Files.exists(FIXTURE_COVERAGE_FILE) ? Files.size(FIXTURE_COVERAGE_FILE) : 0L;

        new ScenarioInterpreter(config).execute(testDoc, requirement, requirement.scenario().getFirst());

        assertThat(FIXTURE_COVERAGE_FILE).exists();
        assertThat(Files.size(FIXTURE_COVERAGE_FILE)).isGreaterThan(sizeBefore);
    }
}
