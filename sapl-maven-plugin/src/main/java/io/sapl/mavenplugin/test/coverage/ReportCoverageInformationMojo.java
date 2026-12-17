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

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import io.sapl.test.coverage.AggregatedCoverageData;
import io.sapl.test.coverage.CoverageMetric;
import io.sapl.test.coverage.CoverageReader;
import io.sapl.test.coverage.SonarQubeCoverageReportGenerator;
import io.sapl.test.coverage.report.html.HtmlLineCoverageReportGenerator;
import io.sapl.test.coverage.report.html.PolicySourcePopulator;
import lombok.Setter;
import lombok.val;

/**
 * Maven mojo for generating SAPL policy coverage reports.
 * <p>
 * Reads coverage data from NDJSON files written by sapl-test and generates
 * coverage reports in HTML and SonarQube XML formats. Also validates coverage
 * against configured thresholds.
 */
@Mojo(name = "report-coverage-information", defaultPhase = LifecyclePhase.VERIFY)
public class ReportCoverageInformationMojo extends AbstractMojo {

    static final String ERROR_CANNOT_REPORT_COVERAGE_DISABLED   = "Cannot report and validate SAPL code coverage requirements if coverage collection is disabled.";
    static final String ERROR_COVERAGE_COLLECTION_DISABLED      = "Policy coverage collection is disabled.";
    static final String ERROR_COVERAGE_FILE_NOT_FOUND           = "Coverage file not found: %s";
    static final String ERROR_COVERAGE_THRESHOLDS_NOT_MET       = "One or more SAPL coverage thresholds not met. See build log for details.";
    static final String ERROR_FAILED_READING_COVERAGE_DATA      = "Failed reading coverage data from SAPL tests.";
    static final String ERROR_GENERATING_HTML_REPORT            = "Error generating HTML coverage report.";
    static final String ERROR_GENERATING_SONARQUBE_REPORT       = "Error generating SonarQube coverage report.";
    static final String ERROR_RATIO_NOT_FULFILLED               = "%s not fulfilled. Required: %.2f%%, Actual: %.2f%%.";
    static final String ERROR_RATIO_PARAMETER_REPLACED          = "The parameter '%s' is replaced by '%s'. Set '%s' instead.";
    static final String ERROR_READING_COVERAGE_DATA             = "Error reading coverage data: %s";
    static final String ERROR_SAPL_TEST_REQUIREMENTS_NOT_PASSED = "SAPL test requirements not passed. Tests must be enabled.";
    static final String ERROR_TESTS_SKIPPED_BUT_ENFORCED        = "Tests were skipped, but the sapl-maven-plugin is configured to enforce tests to be run.";
    static final String ERROR_TESTS_SKIPPED_CAUSE               = "Build used '-Dmaven.test.skip=true' or '-DskipTests'. Set 'failOnDisabledTests' to false to allow this.";

    @Parameter(defaultValue = "${project}", required = true, readonly = true)
    private MavenProject project;

    @Parameter(defaultValue = "true")
    private boolean coverageEnabled;

    @Parameter
    private String outputDir;

    @Parameter(defaultValue = "0")
    private float documentHitRatio;

    @Parameter(defaultValue = "0")
    private float overallCoverageRatio;

    @Parameter(defaultValue = "0")
    private float schemaCoverageRatio;

    @Parameter(defaultValue = "0")
    private float conditionCoverageRatio;

    @Parameter(defaultValue = "0")
    private float forExpressionCoverageRatio;

    @Parameter(defaultValue = "0")
    private float policyCoverageRatio;

    @Parameter(defaultValue = "0")
    private float policySetCoverageRatio;

    @Parameter(defaultValue = "0")
    private float branchCoverageRatio;

    @Parameter
    private Float policySetHitRatio;

    @Parameter
    private Float policyHitRatio;

    @Parameter
    private Float policyConditionHitRatio;

    @Parameter(defaultValue = "false")
    private boolean enableSonarReport;

    @Parameter(defaultValue = "true")
    private boolean enableHtmlReport;

    @Setter
    @Parameter(defaultValue = "true")
    private boolean failOnDisabledTests;

    @Setter
    @Parameter(property = "maven.test.skip", defaultValue = "false")
    private boolean mavenTestSkip;

