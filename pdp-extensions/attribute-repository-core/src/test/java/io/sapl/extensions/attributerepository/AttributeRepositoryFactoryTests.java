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
package io.sapl.extensions.attributerepository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

@DisplayName("AttributeRepositoryFactory")
class AttributeRepositoryFactoryTests {

    private static final ObjectValue SETTINGS = ObjectValue.builder().put("host", Value.of("database.invalid")).build();

    @ParameterizedTest(name = "type {0}")
    @ValueSource(strings = { "test", "TEST", "Test" })
    @DisplayName("builds the repository on the database of the provider of the type, matched regardless of case")
    void whenProviderOfTypePresentThenRepositoryBuilt(String type) {
        val repository = AttributeRepositoryFactory.create(type, SETTINGS, 1);
        try {
            assertThat(repository).isInstanceOf(PersistentAttributeRepository.class);
        } finally {
            ((PersistentAttributeRepository) repository).close();
        }
    }

    @ParameterizedTest(name = "type {0}")
    @ValueSource(strings = { "not-a-real-backend", "redis", "" })
    @DisplayName("refuses a type without a provider on the class path instead of falling back to memory")
    void whenNoProviderOfTypeThenRefused(String type) {
        assertThatExceptionOfType(InvalidSettingsException.class)
                .isThrownBy(() -> AttributeRepositoryFactory.create(type, SETTINGS, 1))
                .withMessage(AttributeRepositoryFactory.ERROR_UNKNOWN_TYPE.formatted(type,
                        AttributeRepositoryFactory.availableTypes()));
    }

    @Test
    @DisplayName("passes a missing setting on as the provider reports it")
    void whenSettingMissingThenRefused() {
        assertThatExceptionOfType(InvalidSettingsException.class)
                .isThrownBy(() -> AttributeRepositoryFactory.create("test", Value.EMPTY_OBJECT, 1))
                .withMessage(ProviderFields.ERROR_MISSING_SETTING.formatted("host"));
    }

    @Test
    @DisplayName("refuses a capacity of less than one and closes the access to the database it created")
    void whenCapacityNotPositiveThenRefusedAndStoreClosed() {
        assertThatIllegalArgumentException().isThrownBy(() -> AttributeRepositoryFactory.create("test", SETTINGS, 0));
        assertThat(TestAttributeRepositoryProvider.LAST_STORE.get().closed).isTrue();
    }

    @Test
    @DisplayName("lists memory and the types of the providers on the class path")
    void whenTypesListedThenMemoryAndTestTypeIncluded() {
        assertThat(AttributeRepositoryFactory.availableTypes()).containsExactly(AttributeRepositoryFactory.MEMORY,
                TestAttributeRepositoryProvider.TYPE);
    }
}
