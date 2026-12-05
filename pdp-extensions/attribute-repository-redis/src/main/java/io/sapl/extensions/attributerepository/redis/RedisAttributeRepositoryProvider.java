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
package io.sapl.extensions.attributerepository.redis;

import java.time.Duration;
import java.util.Objects;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.sapl.api.model.ObjectValue;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.requiredText;
import static io.sapl.extensions.attributerepository.ProviderFields.requiredWholeNumber;
import static io.sapl.extensions.attributerepository.ProviderFields.retention;
import static io.sapl.extensions.attributerepository.ProviderFields.text;
import static io.sapl.extensions.attributerepository.ProviderFields.wholeNumber;

/**
 * Provider for a Redis attribute repository with the type {@code redis}. It's
 * registered in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}
 * and found by
 * {@link io.sapl.extensions.attributerepository.AttributeRepositoryFactory} via
 * {@link java.util.ServiceLoader}.
 * <p>
 * Required fields are {@code host} and {@code port}. The optional field
 * {@code password} enables authentication, {@code database} selects the Redis
 * database index and defaults to {@code 0}, {@code keyPrefix} is the prefix of
 * every key and defaults to {@code sapl_attributes}, {@code receiptRetention}
 * says as an ISO-8601 duration how long Redis recognizes a repeated
 * transaction and defaults to {@code P7D}.
 *
 * @since 5.0.0
 */
public class RedisAttributeRepositoryProvider implements AttributeRepositoryProvider {

    private static final String   TYPE            = "redis";
    private static final String   DEFAULT_PREFIX  = "sapl_attributes";
    private static final String   CLIENT_NAME     = "sapl-attribute-repository";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(30);
    private static final String   HOST_FIELD      = "host";
    private static final String   PORT_FIELD      = "port";
    private static final String   DATABASE_FIELD  = "database";
    private static final String   PASSWORD_FIELD  = "password";
    private static final String   PREFIX_FIELD    = "keyPrefix";
    private static final String   RECEIPT_FIELD   = "receiptRetention";
    private static final int      MAX_PORT        = 65_535;
    private static final int      MAX_DATABASE    = 1_000_000;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean validate(ObjectValue config) {
        try {
            requiredText(config, HOST_FIELD, "");
            requiredWholeNumber(config, PORT_FIELD, 1, MAX_PORT, "");
            return true;
        } catch (NullPointerException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Creates the Redis repository with the given fields. It connects when it
     * first needs the database, so a database that cannot be reached yet makes
     * the subscribed addresses unavailable until it can.
     *
     * @param config The configuration block of the extension.
     * @param pdpId The pdp id the repository is built for.
     * @return The Redis attribute repository.
     * @throws NullPointerException if a required field is missing. The message names the field and the pdp id.
     * @throws IllegalArgumentException if {@code port} or {@code database} is not a whole number in its range,
     * a text field is not a text, {@code receiptRetention} is not a valid retention or {@code keyPrefix} is not
     * a valid prefix. Nothing is connected or started
     * then.
     */
    @Override
    public AttributeRepository create(ObjectValue config, String pdpId) {
        val host             = requiredText(config, HOST_FIELD, pdpId);
        val port             = requiredWholeNumber(config, PORT_FIELD, 1, MAX_PORT, pdpId);
        val password         = text(config, PASSWORD_FIELD, pdpId);
        val database         = Objects.requireNonNullElse(wholeNumber(config, DATABASE_FIELD, 0, MAX_DATABASE, pdpId),
                0);
        val prefix           = Objects.requireNonNullElse(text(config, PREFIX_FIELD, pdpId), DEFAULT_PREFIX);
        val receiptRetention = retention(config, RECEIPT_FIELD, RedisRepositoryStore.DEFAULT_RECEIPT_RETENTION, pdpId);
        RedisRepositoryStore.requireValidPrefix(prefix);
        val uri = RedisURI.Builder.redis(host, port).withDatabase(database).withClientName(CLIENT_NAME)
                .withTimeout(COMMAND_TIMEOUT);
        if (password != null && !password.isBlank()) {
            uri.withPassword(password.toCharArray());
        }
        val client = RedisClient.create(uri.build());
        client.setOptions(clientOptions());
        return new PersistentAttributeRepository(new RedisRepositoryStore(RedisRepositoryStore.connectionsOf(client),
                prefix, RedisRepositoryStore.DEFAULT_RETENTION, receiptRetention));
    }

    /**
     * Options under which a connection never reconnects by itself and every
     * command ends after a bounded time.
     *
     * @return the options
     */
    static ClientOptions clientOptions() {
        return ClientOptions.builder().autoReconnect(false)
                .socketOptions(SocketOptions.builder().connectTimeout(CONNECT_TIMEOUT).keepAlive(true).build())
                .timeoutOptions(TimeoutOptions.enabled(COMMAND_TIMEOUT)).build();
    }
}