    @Setter
    @Parameter(property = "skipTests", defaultValue = "false")
    private boolean skipTests;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        rejectReplacedRatioParameters();
        if (!coverageEnabled) {
            logCoverageDisabledError();
            throw new MojoFailureException(ERROR_CANNOT_REPORT_COVERAGE_DISABLED);
        }

        if (shouldSkipDueToDisabledTests()) {
            return;
        }

        val projectBuildDir = project != null ? project.getBuild().getDirectory() : null;
        val baseDir         = PathHelper.resolveBaseDir(outputDir, projectBuildDir, getLog());

        AggregatedCoverageData coverage;
        try {
            coverage = readCoverageData(baseDir);
        } catch (IOException e) {
            logCoverageReadError(e);
            throw new MojoFailureException(ERROR_FAILED_READING_COVERAGE_DATA, e);
        }

        logCoverageInfo(coverage);

        val thresholdsMet = checkThresholds(coverage);

        getLog().info("");
        getLog().info("");

        generateReports(coverage, baseDir);

        getLog().info("");
        getLog().info("");

        validateAllThresholds(thresholdsMet);
    }

    // Maven only warns on a parameter it does not know, so a removed one would
    // drop its gate without failing the build.
    private void rejectReplacedRatioParameters() throws MojoFailureException {
        rejectReplacedRatioParameter("policyHitRatio", policyHitRatio, CoverageMetric.DOCUMENT_HIT_RATIO);
        rejectReplacedRatioParameter("policySetHitRatio", policySetHitRatio, CoverageMetric.DOCUMENT_HIT_RATIO);
        rejectReplacedRatioParameter("policyConditionHitRatio", policyConditionHitRatio,
                CoverageMetric.OVERALL_COVERAGE_RATIO);
    }

    private static void rejectReplacedRatioParameter(String parameter, Float value, CoverageMetric replacement)
            throws MojoFailureException {
        if (value != null) {
            val replacementName = replacement.parameterName();
            throw new MojoFailureException(
                    ERROR_RATIO_PARAMETER_REPLACED.formatted(parameter, replacementName, replacementName));
        }
    }

    private Map<CoverageMetric, Float> requiredRatios() {
        val required = new EnumMap<CoverageMetric, Float>(CoverageMetric.class);
        required.put(CoverageMetric.DOCUMENT_HIT_RATIO, documentHitRatio);
        required.put(CoverageMetric.OVERALL_COVERAGE_RATIO, overallCoverageRatio);
        required.put(CoverageMetric.SCHEMA_COVERAGE_RATIO, schemaCoverageRatio);
        required.put(CoverageMetric.CONDITION_COVERAGE_RATIO, conditionCoverageRatio);
        required.put(CoverageMetric.FOR_EXPRESSION_COVERAGE_RATIO, forExpressionCoverageRatio);
        required.put(CoverageMetric.POLICY_COVERAGE_RATIO, policyCoverageRatio);
        required.put(CoverageMetric.POLICY_SET_COVERAGE_RATIO, policySetCoverageRatio);
        required.put(CoverageMetric.BRANCH_COVERAGE_RATIO, branchCoverageRatio);
        return required;
    }

    private void logCoverageDisabledError() {
        getLog().error(ERROR_COVERAGE_COLLECTION_DISABLED);
        getLog().error("Probable cause: sapl-maven-plugin executions block is misconfigured.");
        getLog().error("Please add the following to your plug-in configuration:");
        getLog().error("<executions>");
        getLog().error("    <execution>");
        getLog().error("        <id>coverage</id>");
        getLog().error("        <goals>");
        getLog().error("            <goal>enable-coverage-collection</goal>");
        getLog().error("            <goal>report-coverage-information</goal>");
        getLog().error("        </goals>");
        getLog().error("    </execution>");
        getLog().error("</executions>");
    }

    private boolean shouldSkipDueToDisabledTests() throws MojoFailureException {
        val testsSkipped = mavenTestSkip || skipTests;

        if (testsSkipped) {
            if (failOnDisabledTests) {
                getLog().error(ERROR_TESTS_SKIPPED_BUT_ENFORCED);
                getLog().error(ERROR_TESTS_SKIPPED_CAUSE);
                throw new MojoFailureException(ERROR_SAPL_TEST_REQUIREMENTS_NOT_PASSED);
            } else {
                getLog().info("Tests disabled. Skipping coverage validation. "
                        + "Set 'failOnDisabledTests' to true to fail the build in this case.");
                return true;
            }
        }
        return false;
    }

    private AggregatedCoverageData readCoverageData(Path baseDir) throws IOException {
        val reader = new CoverageReader(baseDir);
        if (!reader.coverageFileExists()) {
            throw new IOException(ERROR_COVERAGE_FILE_NOT_FOUND.formatted(reader.getCoverageFilePath()));
        }
        return reader.readAggregated();
    }

    private void logCoverageReadError(IOException e) {
        getLog().error(ERROR_READING_COVERAGE_DATA.formatted(e.getMessage()));
        getLog().error("Probable causes:");
        getLog().error(" - No tests of SAPL policies in this module.");
        getLog().error(" - Build skipped tests but sapl-maven-plugin is still executed.");
        getLog().error(" - The coverage.ndjson file was not created by sapl-test.");
    }

    private void logCoverageInfo(AggregatedCoverageData coverage) {
        getLog().info("");
        getLog().info("Measured SAPL coverage information:");
        getLog().info("");
        getLog().info("  Tests executed: " + coverage.getTestCount());
        getLog().info("  Total evaluations: " + coverage.getTotalEvaluations());
        getLog().info("  Policies covered: " + coverage.getPolicyCount());
        getLog().info("");
    }

    private boolean checkThresholds(AggregatedCoverageData coverage) {
        var allMet = true;
        for (val entry : requiredRatios().entrySet()) {
            val metric   = entry.getKey();
            val required = entry.getValue();
            val ratio    = coverage.ratio(metric);
            if (metric == CoverageMetric.DOCUMENT_HIT_RATIO) {
                getLog().info("%s: %.2f%% (%d of %d hit)".formatted(metric.getLabel(), ratio,
                        coverage.getMatchedPolicyCount(), coverage.getPolicyCount()));
            } else {
                getLog().info("%s: %.2f%%".formatted(metric.getLabel(), ratio));
            }
            if (ratio < required) {
                getLog().error(ERROR_RATIO_NOT_FULFILLED.formatted(metric.getLabel(), required, ratio));
                allMet = false;
            }
        }
        return allMet;
    }

    private void generateReports(AggregatedCoverageData coverage, Path baseDir) throws MojoExecutionException {
        if (!enableSonarReport && !enableHtmlReport) {
            return;
        }

        if (enableSonarReport) {
            generateSonarReport(baseDir);
        }

        if (enableHtmlReport) {
            generateHtmlReport(coverage, baseDir);
        }
    }

    private void generateSonarReport(Path baseDir) throws MojoExecutionException {
        try {
            val sonarOutputPath = baseDir.resolve("sonar").resolve("sonar-generic-coverage.xml");
            val generator       = new SonarQubeCoverageReportGenerator(baseDir);
            generator.generateToFile(sonarOutputPath);
            getLog().info("SonarQube coverage report written to: " + sonarOutputPath);
        } catch (IOException e) {
            throw new MojoExecutionException(ERROR_GENERATING_SONARQUBE_REPORT, e);
        }
    }

    private void generateHtmlReport(AggregatedCoverageData coverage, Path baseDir) throws MojoExecutionException {
        val policies       = coverage.getPolicyCoverageList();
        val projectBaseDir = project != null ? project.getBasedir().toPath() : Path.of(".");
        PolicySourcePopulator.populateSources(policies, List.of(projectBaseDir.resolve("src/main/resources"),
                projectBaseDir.resolve("target/classes"), projectBaseDir));

        try {
            val generator = new HtmlLineCoverageReportGenerator();
            val indexHtml = generator.generateHtmlReport(policies, baseDir);
            getLog().info("HTML coverage report: " + indexHtml.toUri());
        } catch (IOException e) {
            throw new MojoExecutionException(ERROR_GENERATING_HTML_REPORT, e);
        }
    }

    private void validateAllThresholds(boolean thresholdsMet) throws MojoFailureException {
        if (thresholdsMet) {
            getLog().info("All coverage criteria passed.");
            getLog().info("");
        } else {
            throw new MojoFailureException(ERROR_COVERAGE_THRESHOLDS_NOT_MET);
        }
    }
}
