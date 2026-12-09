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
import io.lettuce.core.cluster.ClusterClientOptions;
import io.lettuce.core.cluster.ClusterTopologyRefreshOptions;
import io.lettuce.core.cluster.RedisClusterClient;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.RepositoryStore;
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
 * transaction and defaults to {@code P7D}. With {@code cluster} set to
 * {@code true}, {@code host} and {@code port} name one node of a Redis Cluster,
 * from which the repository learns the others. A cluster has only the
 * database {@code 0}.
 *
 * @since 5.0.0
 */
public class RedisAttributeRepositoryProvider implements AttributeRepositoryProvider {

    static final String ERROR_CLUSTER_NOT_BOOLEAN = "The setting 'cluster' must be true or false.";
    static final String ERROR_DATABASE_IN_CLUSTER = "A Redis Cluster has only the database 0.";

    private static final String   TYPE             = "redis";
    private static final String   DEFAULT_PREFIX   = "sapl_attributes";
    private static final String   CLIENT_NAME      = "sapl-attribute-repository";
    private static final Duration CONNECT_TIMEOUT  = Duration.ofSeconds(10);
    private static final Duration COMMAND_TIMEOUT  = Duration.ofSeconds(30);
    private static final Duration TOPOLOGY_REFRESH = Duration.ofSeconds(60);
    private static final String   HOST_FIELD       = "host";
    private static final String   PORT_FIELD       = "port";
    private static final String   DATABASE_FIELD   = "database";
    private static final String   PASSWORD_FIELD   = "password";
    private static final String   PREFIX_FIELD     = "keyPrefix";
    private static final String   RECEIPT_FIELD    = "receiptRetention";
    private static final String   CLUSTER_FIELD    = "cluster";
    private static final int      MAX_PORT         = 65_535;
    private static final int      MAX_DATABASE     = 1_000_000;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return RedisRepositoryStore.MOST_VALUE_BYTES;
    }

    /**
     * Creates the access to the Redis database with the given settings. It connects when it
     * first needs the database, so a database that cannot be reached yet makes
     * the subscribed addresses unavailable until it can.
     *
     * @param settings the settings of the database
     * @return the access to the Redis database
     * @throws NullPointerException if a required setting is missing. The message names the setting.
     * @throws IllegalArgumentException if {@code port} or {@code database} is not a whole number in its range,
     * a text field is not a text, {@code receiptRetention} is not a valid retention, {@code keyPrefix} is not
     * a valid prefix, {@code cluster} is not true or false, or a cluster has a database other than 0. Nothing is
     * connected or started then.
     */
    @Override
    public RepositoryStore createStore(ObjectValue settings) {
        val host             = requiredText(settings, HOST_FIELD);
        val port             = requiredWholeNumber(settings, PORT_FIELD, 1, MAX_PORT);
        val password         = text(settings, PASSWORD_FIELD);
        val database         = Objects.requireNonNullElse(wholeNumber(settings, DATABASE_FIELD, 0, MAX_DATABASE), 0);
        val prefix           = Objects.requireNonNullElse(text(settings, PREFIX_FIELD), DEFAULT_PREFIX);
        val receiptRetention = retention(settings, RECEIPT_FIELD, RedisRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        val cluster          = cluster(settings);
        RedisRepositoryStore.requireValidPrefix(prefix);
        if (cluster && database != 0) {
            throw new InvalidSettingsException(ERROR_DATABASE_IN_CLUSTER);
        }
        val uri = RedisURI.Builder.redis(host, port).withDatabase(database).withClientName(CLIENT_NAME)
                .withTimeout(COMMAND_TIMEOUT);
        if (password != null && !password.isBlank()) {
            uri.withPassword(password.toCharArray());
        }
        return new RedisRepositoryStore(cluster ? clusterConnections(uri.build()) : connections(uri.build()), prefix,
                RedisRepositoryStore.DEFAULT_RETENTION, receiptRetention);
    }

    private static RedisRepositoryStore.Connections connections(RedisURI uri) {
        val client = RedisClient.create(uri);
        client.setOptions(clientOptions());
        return RedisRepositoryStore.connectionsOf(client);
    }

    /**
     * Connections to a Redis Cluster that learn its nodes from the given one and
     * follow the cluster when its slots move: on a redirect, which the client
     * follows by default, and at a fixed period.
     */
    private static RedisRepositoryStore.Connections clusterConnections(RedisURI seed) {
        val client = RedisClusterClient.create(seed);
        client.setOptions(ClusterClientOptions.builder(clientOptions())
                .topologyRefreshOptions(
                        ClusterTopologyRefreshOptions.builder().enablePeriodicRefresh(TOPOLOGY_REFRESH).build())
                .build());
        return RedisRepositoryStore.connectionsOf(client);
    }

    private static boolean cluster(ObjectValue settings) {
        return switch (settings.get(CLUSTER_FIELD)) {
        case null                      -> false;
        case BooleanValue(var cluster) -> cluster;
        default                        -> throw new InvalidSettingsException(ERROR_CLUSTER_NOT_BOOLEAN);
        };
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
