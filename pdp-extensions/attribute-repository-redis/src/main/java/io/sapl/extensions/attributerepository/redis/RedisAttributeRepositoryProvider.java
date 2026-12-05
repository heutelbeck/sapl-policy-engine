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
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import lombok.val;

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
 * every key and defaults to {@code sapl_attributes}.
 *
 * @since 5.0.0
 */
public class RedisAttributeRepositoryProvider implements AttributeRepositoryProvider {

    static final String ERROR_MISSING_OR_INVALID_NUMBER = "attributerepository.%s is missing or not a valid number for pdpId '%s'.";
    static final String ERROR_MISSING_STRING            = "attributerepository.%s is missing for pdpId '%s'.";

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

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean validate(ObjectValue config) {
        return stringValue(config, HOST_FIELD) != null && numberValue(config, PORT_FIELD) != null;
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
     * @throws IllegalArgumentException if {@code keyPrefix} is not a valid prefix.
     */
    @Override
    public AttributeRepository create(ObjectValue config, String pdpId) {
        val host     = Objects.requireNonNull(stringValue(config, HOST_FIELD),
                () -> ERROR_MISSING_STRING.formatted(HOST_FIELD, pdpId));
        val port     = Objects.requireNonNull(numberValue(config, PORT_FIELD),
                () -> ERROR_MISSING_OR_INVALID_NUMBER.formatted(PORT_FIELD, pdpId));
        val password = stringValue(config, PASSWORD_FIELD);
        val database = Objects.requireNonNullElse(numberValue(config, DATABASE_FIELD), 0);
        val prefix   = Objects.requireNonNullElse(stringValue(config, PREFIX_FIELD), DEFAULT_PREFIX);
        val uri      = RedisURI.Builder.redis(host, port).withDatabase(database).withClientName(CLIENT_NAME)
                .withTimeout(COMMAND_TIMEOUT);
        if (password != null && !password.isBlank()) {
            uri.withPassword(password.toCharArray());
        }
        val client = RedisClient.create(uri.build());
        client.setOptions(clientOptions());
        return new PersistentAttributeRepository(
                new RedisRepositoryStore(RedisRepositoryStore.connectionsOf(client), prefix));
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

    private static String stringValue(ObjectValue obj, String key) {
        return obj.get(key) instanceof TextValue text ? text.value() : null;
    }

    private static Integer numberValue(ObjectValue obj, String key) {
        return obj.get(key) instanceof NumberValue number ? number.value().intValue() : null;
    }
}
