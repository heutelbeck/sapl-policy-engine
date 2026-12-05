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

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClients;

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
 * Provider for a MongoDB attribute repository with the type {@code mongo}.
 * It's registered in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}
 * and found by
 * {@link io.sapl.extensions.attributerepository.AttributeRepositoryFactory} via
 * {@link java.util.ServiceLoader}.
 * <p>
 * Required fields are {@code host}, {@code port} and {@code database}. The
 * optional fields are {@code username} with {@code password}, then required,
 * {@code authDatabase}, which defaults to {@code database},
 * {@code collectionName}, the prefix of every collection name, which defaults
 * to {@code sapl_attributes}, and {@code receiptRetention}, which says as an
 * ISO-8601 duration how long the database recognizes a repeated transaction
 * and defaults to {@code P7D}.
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
    private static final String USERNAME_FIELD          = "username";
    private static final String AUTH_DB_FIELD           = "authDatabase";
    private static final String COLLECTION_FIELD        = "collectionName";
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
            requiredText(config, DATABASE_FIELD, "");
            val username = text(config, USERNAME_FIELD, "");
            if (username != null && !username.isBlank()) {
                requiredText(config, PASSWORD_FIELD, "");
            }
            return true;
        } catch (NullPointerException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Creates the MongoDB repository with the given fields. It connects when it
     * first needs the database.
     *
     * @param config The configuration block of the extension.
     * @param pdpId The pdp id the repository is built for.
     * @return The MongoDB attribute repository.
     * @throws NullPointerException if a required field is missing. The message names the field and the pdp id.
     * @throws IllegalArgumentException if {@code port} is not a whole number in its range, a text field is not
     * a text, {@code receiptRetention} is not a valid retention or {@code collectionName} is not a valid prefix.
     */
    @Override
    public AttributeRepository create(ObjectValue config, String pdpId) {
        val host             = requiredText(config, HOST_FIELD, pdpId);
        val port             = requiredWholeNumber(config, PORT_FIELD, 1, MAX_PORT, pdpId);
        val database         = requiredText(config, DATABASE_FIELD, pdpId);
        val username         = text(config, USERNAME_FIELD, pdpId);
        val authDatabase     = text(config, AUTH_DB_FIELD, pdpId);
        val prefix           = Objects.requireNonNullElse(text(config, COLLECTION_FIELD, pdpId), DEFAULT_PREFIX);
        val receiptRetention = retention(config, RECEIPT_RETENTION_FIELD,
                MongoRepositoryStore.DEFAULT_RECEIPT_RETENTION, pdpId);
        val settings         = MongoClientSettings.builder()
                .applyToClusterSettings(cluster -> cluster.hosts(List.of(new ServerAddress(host, port)))
                        .serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyToSocketSettings(
                        socket -> socket.connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS))
                .applyToServerSettings(server -> server.heartbeatFrequency(500, TimeUnit.MILLISECONDS));
        if (username != null && !username.isBlank()) {
            val password = requiredText(config, PASSWORD_FIELD, pdpId);
            settings.credential(MongoCredential.createCredential(username,
                    Objects.requireNonNullElse(authDatabase, database), password.toCharArray()));
        }
        val clientSettings = settings.build();
        return new PersistentAttributeRepository(new MongoRepositoryStore(() -> MongoClients.create(clientSettings),
                database, prefix, MongoRepositoryStore.DEFAULT_RETENTION, receiptRetention));
    }
}
