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

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The guarantees of every provider of a database for the attribute
 * repository, tested without a database: it is found by its type, it refuses
 * a missing or invalid setting instead of replacing it by a default, and it
 * creates the access to the database without connecting. A subclass provides
 * the provider and its settings.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class AttributeRepositoryProviderContractTests {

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
     * @return complete settings with only the required settings, pointing at a
     * host under {@code .invalid}, which never resolves, so that no test
     * reaches a database that happens to run
     */
    protected abstract Map<String, Value> requiredSettings();

    /**
     * @return optional settings, each named, that are added to the required
     * settings
     */
    protected abstract Stream<Arguments> optionalSettings();

    /**
     * @return invalid settings, each named, that replace or are added to the
     * required settings
     */
    protected abstract Stream<Arguments> invalidSettings();

    @Test
    @DisplayName("The ServiceLoader finds the provider by its type")
    void whenProvidersLoadedThenFoundByType() {
        val types = ServiceLoader.load(AttributeRepositoryProvider.class).stream().map(loaded -> loaded.get().type())
                .toList();
        assertThat(types).contains(type());
        assertThat(provider().type()).isEqualTo(type());
    }

    @ParameterizedTest(name = "without {0}")
    @MethodSource("requiredSettingNames")
    @DisplayName("Settings without a required setting are refused with a message that names it")
    void whenRequiredSettingMissingThenRefusedAndNamed(String missing) {
        val settings = new HashMap<>(requiredSettings());
        settings.remove(missing);
        val incomplete = Value.ofObject(settings);
        val provider   = provider();
        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> provider.createStore(incomplete))
                .withMessage(ProviderFields.ERROR_MISSING_SETTING.formatted(missing));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSettingsAndRetentions")
    @DisplayName("An invalid setting is refused instead of replaced by a default")
    void whenSettingInvalidThenRefused(String description, Map<String, Value> invalid) {
        val settings = withRequired(invalid);
        val provider = provider();
        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> provider.createStore(settings));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("optionalSettingsAndRetentions")
    @DisplayName("Valid settings create the access to the database without connecting")
    void whenSettingsValidThenStoreCreated(String description, Map<String, Value> optional) {
        assertStoreCreated(withRequired(optional));
    }

    @Test
    @DisplayName("Whole numbers may be written as texts, as settings from environment variables are")
    void whenWholeNumbersWrittenAsTextsThenStoreCreated() {
        val settings = new HashMap<String, Value>();
        requiredSettings().forEach((name, value) -> settings.put(name,
                value instanceof NumberValue(var number) ? Value.of(number.toPlainString()) : value));
        assertStoreCreated(Value.ofObject(settings));
    }

    Stream<String> requiredSettingNames() {
        return requiredSettings().keySet().stream().sorted();
    }

    Stream<Arguments> invalidSettingsAndRetentions() {
        return Stream.concat(invalidSettings(), Stream.of(
                arguments("a receipt retention given as a number", Map.of("receiptRetention", Value.of(7))),
                arguments("a receipt retention that is no duration", Map.of("receiptRetention", Value.of("7 days"))),
                arguments("a receipt retention of zero", Map.of("receiptRetention", Value.of("PT0S"))),
                arguments("a negative receipt retention", Map.of("receiptRetention", Value.of("-P1D"))),
                arguments("a receipt retention beyond ten years", Map.of("receiptRetention", Value.of("P3651D")))));
    }

    Stream<Arguments> optionalSettingsAndRetentions() {
        return Stream.concat(
                Stream.concat(Stream.of(arguments("with the required settings only", Map.of())), optionalSettings()),
                VALID_RECEIPT_RETENTIONS.stream().map(retention -> arguments("with a receipt retention of " + retention,
                        Map.of("receiptRetention", Value.of(retention)))));
    }

    private void assertStoreCreated(ObjectValue settings) {
        val provider = provider();
        assertThatCode(() -> provider.createStore(settings).close()).doesNotThrowAnyException();
    }

    private ObjectValue withRequired(Map<String, Value> settings) {
        val all = new HashMap<>(requiredSettings());
        all.putAll(settings);
        return Value.ofObject(all);
    }
}
