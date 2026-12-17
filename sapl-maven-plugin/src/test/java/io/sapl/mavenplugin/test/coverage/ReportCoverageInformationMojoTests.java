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
package io.sapl.mavenplugin.test.coverage;

import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_CANNOT_REPORT_COVERAGE_DISABLED;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_FAILED_READING_COVERAGE_DATA;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_SAPL_TEST_REQUIREMENTS_NOT_PASSED;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.pdp.Decision;
import io.sapl.test.coverage.CoverageWriter;
import io.sapl.test.coverage.TestCoverageRecord;
import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("ReportCoverageInformationMojo")
class ReportCoverageInformationMojoTests {

    @Mock
    private Log                           log;
    private ReportCoverageInformationMojo mojo;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setup() throws Exception {
        mojo = new ReportCoverageInformationMojo();
        mojo.setLog(log);

        setField(mojo, "coverageEnabled", true);
        setField(mojo, "enableHtmlReport", false);
        setField(mojo, "enableSonarReport", false);
        // Set outputDir to bypass MavenProject dependency
        setField(mojo, "outputDir", tempDir.toString());
    }

    @Test
    @DisplayName("fails when coverage collection is disabled")
    void whenCoverageDisabledThenFails() throws Exception {
        setField(mojo, "coverageEnabled", false);

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoFailureException.class)
                .hasMessage(ERROR_CANNOT_REPORT_COVERAGE_DISABLED);
    }

    @MethodSource("testSkipFlags")
    @ParameterizedTest(name = "{0}")
    @DisplayName("fails when tests are skipped and disabled tests are enforced")
    void whenTestsSkippedWithFailOnDisabledThenFails(String flag, Consumer<ReportCoverageInformationMojo> skipTests)
            throws Exception {
        writeCoverageData(tempDir.resolve("sapl-coverage"));

        skipTests.accept(mojo);
        mojo.setFailOnDisabledTests(true);

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoFailureException.class)
                .hasMessage(ERROR_SAPL_TEST_REQUIREMENTS_NOT_PASSED);
        verify(log, atLeastOnce()).error(any(CharSequence.class));
    }

    @MethodSource("testSkipFlags")
    @ParameterizedTest(name = "{0}")
    @DisplayName("skips the coverage validation when tests are skipped and disabled tests are allowed")
    void whenTestsSkippedWithoutFailOnDisabledThenSkips(String flag, Consumer<ReportCoverageInformationMojo> skipTests)
            throws Exception {
        writeCoverageData(tempDir.resolve("sapl-coverage"));

        skipTests.accept(mojo);
        mojo.setFailOnDisabledTests(false);

        assertThatCode(mojo::execute).doesNotThrowAnyException();
        verify(log, atLeastOnce()).info(contains("Tests disabled"));
    }

    static Stream<Arguments> testSkipFlags() {
        return Stream.of(
                arguments("skipTests",
                        (Consumer<ReportCoverageInformationMojo>) reportMojo -> reportMojo.setSkipTests(true)),
                arguments("maven.test.skip",
                        (Consumer<ReportCoverageInformationMojo>) reportMojo -> reportMojo.setMavenTestSkip(true)));
    }

    @Test
    @DisplayName("fails when the coverage file is missing")
    void whenCoverageFileMissingThenFails() {
        assertThatThrownBy(mojo::execute).isInstanceOf(MojoFailureException.class)
                .hasMessage(ERROR_FAILED_READING_COVERAGE_DATA);
        verify(log, atLeastOnce()).error(any(CharSequence.class));
    }

    @Test
    @DisplayName("succeeds with valid coverage data")
    void whenCoverageDataValidThenSucceeds() throws Exception {
        writeCoverageData(tempDir.resolve("sapl-coverage"));

        assertThatCode(mojo::execute).doesNotThrowAnyException();
    }

    private void writeCoverageData(Path baseDir) throws IOException {
        val writer         = new CoverageWriter(baseDir);
        val coverageRecord = new TestCoverageRecord("elder-access-test");

        val policy = new PolicyCoverageData("elder-access-policy", "policy \"test\"\npermit", "policy");
        policy.recordForExpressionHit(true);
        policy.recordConditionHit(0, 2, 2, 0, 0, true);
        policy.recordConditionHit(0, 2, 2, 0, 0, false);
        coverageRecord.addPolicyCoverage(policy);
        coverageRecord.recordDecision(Decision.PERMIT);

        writer.write(coverageRecord);
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        val field = findField(target.getClass(), fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Field findField(Class<?> clazz, String fieldName) throws NoSuchFieldException {
        while (clazz != null) {
            try {
                return clazz.getDeclaredField(fieldName);
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        throw new NoSuchFieldException(fieldName);
    }
}
