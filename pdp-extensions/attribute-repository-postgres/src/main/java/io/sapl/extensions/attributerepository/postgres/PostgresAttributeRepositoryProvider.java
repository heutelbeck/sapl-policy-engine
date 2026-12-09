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

import javax.net.ssl.SSLContext;

import org.jspecify.annotations.Nullable;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.context.properties.bind.Binder;

import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.Retention;
import io.sapl.extensions.attributerepository.TransportSecurity;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.bind;
import static io.sapl.extensions.attributerepository.ProviderFields.inRange;
import static io.sapl.extensions.attributerepository.ProviderFields.required;
import static io.sapl.extensions.attributerepository.ProviderFields.retention;

/**
 * Provider for a PostgreSQL attribute repository with the type
 * {@code postgres}. It's registered in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}
 * and found by
 * {@link io.sapl.extensions.attributerepository.AttributeRepositoryFactory} via
 * {@link java.util.ServiceLoader}.
 * <p>
 * A connection with TLS verifies the certificate of the server with the trust
 * of its SSL bundle and the host name, as {@code sslmode=verify-full} does.
 *
 * @since 4.2.0
 */
public class PostgresAttributeRepositoryProvider implements AttributeRepositoryProvider {

    private static final String TYPE = "postgres";

    private static final String APPLICATION_NAME        = "sapl-attribute-repository";
    private static final String DEFAULT_PREFIX          = "sapl_attributes";
    private static final int    CONNECT_TIMEOUT_SECONDS = 10;
    private static final int    SOCKET_TIMEOUT_SECONDS  = 60;
    private static final int    MAX_PORT                = 65_535;
    private static final String HOST_FIELD              = "host";
    private static final String PORT_FIELD              = "port";
    private static final String PASSWORD_FIELD          = "password";
    private static final String DATABASE_FIELD          = "database";
    private static final String USERNAME_FIELD          = "username";
    private static final String RECEIPT_RETENTION_FIELD = "receipt-retention";
    private static final String SSL_MODE_DISABLE        = "disable";
    private static final String SSL_MODE_VERIFY_FULL    = "verify-full";

    /**
     * The fields of a PostgreSQL instance.
     *
     * @param host the host of the database
     * @param port the port of the database
     * @param database the name of the database
     * @param username the user of the database
     * @param password the password of the user
     * @param tableName the prefix of the names of the tables
     * @param receiptRetention how long the receipt of a transaction is kept
     */
    record PostgresFields(
            @Nullable String host,
            @Nullable Integer port,
            @Nullable String database,
            @Nullable String username,
            @Nullable String password,
            @Nullable String tableName,
            @Nullable String receiptRetention) {}

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return PostgresRepositoryStore.MOST_VALUE_BYTES;
    }

    /**
     * Creates the access to the PostgreSQL database with the given fields. It
     * connects when it first needs the database, so a database that cannot be
     * reached yet makes the subscribed addresses unavailable until it can.
     *
     * @param settings the fields of the instance
     * @param transport how the access connects to the database
     * @return the access to the PostgreSQL database
     * @throws io.sapl.extensions.attributerepository.InvalidSettingsException if
     * a required field is missing, {@code port} is not in its range,
     * {@code receipt-retention} is not a valid retention or {@code table-name}
     * is not a valid prefix. The message names the field
     */
    @Override
    public RepositoryStore createStore(Binder settings, TransportSecurity transport) {
        val fields     = bind(settings, PostgresFields.class);
        val dataSource = new PGSimpleDataSource();
        dataSource.setServerNames(new String[] { required(fields.host(), HOST_FIELD) });
        dataSource.setPortNumbers(new int[] { inRange(required(fields.port(), PORT_FIELD), PORT_FIELD, 1, MAX_PORT) });
        dataSource.setUser(required(fields.username(), USERNAME_FIELD));
        dataSource.setPassword(required(fields.password(), PASSWORD_FIELD));
        dataSource.setDatabaseName(required(fields.database(), DATABASE_FIELD));
        dataSource.setApplicationName(APPLICATION_NAME);
        dataSource.setConnectTimeout(CONNECT_TIMEOUT_SECONDS);
        dataSource.setSocketTimeout(SOCKET_TIMEOUT_SECONDS);
        dataSource.setTcpKeepAlive(true);
        val statements       = PostgresStatements
                .forPrefix(Objects.requireNonNullElse(fields.tableName(), DEFAULT_PREFIX));
        val receiptRetention = retention(fields.receiptRetention(), RECEIPT_RETENTION_FIELD,
                PostgresRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        val sslContext       = transport.sslContext();
        // Nothing fails once the data source is secured, so a store releases every registered socket factory.
        return new PostgresRepositoryStore(dataSource, statements,
                Retention.millis(PostgresRepositoryStore.DEFAULT_RETENTION), Retention.millis(receiptRetention),
                secure(dataSource, sslContext));
    }

    /**
     * Lets the data source connect with TLS through the SSL context, verifying
     * the certificate and the host name, or in clear text without a context.
     *
     * @return what releases the socket factory of the data source once no
     * connection is opened any more
     */
    static Runnable secure(PGSimpleDataSource dataSource, @Nullable SSLContext sslContext) {
        if (sslContext == null) {
            dataSource.setSslMode(SSL_MODE_DISABLE);
            return () -> {};
        }
        val key = SslBundleSocketFactory.register(sslContext.getSocketFactory());
        dataSource.setSslMode(SSL_MODE_VERIFY_FULL);
        dataSource.setSslfactory(SslBundleSocketFactory.class.getName());
        dataSource.setSslFactoryArg(key);
        return () -> SslBundleSocketFactory.release(key);
    }
}
