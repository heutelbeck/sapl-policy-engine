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
package io.sapl.node.cli.benchmark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import lombok.val;

@DisplayName("BenchmarkResult and BenchmarkReportWriter")
class BenchmarkReportWriterTests {

    private static final List<Double> SAMPLE_DATA = List.of(10000.0, 12000.0, 11000.0, 13000.0, 11500.0);

    @Nested
    @DisplayName("BenchmarkResult statistics")
    class ResultStatisticsTests {

        @Test
        @DisplayName("computes mean, median, stddev, min, max from iteration data")
        void whenFromIterationsThenStatisticsCorrect() {
            val result = BenchmarkResult.fromIterations("decideOnceBlocking", 4, SAMPLE_DATA);
            assertThat(result).satisfies(r -> {
                assertThat(r.method()).isEqualTo("decideOnceBlocking");
                assertThat(r.threads()).isEqualTo(4);
                assertThat(r.mean()).isCloseTo(11500.0, within(0.1));
                assertThat(r.median()).isCloseTo(11500.0, within(0.1));
                assertThat(r.min()).isEqualTo(10000.0);
                assertThat(r.max()).isEqualTo(13000.0);
                assertThat(r.stddev()).isGreaterThan(0);
                assertThat(r.cv()).isGreaterThan(0);
                assertThat(r.rawData()).hasSize(5);
            });
        }

        @Test
        @DisplayName("handles single iteration")
        void whenSingleIterationThenAllFieldsEqual() {
            val result = BenchmarkResult.fromIterations("test", 1, List.of(5000.0));
            assertThat(result).satisfies(r -> {
                assertThat(r.mean()).isEqualTo(5000.0);
                assertThat(r.median()).isEqualTo(5000.0);
                assertThat(r.min()).isEqualTo(5000.0);
                assertThat(r.max()).isEqualTo(5000.0);
                assertThat(r.stddev()).isZero();
                assertThat(r.cv()).isZero();
            });
        }

        @Test
        @DisplayName("handles empty iteration list")
        void whenEmptyThenAllZeros() {
            val result = BenchmarkResult.fromIterations("test", 1, List.of());
            assertThat(result).satisfies(r -> {
                assertThat(r.mean()).isZero();
                assertThat(r.rawData()).isEmpty();
            });
        }

    }

    @Nested
    @DisplayName("Markdown report generation")
    class MarkdownTests {

        @Test
        @DisplayName("contains methodology section with policy source")
        void whenEmbeddedThenMethodologyContainsPolicySource() {
            val results = List.of(BenchmarkResult.fromIterations("decideOnceBlocking", 1, SAMPLE_DATA));
            val ctx     = new BenchmarkContext("{}", null, "/tmp/policies", "DIRECTORY");
            val cfg     = new BenchmarkRunConfig(3, 1, 5, 3, List.of(1), null, true, false, null, null,
                    "20260323-120000");
            val md      = BenchmarkReportWriter.buildMarkdown(results, ctx, cfg, "timing loop");
            assertThat(md).contains("# Benchmark Report").contains("## Methodology").contains("/tmp/policies")
                    .contains("DIRECTORY").contains("timing loop");
        }

        @Test
        @DisplayName("contains results table with statistics")
        void whenResultsThenTableContainsAllColumns() {
            val results = List.of(BenchmarkResult.fromIterations("decideOnceBlocking", 1, SAMPLE_DATA));
            val ctx     = new BenchmarkContext("{}", null, "/tmp", "DIRECTORY");
            val cfg     = new BenchmarkRunConfig(3, 1, 5, 3, List.of(1), null, true, false, null, null,
                    "20260323-120000");
            val md      = BenchmarkReportWriter.buildMarkdown(results, ctx, cfg, "timing loop");
            assertThat(md).contains("## Results").contains("Mean (ops/s)").contains("Median (ops/s)").contains("StdDev")
                    .contains("CV%").contains("p5").contains("p95");
        }

        @Test
        @DisplayName("contains latency section derived from throughput")
        void whenResultsThenLatencyTablePresent() {
            val results = List.of(BenchmarkResult.fromIterations("decideOnceBlocking", 1, SAMPLE_DATA));
            val ctx     = new BenchmarkContext("{}", null, "/tmp", "DIRECTORY");
            val cfg     = new BenchmarkRunConfig(3, 1, 5, 3, List.of(1), null, true, false, null, null,
                    "20260323-120000");
            val md      = BenchmarkReportWriter.buildMarkdown(results, ctx, cfg, "timing loop");
            assertThat(md).contains("## Latency").contains("ns/op");
        }

