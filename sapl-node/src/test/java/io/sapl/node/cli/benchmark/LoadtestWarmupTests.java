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

import static java.util.Collections.nCopies;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("Load test warmup")
class LoadtestWarmupTests {

    static Stream<Arguments> schedules() {
        return Stream.of(arguments("no warmup", 0, false, List.of()), arguments("fixed duration", 7, false, List.of(7)),
                arguments("stable throughput", null, false, List.of(3, 3, 3)),
                arguments("unstable throughput", null, true, nCopies(15, 3)));
    }

    @MethodSource("schedules")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Warmup follows the selected schedule and stops after at most fifteen intervals")
    void whenWarmingUpThenRespectDurationAndConvergence(String description, Integer seconds, boolean increasing,
            List<Integer> expected) {
        val intervals = new ArrayList<Integer>();
        LoadtestWarmup.run(seconds, new PrintWriter(new StringWriter()), duration -> {
            intervals.add(duration);
            return duration * 100L * (increasing ? intervals.size() : 1);
        });
        assertThat(intervals).containsExactlyElementsOf(expected);
    }

    @CsvSource({ "0, 5", "100, 3", "105, 3", "106, 5" })
    @ParameterizedTest(name = "Throughput changes from 100 to {0} operations per second")
    @DisplayName("Convergence tolerates a five percent change across the last three intervals")
    void whenThroughputChangesThenWaitForAStableWindow(int rate, int expectedIntervals) {
        val samples = new ArrayList<Integer>();
        LoadtestWarmup.run(null, new PrintWriter(new StringWriter()), duration -> {
            val current = samples.size() < 2 ? 100 : rate;
            samples.add(current);
            return duration * (long) current;
        });
        assertThat(samples).hasSize(expectedIntervals);
    }

}
