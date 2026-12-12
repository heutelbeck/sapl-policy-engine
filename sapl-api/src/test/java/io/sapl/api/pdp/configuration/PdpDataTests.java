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
package io.sapl.api.pdp.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("The variables of a PDP configuration have names a policy can read")
class PdpDataTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    @ParameterizedTest(name = "the name {0}")
    @DisplayName("A variable with a name that a policy reads from the subscription or the evaluation is refused")
    @ValueSource(strings = { "subject", "action", "resource", "environment", "@", "#" })
    void whenVariableHasReservedNameThenItIsRefused(String name) {
        val variables = Value.ofObject(Map.of(name, Value.of(1)));

        assertThatThrownBy(() -> new PdpData(variables, Value.EMPTY_OBJECT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(PdpData.ERROR_VARIABLE_NAME_RESERVED.formatted(name));
    }

    @Test
    @DisplayName("A variable with the empty name is refused")
    void whenVariableHasEmptyNameThenItIsRefused() {
        val variables = Value.ofObject(Map.of("", Value.of(1)));

        assertThatThrownBy(() -> new PdpData(variables, Value.EMPTY_OBJECT))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(PdpData.ERROR_VARIABLE_NAME_EMPTY);
    }

    @ParameterizedTest(name = "the name {0}")
    @DisplayName("Every other name is accepted, also a keyword and a name with a blank")
    @ValueSource(strings = { "tenants", "policy", "in", "first name", "a.b", " " })
    void whenVariableHasAnyOtherNameThenItIsAccepted(String name) {
        val variables = Value.ofObject(Map.of(name, Value.of(1)));

        assertThat(new PdpData(variables, Value.EMPTY_OBJECT).variables()).isEqualTo(variables);
    }

    @ParameterizedTest(name = "the name \"{0}\"")
    @DisplayName("A configuration in JSON with such a variable is refused when it is read")
    @ValueSource(strings = { "", "subject" })
    void whenConfigurationInJsonHasRefusedVariableNameThenReadingFails(String name) {
        val json = """
                {"pdpId": "pdp", "configurationId": "config", "combiningAlgorithm": %s, "variables": {"%s": 1}}
                """.formatted(MAPPER.writeValueAsString(CombiningAlgorithm.DEFAULT), name);

        assertThatThrownBy(() -> MAPPER.readValue(json, PDPConfiguration.class)).isInstanceOf(JacksonException.class);
    }
}