        @Test
        @DisplayName("contains scaling table when multiple thread counts present")
        void whenMultipleThreadsThenScalingTablePresent() {
            val results = List.of(BenchmarkResult.fromIterations("decideOnceBlocking", 1, List.of(10000.0)),
                    BenchmarkResult.fromIterations("decideOnceBlocking", 4, List.of(35000.0)));
            val ctx     = new BenchmarkContext("{}", null, "/tmp", "DIRECTORY");
            val cfg     = new BenchmarkRunConfig(3, 1, 5, 3, List.of(1, 4), null, true, false, null, null,
                    "20260323-120000");
            val md      = BenchmarkReportWriter.buildMarkdown(results, ctx, cfg, "timing loop");
            assertThat(md).contains("## Scaling Efficiency").contains("Scaling vs 1T").contains("3.5x");
        }

    }

    @Nested
    @DisplayName("CSV report generation")
    class CsvTests {

        @Test
        @DisplayName("contains header row and data rows")
        void whenResultsThenCsvHasHeaderAndData() {
            val results = List.of(BenchmarkResult.fromIterations("decideOnceBlocking", 1, SAMPLE_DATA),
                    BenchmarkResult.fromIterations("decideOnceReactive", 1, SAMPLE_DATA));
            val csv     = BenchmarkReportWriter.buildCsv(results);
            val lines   = csv.split("\n");
            assertThat(lines).satisfiesExactly(
                    header -> assertThat(header).contains("method,threads,mean_ops_s,ci95,median_ops_s,stddev,cv_pct"),
                    blocking -> assertThat(blocking).startsWith("decideOnceBlocking,1,"),
                    reactive -> assertThat(reactive).startsWith("decideOnceReactive,1,"));
        }

        @Test
        @DisplayName("includes derived latency column")
        void whenCsvThenContainsNsPerOp() {
            val results = List.of(BenchmarkResult.fromIterations("test", 1, List.of(1000000.0)));
            val csv     = BenchmarkReportWriter.buildCsv(results);
            assertThat(csv).contains("mean_ns_op").contains("1000.00");
        }

        @Test
        @DisplayName("derives per-request latency using thread count (Little's Law)")
        void whenMultiThreadedThenCsvMeanNsPerOpIncludesThreadFactor() {
            val results = List.of(BenchmarkResult.fromIterations("test", 4, List.of(1000000.0)));
            val csv     = BenchmarkReportWriter.buildCsv(results);
            // Little's Law: latency = threads / throughput = 4 / 1e6 ops/s = 4000 ns.
            // Without the thread factor this would render the wrong 1000.00 ns.
            assertThat(csv).contains(",4000.00,").doesNotContain(",1000.00,");
        }

        @Test
        @DisplayName("CSV mean_ns_op agrees with Markdown Little's Law derived latency")
        void whenMultiThreadedThenCsvAndMarkdownDerivedLatencyAgree() {
            val results = List.of(BenchmarkResult.fromIterations("test", 4, List.of(1000000.0)));
            val ctx     = new BenchmarkContext("{}", null, "/tmp", "DIRECTORY");
            val cfg     = new BenchmarkRunConfig(3, 1, 5, 3, List.of(4), null, true, false, null, null,
                    "20260323-120000");
            val csv     = BenchmarkReportWriter.buildCsv(results);
            val md      = BenchmarkReportWriter.buildMarkdown(results, ctx, cfg, "timing loop");
            assertThat(csv).contains(",4000.00,");
            assertThat(md).contains("4000");
        }

        @ParameterizedTest(name = "Reported warmup is {1}")
        @CsvSource({ "7, 7 s", "0, 0 s", ", convergence-based" })
        @DisplayName("Markdown and CSV reports identify the selected warmup schedule")
        void whenReportingLoadTestsThenBothReportsShowTheWarmup(Integer seconds, String expected) {
            val results = List.of(BenchmarkResult.fromIterations("test", 1, List.of(100.0)));
            val ctx     = LoadtestContext.http("http://localhost", 1, seconds, 5, "20260323-120000", null);
            assertThat(BenchmarkReportWriter.buildLoadtestMarkdown(results, ctx))
                    .contains("Warmup         | " + expected);
            assertThat(BenchmarkReportWriter.buildLoadtestCsv(results, ctx)).contains("# Warmup: " + expected);
        }

        @Test
        @DisplayName("load test CSV derives per-request latency using thread count")
        void whenMultiThreadedThenLoadtestCsvMeanNsPerOpIncludesThreadFactor() {
            val results = List.of(BenchmarkResult.fromIterations("test", 4, List.of(1000000.0)));
            val ctx     = LoadtestContext.http("http://localhost", 4, 1, 5, "20260323-120000", null);
            val csv     = BenchmarkReportWriter.buildLoadtestCsv(results, ctx);
            assertThat(csv).contains(",4000.00,").doesNotContain(",1000.00,");
        }

    }

}
