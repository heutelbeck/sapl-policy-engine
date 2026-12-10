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
package io.sapl.api.model.jackson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("Configuration JSON preserves the choice of the attribute repository instance")
class PDPConfigurationAttributeRepositoryTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
    private static final PdpData    DATA   = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    @NullSource
    @ValueSource(strings = { "kundea" })
    @DisplayName("Writing and reading a configuration preserves its choice or its absence")
    @ParameterizedTest(name = "Round trip of the choice {0}, with null representing no choice")
    void whenConfigurationRoundTripsThenChoiceIsPreserved(String choice) {
        val configuration = new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                List.of(), DATA, Map.of(), Map.of(), Set.of(), UnknownProvenance.INSTANCE, null, choice);

        val restored = MAPPER.readValue(MAPPER.writeValueAsString(configuration), PDPConfiguration.class);

        assertThat(restored.attributeRepository()).isEqualTo(choice);
    }

    @Test
    @DisplayName("No choice is omitted from JSON")
    void whenNoChoiceThenSerializationOmitsIt() {
        val configuration = new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, List.of(), DATA);

        val json = MAPPER.readTree(MAPPER.writeValueAsString(configuration));

        assertThat(json.has("attributeRepository")).isFalse();
    }

    @ValueSource(strings = { "42", "true", "[]", "{}" })
    @DisplayName("A choice in JSON must be a string or null")
    @ParameterizedTest(name = "Reject the JSON value {0} as choice")
    void whenChoiceHasWrongJsonTypeThenDeserializationRejectsIt(String literal) {
        val configuration = new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, List.of(), DATA);
        val document      = (ObjectNode) MAPPER.readTree(MAPPER.writeValueAsString(configuration));
        document.set("attributeRepository", MAPPER.readTree(literal));
        val json = document.toString();

        assertThatThrownBy(() -> MAPPER.readValue(json, PDPConfiguration.class)).isInstanceOf(JacksonException.class)
                .hasMessageContaining(PDPConfigurationDeserializer.ERROR_EXPECTED_ATTRIBUTE_REPOSITORY_STRING);
    }
}
