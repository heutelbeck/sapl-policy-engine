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

import java.util.Objects;

import org.postgresql.ds.PGSimpleDataSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.requiredText;
import static io.sapl.extensions.attributerepository.ProviderFields.requiredWholeNumber;
import static io.sapl.extensions.attributerepository.ProviderFields.retention;
import static io.sapl.extensions.attributerepository.ProviderFields.text;

/**
 * Provider for a PostgreSQL attribute repository with the type
 * {@code postgres}. It's registered in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}
 * and found by
 * {@link io.sapl.extensions.attributerepository.AttributeRepositoryFactory} via
 * {@link java.util.ServiceLoader}.
 * <p>
 * Required fields are {@code host}, {@code port}, {@code username},
 * {@code password} and {@code database}. The optional field {@code tableName}
 * is the prefix of the tables and functions. It defaults to
 * {@code sapl_attributes}. The optional field {@code receiptRetention} says as
 * an ISO-8601 duration how long the database recognizes a repeated
 * transaction. It defaults to {@code P7D}.
 *
 * @since 5.0.0
 */
public class PostgresAttributeRepositoryProvider implements AttributeRepositoryProvider {

    private static final String TYPE = "postgres";

    private static final String APPLICATION_NAME        = "sapl-attribute-repository";
    private static final String DEFAULT_PREFIX          = "sapl_attributes";
    private static final int    CONNECT_TIMEOUT_S       = 10;
    private static final int    SOCKET_TIMEOUT_S        = 60;
    private static final int    MAX_PORT                = 65_535;
    private static final String HOST_FIELD              = "host";
    private static final String PORT_FIELD              = "port";
    private static final String PASSWORD_FIELD          = "password";
    private static final String DATABASE_FIELD          = "database";
    private static final String USERNAME_FIELD          = "username";
    private static final String TABLENAME_FIELD         = "tableName";
    private static final String RECEIPT_RETENTION_FIELD = "receiptRetention";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean validate(ObjectValue config) {
        try {
            requiredText(config, HOST_FIELD, "");
            requiredWholeNumber(config, PORT_FIELD, 1, MAX_PORT, "");
            requiredText(config, USERNAME_FIELD, "");
            requiredText(config, PASSWORD_FIELD, "");
            requiredText(config, DATABASE_FIELD, "");
            return true;
        } catch (NullPointerException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Creates the PostgreSQL repository with the given fields. It connects when
     * it first needs the database, so a database that cannot be reached yet
     * makes the subscribed addresses unavailable until it can.
     *
     * @param config The configuration block of the extension.
     * @param pdpId The pdp id the repository is built for.
     * @return The PostgreSQL attribute repository.
     * @throws NullPointerException if a required field is missing. The message names the field and the pdp id.
     * @throws IllegalArgumentException if {@code port} is not a whole number in its range, a text field is not
     * a text, {@code receiptRetention} is not a valid retention or {@code tableName} is not a valid prefix.
     */
    @Override
    public AttributeRepository create(ObjectValue config, String pdpId) {
        val dataSource = new PGSimpleDataSource();
        dataSource.setServerNames(new String[] { requiredText(config, HOST_FIELD, pdpId) });
        dataSource.setPortNumbers(new int[] { requiredWholeNumber(config, PORT_FIELD, 1, MAX_PORT, pdpId) });
        dataSource.setUser(requiredText(config, USERNAME_FIELD, pdpId));
        dataSource.setPassword(requiredText(config, PASSWORD_FIELD, pdpId));
        dataSource.setDatabaseName(requiredText(config, DATABASE_FIELD, pdpId));
        dataSource.setApplicationName(APPLICATION_NAME);
        dataSource.setConnectTimeout(CONNECT_TIMEOUT_S);
        dataSource.setSocketTimeout(SOCKET_TIMEOUT_S);
        dataSource.setTcpKeepAlive(true);
        val prefix           = Objects.requireNonNullElse(text(config, TABLENAME_FIELD, pdpId), DEFAULT_PREFIX);
        val receiptRetention = retention(config, RECEIPT_RETENTION_FIELD,
                PostgresRepositoryStore.DEFAULT_RECEIPT_RETENTION, pdpId);
        return new PersistentAttributeRepository(new PostgresRepositoryStore(dataSource, prefix,
                PostgresRepositoryStore.DEFAULT_RETENTION, receiptRetention));
    }
}
