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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("Load test warmup")
class LoadtestWarmupTests {

    static Stream<Arguments> schedules() {
        return Stream.of(arguments("no warmup", 0, List.of()), arguments("fixed duration", 7, List.of(7)),
                arguments("stable throughput", null, List.of(3, 3, 3)));
    }

    @MethodSource("schedules")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Only convergence mode repeats intervals when throughput is steady")
    void whenLoadIsSteadyThenUsesSelectedSchedule(String description, Integer seconds, List<Integer> expected) {
        val intervals = new ArrayList<Integer>();
        LoadtestWarmup.run(seconds, new PrintWriter(new StringWriter()), duration -> {
            intervals.add(duration);
            return duration * 100L;
        });
        assertThat(intervals).containsExactlyElementsOf(expected);
    }
}
