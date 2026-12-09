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
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.ssl.SslBundle;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.SslOptions;
import io.lettuce.core.SslVerifyMode;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.cluster.ClusterClientOptions;
import io.lettuce.core.cluster.ClusterTopologyRefreshOptions;
import io.lettuce.core.cluster.RedisClusterClient;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.TransportSecurity;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.bind;
import static io.sapl.extensions.attributerepository.ProviderFields.inRange;
import static io.sapl.extensions.attributerepository.ProviderFields.required;
import static io.sapl.extensions.attributerepository.ProviderFields.retention;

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
 * database index and defaults to {@code 0}, {@code key-prefix} is the prefix
 * of every key and defaults to {@code sapl_attributes},
 * {@code receipt-retention} says as an ISO-8601 duration how long Redis
 * recognizes a repeated transaction and defaults to {@code P7D}. With
 * {@code cluster} set to {@code true}, {@code host} and {@code port} name one
 * node of a Redis Cluster, from which the repository learns the others. A
 * cluster has only the database {@code 0}. A connection with TLS verifies the
 * certificate of the server with the trust of its SSL bundle and the host
 * name.
 *
 * @since 5.0.0
 */
public class RedisAttributeRepositoryProvider implements AttributeRepositoryProvider {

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
    private static final String   RECEIPT_FIELD    = "receipt-retention";
    private static final int      MAX_PORT         = 65_535;
    private static final int      MAX_DATABASE     = 1_000_000;

    /**
     * The fields of a Redis instance.
     *
     * @param host the host of the database or of one node of the cluster
     * @param port the port of the database or of the node
     * @param database the index of the Redis database
     * @param password the password of the database
     * @param keyPrefix the prefix of every key
     * @param receiptRetention how long the receipt of a transaction is kept
     * @param cluster whether the host is a node of a Redis Cluster
     */
    record RedisFields(
            @Nullable String host,
            @Nullable Integer port,
            @Nullable Integer database,
            @Nullable String password,
            @Nullable String keyPrefix,
            @Nullable String receiptRetention,
            @Nullable Boolean cluster) {}

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return RedisRepositoryStore.MOST_VALUE_BYTES;
    }

    /**
     * Creates the access to the Redis database with the given fields. It
     * connects when it first needs the database, so a database that cannot be
     * reached yet makes the subscribed addresses unavailable until it can.
     *
     * @param settings the fields of the instance
     * @param transport how the access connects to the database
     * @return the access to the Redis database
     * @throws InvalidSettingsException if a required field is missing,
     * {@code port} or {@code database} is not in its range,
     * {@code receipt-retention} is not a valid retention, {@code key-prefix} is
     * not a valid prefix, or a cluster has a database other than 0. Nothing is
     * connected or started then
     */
    @Override
    public RepositoryStore createStore(Binder settings, TransportSecurity transport) {
        val fields           = bind(settings, RedisFields.class);
        val host             = required(fields.host(), HOST_FIELD);
        val port             = inRange(required(fields.port(), PORT_FIELD), PORT_FIELD, 1, MAX_PORT);
        val database         = inRange(Objects.requireNonNullElse(fields.database(), 0), DATABASE_FIELD, 0,
                MAX_DATABASE);
        val prefix           = Objects.requireNonNullElse(fields.keyPrefix(), DEFAULT_PREFIX);
        val receiptRetention = retention(fields.receiptRetention(), RECEIPT_FIELD,
                RedisRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        val cluster          = Boolean.TRUE.equals(fields.cluster());
        RedisRepositoryStore.requireValidPrefix(prefix);
        if (cluster && database != 0) {
            throw new InvalidSettingsException(ERROR_DATABASE_IN_CLUSTER);
        }
        val sslBundle = transport.sslBundle();
        val uri       = RedisURI.Builder.redis(host, port).withDatabase(database).withClientName(CLIENT_NAME)
                .withTimeout(COMMAND_TIMEOUT).withSsl(sslBundle != null);
        if (sslBundle != null) {
            uri.withVerifyPeer(SslVerifyMode.FULL);
        }
        val password = fields.password();
        if (password != null && !password.isBlank()) {
            uri.withPassword(password.toCharArray());
        }
        val options = clientOptions(sslBundle);
        return new RedisRepositoryStore(
                cluster ? clusterConnections(uri.build(), options) : connections(uri.build(), options), prefix,
                RedisRepositoryStore.DEFAULT_RETENTION, receiptRetention);
    }

    private static RedisRepositoryStore.Connections connections(RedisURI uri, ClientOptions options) {
        val client = RedisClient.create(uri);
        client.setOptions(options);
        return RedisRepositoryStore.connectionsOf(client);
    }

    /**
     * Connections to a Redis Cluster that learn its nodes from the given one and
     * follow the cluster when its slots move: on a redirect, which the client
     * follows by default, and at a fixed period. The nodes it learns are
     * connected like the given one.
     */
    private static RedisRepositoryStore.Connections clusterConnections(RedisURI seed, ClientOptions options) {
        val client = RedisClusterClient.create(seed);
        client.setOptions(ClusterClientOptions.builder(options)
                .topologyRefreshOptions(
                        ClusterTopologyRefreshOptions.builder().enablePeriodicRefresh(TOPOLOGY_REFRESH).build())
                .build());
        return RedisRepositoryStore.connectionsOf(client);
    }

    /**
     * Options under which a connection in clear text never reconnects by
     * itself and every command ends after a bounded time.
     *
     * @return the options
     */
    static ClientOptions clientOptions() {
        return clientOptions(null);
    }

    /**
     * Options under which a connection never reconnects by itself, every
     * command ends after a bounded time, and TLS trusts the SSL bundle and
     * enables only the cipher suites and protocols its options name.
     */
    private static ClientOptions clientOptions(@Nullable SslBundle sslBundle) {
        val options = ClientOptions.builder().autoReconnect(false)
                .socketOptions(SocketOptions.builder().connectTimeout(CONNECT_TIMEOUT).keepAlive(true).build())
                .timeoutOptions(TimeoutOptions.enabled(COMMAND_TIMEOUT));
        if (sslBundle != null) {
            val managers  = sslBundle.getManagers();
            val ssl       = SslOptions.builder().jdkSslProvider().trustManager(managers.getTrustManagerFactory())
                    .keyManager(managers.getKeyManagerFactory());
            val ciphers   = sslBundle.getOptions().getCiphers();
            val protocols = sslBundle.getOptions().getEnabledProtocols();
            if (ciphers != null) {
                ssl.cipherSuites(ciphers);
            }
            if (protocols != null) {
                ssl.protocols(protocols);
            }
            options.sslOptions(ssl.build());
        }
        return options.build();
    }
}
