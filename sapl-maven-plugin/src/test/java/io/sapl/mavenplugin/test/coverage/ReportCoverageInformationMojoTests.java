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
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_COVERAGE_THRESHOLDS_NOT_MET;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_FAILED_READING_COVERAGE_DATA;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_RATIO_NOT_FULFILLED;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_RATIO_PARAMETER_REPLACED;
import static io.sapl.mavenplugin.test.coverage.ReportCoverageInformationMojo.ERROR_SAPL_TEST_REQUIREMENTS_NOT_PASSED;
import static io.sapl.api.coverage.CoverageResult.FALSE;
import static io.sapl.api.coverage.CoverageResult.NOT_APPLICABLE;
import static io.sapl.api.coverage.CoverageResult.PERMIT;
import static io.sapl.api.coverage.CoverageResult.TRUE;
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
import java.util.Set;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.coverage.CoverageItemKind;
import io.sapl.api.coverage.CoverageResult;
import io.sapl.api.coverage.PolicyCoverageData;
import io.sapl.api.pdp.Decision;
import io.sapl.test.coverage.CoverageMetric;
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

    static Stream<Arguments> replacedRatioParameters() {
        return Stream.of(arguments("policyHitRatio", "documentHitRatio"),
                arguments("policySetHitRatio", "documentHitRatio"),
                arguments("policyConditionHitRatio", "overallCoverageRatio"));
    }

    @MethodSource("replacedRatioParameters")
    @ParameterizedTest(name = "{0} is replaced by {1}")
    @DisplayName("fails when a replaced ratio parameter is set, so that its gate is not lost silently")
    void whenReplacedRatioParameterIsSetThenFails(String parameter, String replacement) throws Exception {
        writeCoverageData(tempDir.resolve("sapl-coverage"));
        setField(mojo, parameter, 0.0f);

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoFailureException.class)
                .hasMessage(ERROR_RATIO_PARAMETER_REPLACED.formatted(parameter, replacement, replacement));
    }

    static Stream<Arguments> metricsOfTheCoverageData() {
        return Stream.of(arguments(CoverageMetric.DOCUMENT_HIT_RATIO, 50.0),
                arguments(CoverageMetric.OVERALL_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.SCHEMA_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.CONDITION_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.FOR_EXPRESSION_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.POLICY_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.POLICY_SET_COVERAGE_RATIO, 0.0),
                arguments(CoverageMetric.BRANCH_COVERAGE_RATIO, 50.0));
    }

    @MethodSource("metricsOfTheCoverageData")
    @ParameterizedTest(name = "{0}")
    @DisplayName("fails when a metric is below its required ratio")
    void whenAMetricIsBelowItsRequiredRatioThenFails(CoverageMetric metric, double actual) throws Exception {
        writeCoverageData(tempDir.resolve("sapl-coverage"));
        setField(mojo, metric.parameterName(), 100.0f);

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoFailureException.class)
                .hasMessage(ERROR_COVERAGE_THRESHOLDS_NOT_MET);
        verify(log).error(ERROR_RATIO_NOT_FULFILLED.formatted(metric.getLabel(), 100.0f, actual));
    }

    /**
     * A policy whose schema only accepted, whose condition was only true and
     * that never applied, and a set that permitted but never did not apply,
     * whose for-expression only matched.
     */
    private void writeCoverageData(Path baseDir) throws IOException {
        val writer         = new CoverageWriter(baseDir);
        val coverageRecord = new TestCoverageRecord("elder-access-test");

        val policy = new PolicyCoverageData("elder-access-policy", "policy \"test\"\npermit", "policy");
        item(policy, CoverageItemKind.SCHEMA, 1, Set.of(TRUE, FALSE), TRUE);
        item(policy, CoverageItemKind.POLICY, 2, Set.of(PERMIT, NOT_APPLICABLE), NOT_APPLICABLE);
        item(policy, CoverageItemKind.CONDITION, 3, Set.of(TRUE, FALSE), TRUE);
        coverageRecord.addPolicyCoverage(policy);
        val set = new PolicyCoverageData("elder-access-set", "set \"test\"", "set");
        item(set, CoverageItemKind.POLICY_SET, 1, Set.of(PERMIT, NOT_APPLICABLE), PERMIT);
        item(set, CoverageItemKind.FOR_EXPRESSION, 2, Set.of(TRUE, FALSE), TRUE);
        coverageRecord.addPolicyCoverage(set);
        coverageRecord.recordDecision(Decision.PERMIT);

        writer.write(coverageRecord);
    }

    private static void item(PolicyCoverageData coverage, CoverageItemKind kind, int line, Set<CoverageResult> branches,
            CoverageResult result) {
        coverage.registerItem(kind, line, line, 0, 10, branches);
        coverage.recordHit(kind, line, line, 0, 10, result);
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
