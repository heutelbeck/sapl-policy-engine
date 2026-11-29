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
package io.sapl.functions.geo.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import lombok.val;

@DisplayName("Geographic function library against the conformance cases")
class GeographicFunctionLibraryConformanceTests {

    private static final List<String> CASE_FILES      = List.of("geo.cases", "geo-documents.cases",
            "geo-natural-earth.cases");
    private static final String       DEVIATIONS_FILE = "geo-deviations.txt";
    private static final String       REASON          = "# ";

    private static final Map<String, String> DEVIATIONS = deviations();

    private static final DefaultFunctionBroker BROKER = broker();

    static Stream<GeoCase> cases() {
        return CASE_FILES.stream().flatMap(file -> GeoCase.read(file).stream());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("a call returns what its case states, unless the case is a listed deviation")
    void whenFunctionIsCalledThenItReturnsWhatTheCaseStates(GeoCase geoCase) {
        val result = resultOf(geoCase);
        assertThat(GeoOutcome.agrees(geoCase.outcome(), result)).as("%s of %s: stated %.400s, returned %.400s",
                geoCase.heading(), geoCase.function(), geoCase.outcome(), result)
                .isNotEqualTo(DEVIATIONS.containsKey(geoCase.heading()));
    }

    @Test
    @DisplayName("headings are unique and every listed deviation is a case")
    void whenDeviationsAreListedThenEachNamesExactlyOneCase() {
        val headings = cases().map(GeoCase::heading).toList();
        assertThat(headings).doesNotHaveDuplicates().containsAll(DEVIATIONS.keySet());
    }

    private static Value resultOf(GeoCase geoCase) {
        return BROKER.evaluateFunction(new FunctionInvocation(geoCase.function(), geoCase.arguments()));
    }

    private static DefaultFunctionBroker broker() {
        val broker = new DefaultFunctionBroker();
        broker.load(new GeographicFunctionLibrary());
        return broker;
    }

    private static Map<String, String> deviations() {
        val deviations = new TreeMap<String, String>();
        var reason     = "";
        for (val line : GeoCase.lines(DEVIATIONS_FILE)) {
            if (line.startsWith(REASON)) {
                reason = line.substring(REASON.length());
            } else if (!line.isEmpty()) {
                deviations.put(line, reason);
            }
        }
        return deviations;
    }
}
