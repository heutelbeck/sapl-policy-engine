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
package io.sapl.pdp.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import lombok.val;

@DisplayName("Configuration hashes include declared engine version requirements")
class ConfigurationIdsEngineVersionTests {

    private static final String ID_WITHOUT_ENGINE_REQUIREMENT = "embedded@99dd8b3edae1a098";

    @Test
    @DisplayName("An undeclared engine requirement uses the default configuration hash")
    void whenEngineRequirementIsAbsentThenDefaultHashIsUsed() {
        val actual = ConfigurationIds.deriveEmbedded(configuration(null));

        assertThat(actual).isEqualTo(ID_WITHOUT_ENGINE_REQUIREMENT);
    }

    private static Stream<Arguments> declarations() {
        return Stream.of(arguments(null, ">=5.0.0"), arguments(null, "^5.0.0"), arguments(null, ">=5.0.0-0"),
                arguments(null, "*"), arguments(">=5.0.0", "^5.0.0"), arguments(">=5.0.0", ">=5.0.0-0"),
                arguments(">=5.0.0", "  >=5.0.0  "));
    }

    @MethodSource("declarations")
    @ParameterizedTest(name = "from [{0}] to [{1}]")
    @DisplayName("Adding or changing the engine requirement changes the configuration identity")
    void whenEngineRequirementChangesThenHashChanges(String original, String replacement) {
        assertThat(ConfigurationIds.deriveEmbedded(configuration(replacement)))
                .isNotEqualTo(ConfigurationIds.deriveEmbedded(configuration(original)));
    }

    private static PDPConfiguration configuration(String requirement) {
        val data = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT, List.of(), data,
                Map.of(), Map.of(), Set.of(), UnknownProvenance.INSTANCE, requirement);
    }
}
