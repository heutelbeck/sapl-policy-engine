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
package io.sapl.functions.libraries;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("GraphFunctionLibrary")
class GraphFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new GraphFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("transitiveClosureProjection caps flattened projected values")
    void transitiveClosureProjectionWhenProjectedValuesExceedMaximumThenError() {
        val permissions = ArrayValue.builder();
        val permission  = Value.of("read");
        for (var i = 0; i <= 1_000_000; i++) {
            permissions.add(permission);
        }
        val graph = ObjectValue.builder()
                .put("role",
                        ObjectValue.builder().put("children", Value.EMPTY_ARRAY)
                                .put("attributes",
                                        ObjectValue.builder().put("permissions", permissions.build()).build())
                                .build())
                .build();

        val result = GraphFunctionLibrary.transitiveClosureProjection(graph, Value.of("children"),
                Value.of("permissions"));

        assertThat(result).isEqualTo(Value.error(GraphFunctionLibrary.ERROR_PROJECTION_TOO_LARGE, 1_000_000));
    }

    @Test
    @DisplayName("reachablePaths caps total emitted path steps to bound memory on untrusted graphs")
    void reachablePathsWhenEmittedStepsExceedMaximumThenError() {
        val nodes   = 1500;
        val builder = ObjectValue.builder();
        for (var i = 0; i < nodes; i++) {
            builder.put("n" + i, i < nodes - 1 ? Value.ofArray(Value.of("n" + (i + 1))) : Value.EMPTY_ARRAY);
        }
        val result = GraphFunctionLibrary.reachablePaths(builder.build(), Value.of("n0"));

        assertThat(result).isEqualTo(
                Value.error(GraphFunctionLibrary.ERROR_PATHS_TOO_LARGE, GraphFunctionLibrary.MAX_CLOSURE_ENTRIES));
    }

}
