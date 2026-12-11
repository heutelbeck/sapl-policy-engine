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

import static io.sapl.documentation.LibraryDocumentationExtractor.extractFunctionLibrary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;

import lombok.val;

@DisplayName("SemVerFunctionLibrary")
class SemVerFunctionLibraryTests {

    @Test
    @DisplayName("publishes the semantic version function catalog")
    void whenDocumentedThenPublishesCanonicalFunctionCatalog() {
        val documentation = extractFunctionLibrary(SemVerFunctionLibrary.class);

        assertThat(documentation.entries()).extracting(EntryDocumentation::name).containsExactlyInAnyOrder("parse",
                "isValid", "compare", "equals", "isLower", "isHigher", "isLowerOrEqual", "isHigherOrEqual",
                "haveSameMajor", "haveSameMinor", "haveSamePatch", "isCompatibleWith", "isBetween", "isPreRelease",
                "isStable", "getMajor", "getMinor", "getPatch", "satisfies", "maxSatisfying", "minSatisfying", "coerce",
                "diff");
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new SemVerFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void maxSatisfyingWhenMixedTypesThenReturnsIndexedError() {
        val array = ArrayValue.builder().add(Value.of("1.0.0")).add(Value.of(123)).add(Value.of("2.0.0"))
                .add(Value.TRUE).add(Value.of("1.5.0")).build();

        val result = SemVerFunctionLibrary.maxSatisfying(array, Value.of(">=1.0.0"));

        assertThat(result).isEqualTo(Value.error(SemVerFunctionLibrary.ERROR_INVALID_VERSION_AT_INDEX, 1));
    }

    @Test
    void arrayContainsNonStringsThenReturnsIndexedError() {
        val array = ArrayValue.builder().add(Value.of("1.0.0")).add(Value.of(42)).add(Value.of("2.0.0"))
                .add(ObjectValue.builder().build()).add(Value.of("1.5.0")).add(Value.EMPTY_ARRAY).build();

        val result = SemVerFunctionLibrary.maxSatisfying(array, Value.of("*"));

        assertThat(result).isEqualTo(Value.error(SemVerFunctionLibrary.ERROR_INVALID_VERSION_AT_INDEX, 1));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "maxSatisfying", "minSatisfying" })
    @DisplayName("the selection functions document that they return null without a match")
    void selectionSchemaWhenExtractedThenAllowsNull(String function) {
        assertThat(extractFunctionLibrary(SemVerFunctionLibrary.class).findEntry(function).schema()).contains("null");
    }

}
