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

import org.jspecify.annotations.Nullable;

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

    static final String ERROR_INVALID_NUMBER = "attributerepository.%s must be a whole number from %d to %d for pdpId '%s'.";
    static final String ERROR_INVALID_TEXT   = "attributerepository.%s must be a text for pdpId '%s'.";
    static final String ERROR_MISSING_FIELD  = "attributerepository.%s is missing for pdpId '%s'.";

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
    private static final int      MAX_PORT        = 65_535;
    private static final int      MAX_DATABASE    = 1_000_000;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean validate(ObjectValue config) {
        try {
            return stringValue(config, HOST_FIELD, "") != null
                    && wholeNumber(config, PORT_FIELD, 1, MAX_PORT, "") != null;
        } catch (IllegalArgumentException e) {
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
     * a text field is not a text, or {@code keyPrefix} is not a valid prefix. Nothing is connected or started
     * then.
     */
    @Override
    public AttributeRepository create(ObjectValue config, String pdpId) {
        val host     = Objects.requireNonNull(stringValue(config, HOST_FIELD, pdpId),
                () -> ERROR_MISSING_FIELD.formatted(HOST_FIELD, pdpId));
        val port     = Objects.requireNonNull(wholeNumber(config, PORT_FIELD, 1, MAX_PORT, pdpId),
                () -> ERROR_MISSING_FIELD.formatted(PORT_FIELD, pdpId));
        val password = stringValue(config, PASSWORD_FIELD, pdpId);
        val database = Objects.requireNonNullElse(wholeNumber(config, DATABASE_FIELD, 0, MAX_DATABASE, pdpId), 0);
        val prefix   = Objects.requireNonNullElse(stringValue(config, PREFIX_FIELD, pdpId), DEFAULT_PREFIX);
        RedisRepositoryStore.requireValidPrefix(prefix);
        val uri = RedisURI.Builder.redis(host, port).withDatabase(database).withClientName(CLIENT_NAME)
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

    /**
     * @return the text of a field, or {@code null} if the field is missing
     * @throws IllegalArgumentException if the field is not a text
     */
    private static @Nullable String stringValue(ObjectValue obj, String key, String pdpId) {
        val value = obj.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof TextValue(var text)) {
            return text;
        }
        throw new IllegalArgumentException(ERROR_INVALID_TEXT.formatted(key, pdpId));
    }

    /**
     * @return the whole number of a field, or {@code null} if the field is
     * missing
     * @throws IllegalArgumentException if the field is not a whole number from
     * the least to the greatest
     */
    private static @Nullable Integer wholeNumber(ObjectValue obj, String key, int least, int greatest, String pdpId) {
        val value = obj.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof NumberValue(var number)) {
            try {
                val whole = number.intValueExact();
                if (whole >= least && whole <= greatest) {
                    return whole;
                }
            } catch (ArithmeticException e) {
                // Not a whole number of int range, refused below.
            }
        }
        throw new IllegalArgumentException(ERROR_INVALID_NUMBER.formatted(key, least, greatest, pdpId));
    }
}
