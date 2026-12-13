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
package io.sapl.functions.geo.traccar;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Traccar function library against the conformance cases")
class TraccarFunctionLibraryConformanceTests {

    private static final String CASE_FILE = "/conformance/traccar.cases";
    private static final String VALUE     = "value: ";

    private static final DefaultFunctionBroker BROKER = new DefaultFunctionBroker();

    static {
        BROKER.load(new TraccarFunctionLibrary());
    }

    /**
     * A call of a function and what it returns.
     */
    record TraccarCase(String heading, String function, List<Value> arguments, String outcome) {

        static TraccarCase of(String text) {
            val parts = text.split("\n---\n", 2);
            val call  = parts[0].lines().toList();
            return new TraccarCase(call.getFirst(), call.get(1),
                    call.stream().skip(2).map(argument -> (Value) json(argument)).toList(), parts[1].strip());
        }

        @Override
        public String toString() {
            return heading;
        }
    }

    static Stream<TraccarCase> cases() throws IOException {
        try (val stream = TraccarFunctionLibraryConformanceTests.class.getResourceAsStream(CASE_FILE)) {
            val text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return Arrays.stream(text.split("(?:^|\n)=== ")).skip(1).map(TraccarCase::of);
        }
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a call returns what its case states")
    void whenFunctionIsCalledThenItReturnsWhatTheCaseStates(TraccarCase traccarCase) {
        val result = call(traccarCase.function(), traccarCase.arguments());
        if (traccarCase.outcome().startsWith(VALUE)) {
            assertThat(result).isEqualTo(json(traccarCase.outcome().substring(VALUE.length())));
        } else {
            assertThat(result).isInstanceOf(ErrorValue.class);
        }
    }

    private static Value call(String function, List<Value> arguments) {
        return BROKER.resolve(new FullyQualifiedName(function), arguments.size())
                .map(resolved -> resolved.apply(arguments)).orElseThrow();
    }

}
