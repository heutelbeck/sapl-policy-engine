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
package io.sapl.extensions.attributerepository.postgres;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.jdbc.SslMode;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.ssl.SslBundle;

import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.AttributeRepositoryProviderContractTests;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.TransportSecurity;
import lombok.val;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

/**
 * Tests the postgres provider without a running database. The repository itself
 * is tested with a database in its own tests.
 */
@DisplayName("PostgresAttributeRepositoryProvider")
class PostgresAttributeRepositoryProviderTests extends AttributeRepositoryProviderContractTests {

    @Override
    protected AttributeRepositoryProvider provider() {
        return new PostgresAttributeRepositoryProvider();
    }

    @Override
    protected String type() {
        return "postgres";
    }

    @Override
    protected Map<String, Object> requiredFields() {
        return Map.of("host", "database.invalid", "port", "5432", "username", "sapl", "password", "secret", "database",
                "sapl");
    }

    @Override
    protected Stream<Arguments> optionalFields() {
        return Stream.of(arguments("with a table name", Map.of("table-name", "my_attributes")));
    }

    @Override
    protected Stream<Arguments> invalidFields() {
        return Stream.of(arguments("a fractional port", Map.of("port", "5432.5")),
                arguments("a port beyond its range", Map.of("port", "70000")),
                arguments("a port of zero", Map.of("port", "0")),
                arguments("a port written as words", Map.of("port", "five")),
                arguments("an invalid table name", Map.of("table-name", "a-b")));
    }

    @Test
    @DisplayName("The socket factory of a data source with TLS serves its connections until its store is closed")
    void whenStoreClosedThenSocketFactoryOfItsDataSourceReleased() {
        val dataSource = new PGSimpleDataSource();
        val released   = PostgresAttributeRepositoryProvider.secure(dataSource,
                SslBundle.systemDefault().createSslContext());
        val properties = new Properties();
        properties.setProperty(SslBundleSocketFactory.ARGUMENT, requireNonNull(dataSource.getSslFactoryArg()));
        val store = new PostgresRepositoryStore(dataSource, PostgresStatements.forPrefix("sapl_attributes"), 1, 1,
                released);

        assertThat(dataSource.getSslMode()).isEqualTo(SslMode.VERIFY_FULL.value);
        assertThatCode(() -> new SslBundleSocketFactory(properties)).doesNotThrowAnyException();
        store.close();

        assertThatIllegalStateException().isThrownBy(() -> new SslBundleSocketFactory(properties))
                .withMessage(SslBundleSocketFactory.ERROR_UNKNOWN_KEY);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("Fields that are refused register no socket factory, though the instance uses TLS")
    void whenFieldsRefusedThenNoSocketFactoryRegistered(String description, Map<String, Object> fields) {
        val settings = new Binder(new MapConfigurationPropertySource(fields));
        val provider = provider();
        val tls      = TransportSecurity.tls(SslBundle.systemDefault());
        try (val socketFactories = mockStatic(SslBundleSocketFactory.class, CALLS_REAL_METHODS)) {
            assertThatExceptionOfType(InvalidSettingsException.class)
                    .isThrownBy(() -> provider.createStore(settings, tls));
            socketFactories.verify(() -> SslBundleSocketFactory.register(any()), never());
        }
    }

    Stream<Arguments> whenFieldsRefusedThenNoSocketFactoryRegistered() {
        val withoutOneRequiredField = requiredFields().keySet().stream().sorted()
                .map(field -> arguments("without " + field, requiredFieldsWithout(field)));
        return Stream.concat(withoutOneRequiredField,
                Stream.of(arguments("a blank host", requiredFieldsWith("host", " ")),
                        arguments("a port beyond its range", requiredFieldsWith("port", "70000")),
                        arguments("a port of zero", requiredFieldsWith("port", "0")),
                        arguments("a receipt retention without a unit", requiredFieldsWith("receipt-retention", "7")),
                        arguments("a receipt retention of zero", requiredFieldsWith("receipt-retention", "PT0S")),
                        arguments("an invalid table name", requiredFieldsWith("table-name", "a-b"))));
    }

    @Test
    @DisplayName("A store created for an instance with TLS registers one socket factory and releases it when closed")
    void whenStoreCreatedWithTlsThenOneSocketFactoryRegisteredUntilClosed() {
        val settings = new Binder(new MapConfigurationPropertySource(requiredFields()));
        val provider = provider();
        val tls      = TransportSecurity.tls(SslBundle.systemDefault());
        try (val socketFactories = mockStatic(SslBundleSocketFactory.class, CALLS_REAL_METHODS)) {
            provider.createStore(settings, tls).close();
            socketFactories.verify(() -> SslBundleSocketFactory.register(any()));
            socketFactories.verify(() -> SslBundleSocketFactory.release(any()));
        }
    }

    private Map<String, Object> requiredFieldsWith(String field, Object value) {
        val fields = new HashMap<>(requiredFields());
        fields.put(field, value);
        return fields;
    }

    private Map<String, Object> requiredFieldsWithout(String field) {
        val fields = new HashMap<>(requiredFields());
        fields.remove(field);
        return fields;
    }

    @Test
    @DisplayName("A data source in clear text gets no socket factory")
    void whenPlainTextThenNoSocketFactory() {
        val dataSource = new PGSimpleDataSource();

        PostgresAttributeRepositoryProvider.secure(dataSource, null).run();

        assertThat(dataSource).returns(SslMode.DISABLE.value, PGSimpleDataSource::getSslMode)
                .doesNotReturn(SslBundleSocketFactory.class.getName(), PGSimpleDataSource::getSslfactory)
                .returns(null, PGSimpleDataSource::getSslFactoryArg);
    }
}
