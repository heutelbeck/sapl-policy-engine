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
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.ssl.SslBundle;

import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The guarantees of every provider of a database for the attribute
 * repository, tested without a database: it is found by its type, it refuses
 * a missing or invalid field instead of replacing it by a default, and it
 * creates the access to the database without connecting, with TLS and in
 * clear text. A subclass provides the provider and its fields.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class AttributeRepositoryProviderContractTests {

    private static final String RECEIPT_RETENTION = "receipt-retention";

    /** A generous and a tiny but valid receipt retention, and the short forms with a unit. */
    private static final List<String> VALID_RECEIPT_RETENTIONS = List.of("P30D", "PT0.001S", "7d", "12h");

    /**
     * @return the provider under test
     */
    protected abstract AttributeRepositoryProvider provider();

    /**
     * @return the type the provider is registered under
     */
    protected abstract String type();

    /**
     * @return the required fields only, as an operator writes them, pointing
     * at a host under {@code .invalid}, which never resolves, so that no test
     * reaches a database that happens to run
     */
    protected abstract Map<String, Object> requiredFields();

    /**
     * @return optional fields, each named, that are added to the required
     * fields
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

    @MethodSource("requiredFieldNames")
    @ParameterizedTest(name = "without {0}")
    @DisplayName("Fields without a required field are refused with a message that names it")
    void whenRequiredFieldMissingThenRefusedAndNamed(String missing) {
        val fields = new HashMap<>(requiredFields());
        fields.remove(missing);
        val settings = settings(fields);
        val provider = provider();
        val tls      = tls();
        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> provider.createStore(settings, tls))
                .withMessage(ProviderFields.ERROR_MISSING_FIELD.formatted(missing));
    }

    @MethodSource("blankRequiredFields")
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("A required field that is blank is refused with a message that names it")
    void whenRequiredFieldBlankThenRefusedAndNamed(String field, String description, String blank) {
        val fields = new HashMap<>(requiredFields());
        fields.put(field, blank);
        val settings = settings(fields);
        val provider = provider();
        val tls      = tls();
        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> provider.createStore(settings, tls))
                .withMessage(ProviderFields.ERROR_BLANK_FIELD.formatted(field));
    }

    @MethodSource("retentionsWithoutUnit")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A receipt retention that is no duration with a unit is refused with a message that names the field")
    void whenReceiptRetentionWithoutUnitThenRefusedAndNamed(String description, Object retention) {
        val settings = settings(withRequired(Map.of(RECEIPT_RETENTION, retention)));
        val provider = provider();
        val tls      = tls();
        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> provider.createStore(settings, tls))
                .withMessage(ProviderFields.ERROR_NOT_A_DURATION.formatted(RECEIPT_RETENTION));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFieldsAndRetentions")
    @DisplayName("An invalid field is refused instead of replaced by a default")
    void whenFieldInvalidThenRefused(String description, Map<String, Object> invalid) {
        val settings = settings(withRequired(invalid));
        val provider = provider();
        val tls      = tls();
        assertThat(catchThrowable(() -> provider.createStore(settings, tls)))
                .isInstanceOfAny(InvalidSettingsException.class, BindException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("optionalFieldsAndRetentions")
    @DisplayName("Valid fields create the access to the database without connecting, with TLS and in clear text")
    void whenFieldsValidThenStoreCreated(String description, Map<String, Object> optional) {
        val settings = settings(withRequired(optional));
        val provider = provider();
        for (val transport : List.of(tls(), TransportSecurity.plainText())) {
            assertThatCode(() -> provider.createStore(settings, transport).close()).doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("Whole numbers may be written as texts, as settings from environment variables are")
    void whenWholeNumbersWrittenAsTextsThenStoreCreated() {
        val fields = new HashMap<String, Object>();
        requiredFields().forEach((name, value) -> fields.put(name, String.valueOf(value)));
        val settings = settings(fields);
        val provider = provider();
        val tls      = tls();
        assertThatCode(() -> provider.createStore(settings, tls).close()).doesNotThrowAnyException();
    }

    Stream<String> requiredFieldNames() {
        return requiredFields().keySet().stream().sorted();
    }

    /** The required fields that hold a text. A whole number may be written as a text too, and is none. */
    Stream<Arguments> blankRequiredFields() {
        return requiredFields().entrySet().stream()
                .filter(field -> field.getValue() instanceof String text && !text.chars().allMatch(Character::isDigit))
                .map(Map.Entry::getKey).sorted()
                .flatMap(field -> Stream.of(arguments(field, "empty", ""), arguments(field, "of spaces", "  ")));
    }

    static Stream<Arguments> retentionsWithoutUnit() {
        return Stream.of(arguments("a number as text", "7"), arguments("a number", 7),
                arguments("a negative number", "-7"), arguments("a text that is no duration", "7 days"),
                arguments("no text", ""));
    }

    Stream<Arguments> invalidFieldsAndRetentions() {
        return Stream.concat(invalidFields(),
                Stream.of(arguments("a receipt retention of zero", Map.of(RECEIPT_RETENTION, "PT0S")),
                        arguments("a negative receipt retention", Map.of(RECEIPT_RETENTION, "-P1D")),
                        arguments("a receipt retention beyond ten years", Map.of(RECEIPT_RETENTION, "P3651D"))));
    }

    Stream<Arguments> optionalFieldsAndRetentions() {
        return Stream.concat(
                Stream.concat(Stream.of(arguments("with the required fields only", Map.of())), optionalFields()),
                VALID_RECEIPT_RETENTIONS.stream().map(retention -> arguments("with a receipt retention of " + retention,
                        Map.of(RECEIPT_RETENTION, retention))));
    }

    private Map<String, Object> withRequired(Map<String, Object> fields) {
        val all = new HashMap<>(requiredFields());
        all.putAll(fields);
        return all;
    }

    private static Binder settings(Map<String, Object> fields) {
        return new Binder(new MapConfigurationPropertySource(fields));
    }

    private static TransportSecurity tls() {
        return TransportSecurity.tls(SslBundle.systemDefault());
    }
}
