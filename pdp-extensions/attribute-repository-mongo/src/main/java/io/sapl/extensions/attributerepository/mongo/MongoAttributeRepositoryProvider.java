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
package io.sapl.extensions.attributerepository.mongo;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Binder;

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClients;

import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.TransportSecurity;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.bind;
import static io.sapl.extensions.attributerepository.ProviderFields.inRange;
import static io.sapl.extensions.attributerepository.ProviderFields.required;
import static io.sapl.extensions.attributerepository.ProviderFields.retention;

/**
 * Provider for a MongoDB attribute repository with the type {@code mongo}.
 * It's registered in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}
 * and found by
 * {@link io.sapl.extensions.attributerepository.AttributeRepositoryFactory} via
 * {@link java.util.ServiceLoader}.
 * <p>
 * Required fields are {@code host}, {@code port} and {@code database}. The
 * optional fields are {@code username} with {@code password}, then required,
 * {@code auth-database}, which defaults to {@code database},
 * {@code collection-name}, the prefix of every collection name, which
 * defaults to {@code sapl_attributes}, and {@code receipt-retention}, which
 * says as an ISO-8601 duration how long the database recognizes a repeated
 * transaction and defaults to {@code P7D}. A connection with TLS verifies the
 * certificate of the server with the trust of its SSL bundle and the host
 * name.
 *
 * @since 4.2.0
 */
public class MongoAttributeRepositoryProvider implements AttributeRepositoryProvider {

    private static final String TYPE = "mongo";

    private static final String DEFAULT_PREFIX          = "sapl_attributes";
    private static final int    MAX_PORT                = 65_535;
    private static final String HOST_FIELD              = "host";
    private static final String PORT_FIELD              = "port";
    private static final String PASSWORD_FIELD          = "password";
    private static final String DATABASE_FIELD          = "database";
    private static final String RECEIPT_RETENTION_FIELD = "receipt-retention";

    /**
     * The fields of a MongoDB instance.
     *
     * @param host the host of the database
     * @param port the port of the database
     * @param database the name of the database
     * @param username the user of the database
     * @param password the password of the user
     * @param authDatabase the database the user is defined in
     * @param collectionName the prefix of the names of the collections
     * @param receiptRetention how long the receipt of a transaction is kept
     */
    record MongoFields(
            @Nullable String host,
            @Nullable Integer port,
            @Nullable String database,
            @Nullable String username,
            @Nullable String password,
            @Nullable String authDatabase,
            @Nullable String collectionName,
            @Nullable String receiptRetention) {}

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return MongoRepositoryStore.MOST_VALUE_BYTES;
    }

    /**
     * Creates the access to the MongoDB database with the given fields. It
     * connects when it first needs the database.
     *
     * @param settings the fields of the instance
     * @param transport how the access connects to the database
     * @return the access to the MongoDB database
     * @throws io.sapl.extensions.attributerepository.InvalidSettingsException if
     * a required field is missing, {@code port} is not in its range,
     * {@code receipt-retention} is not a valid retention or
     * {@code collection-name} is not a valid prefix. The message names the
     * field
     */
    @Override
    public RepositoryStore createStore(Binder settings, TransportSecurity transport) {
        val fields           = bind(settings, MongoFields.class);
        val host             = required(fields.host(), HOST_FIELD);
        val port             = inRange(required(fields.port(), PORT_FIELD), PORT_FIELD, 1, MAX_PORT);
        val database         = required(fields.database(), DATABASE_FIELD);
        val prefix           = Objects.requireNonNullElse(fields.collectionName(), DEFAULT_PREFIX);
        val receiptRetention = retention(fields.receiptRetention(), RECEIPT_RETENTION_FIELD,
                MongoRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        val sslContext       = transport.sslContext();
        val client           = MongoClientSettings.builder()
                .applyToClusterSettings(cluster -> cluster.hosts(List.of(new ServerAddress(host, port)))
                        .serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyToSocketSettings(
                        socket -> socket.connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS))
                .applyToServerSettings(server -> server.heartbeatFrequency(500, TimeUnit.MILLISECONDS))
                .applyToSslSettings(ssl -> {
                                         ssl.enabled(sslContext != null).invalidHostNameAllowed(false);
                                         if (sslContext != null) {
                                             ssl.context(sslContext);
                                         }
                                     });
        val username         = fields.username();
        if (username != null && !username.isBlank()) {
            client.credential(MongoCredential.createCredential(username,
                    Objects.requireNonNullElse(fields.authDatabase(), database),
                    required(fields.password(), PASSWORD_FIELD).toCharArray()));
        }
        val clientSettings = client.build();
        return new MongoRepositoryStore(() -> MongoClients.create(clientSettings), database, prefix,
                MongoRepositoryStore.DEFAULT_RETENTION, receiptRetention);
    }
}
