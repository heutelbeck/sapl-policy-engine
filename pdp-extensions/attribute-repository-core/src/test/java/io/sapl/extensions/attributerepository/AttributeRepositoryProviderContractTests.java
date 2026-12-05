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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The guarantees of every provider of an attribute repository on a database,
 * tested without a database: it is found by its type, it refuses a missing or
 * invalid field instead of replacing it by a default, and it creates a
 * repository that connects only when it first needs the database. A subclass
 * provides the provider and its configurations.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class AttributeRepositoryProviderContractTests {

    protected static final String PDP_ID = "test-pdp";

    /** A generous and a tiny but valid receipt retention. */
    private static final List<String> VALID_RECEIPT_RETENTIONS = List.of("P30D", "PT0.001S");

    /**
     * @return the provider under test
     */
    protected abstract AttributeRepositoryProvider provider();

    /**
     * @return the type the provider is registered under
     */
    protected abstract String type();

    /**
     * @return the fields of a complete configuration with only the required
     * fields, pointing at a host under {@code .invalid}, which never resolves,
     * so that no test reaches a database that happens to run
     */
    protected abstract Map<String, Value> requiredFields();

    /**
     * @return configurations with optional fields, each named, that are added
     * to the required fields
     */
    protected abstract Stream<Arguments> optionalFields();

    /**
     * @return invalid fields, each named, that replace or are added to the
     * required fields
     */
    protected abstract Stream<Arguments> invalidFields();

    @Test
    @DisplayName("The ServiceLoader finds the provider by its type")
    void whenProvidersLoadedThenFoundByType() {
        val types = ServiceLoader.load(AttributeRepositoryProvider.class).stream().map(loaded -> loaded.get().type())
                .toList();
        assertThat(types).contains(type());
        assertThat(provider().type()).isEqualTo(type());
    }

    @Test
    @DisplayName("A configuration with the required fields is valid")
    void whenRequiredFieldsGivenThenValid() {
        assertThat(provider().validate(Value.ofObject(requiredFields()))).isTrue();
    }

    @ParameterizedTest(name = "without {0}")
    @MethodSource("requiredFieldNames")
    @DisplayName("A configuration without a required field is invalid, and creating from it names the field and the PDP id")
    void whenRequiredFieldMissingThenInvalidAndNamed(String missing) {
        val fields = new HashMap<>(requiredFields());
        fields.remove(missing);
        val config = Value.ofObject(fields);
        assertThat(provider().validate(config)).isFalse();
        assertThatNullPointerException().isThrownBy(() -> provider().create(config, PDP_ID))
                .withMessageContaining(missing).withMessageContaining(PDP_ID);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFieldsAndRetentions")
    @DisplayName("An invalid field is refused instead of replaced by a default")
    void whenFieldInvalidThenRefused(String description, Map<String, Value> invalid) {
        val config = withRequired(invalid);
        assertThatIllegalArgumentException().isThrownBy(() -> provider().create(config, PDP_ID));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("optionalFieldsAndRetentions")
    @DisplayName("A valid configuration creates a repository that connects when it first needs the database")
    void whenConfigValidThenRepositoryCreated(String description, Map<String, Value> optional) {
        val config = withRequired(optional);
        assertThat(provider().validate(config)).isTrue();
        val repository = provider().create(config, PDP_ID);
        try {
            assertThat(repository).isInstanceOf(PersistentAttributeRepository.class);
        } finally {
            ((PersistentAttributeRepository) repository).close();
        }
    }

    Stream<String> requiredFieldNames() {
        return requiredFields().keySet().stream().sorted();
    }

    Stream<Arguments> invalidFieldsAndRetentions() {
        return Stream.concat(invalidFields(), Stream.of(
                arguments("a receipt retention given as a number", Map.of("receiptRetention", Value.of(7))),
                arguments("a receipt retention that is no duration", Map.of("receiptRetention", Value.of("7 days"))),
                arguments("a receipt retention of zero", Map.of("receiptRetention", Value.of("PT0S"))),
                arguments("a negative receipt retention", Map.of("receiptRetention", Value.of("-P1D"))),
                arguments("a receipt retention beyond ten years", Map.of("receiptRetention", Value.of("P3651D")))));
    }

    Stream<Arguments> optionalFieldsAndRetentions() {
        return Stream.concat(
                Stream.concat(Stream.of(arguments("with the required fields only", Map.of())), optionalFields()),
                VALID_RECEIPT_RETENTIONS.stream().map(retention -> arguments("with a receipt retention of " + retention,
                        Map.of("receiptRetention", Value.of(retention)))));
    }

    private ObjectValue withRequired(Map<String, Value> fields) {
        val all = new HashMap<>(requiredFields());
        all.putAll(fields);
        return Value.ofObject(all);
    }
}
