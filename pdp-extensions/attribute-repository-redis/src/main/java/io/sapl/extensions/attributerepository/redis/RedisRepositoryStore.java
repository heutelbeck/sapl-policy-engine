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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The Redis database behind a persistent attribute repository. See
 * {@link RedisScripts} for its keys and the scripts every writer uses. Every
 * change of a PDP id runs as one script, so the transactions of a PDP id take
 * effect one after the other with consecutive sequence numbers, and a record
 * never contradicts the values. A script reads at one point the same way.
 * <p>
 * The worker of the repository uses one connection. A second connection
 * subscribes to the channel {@code <prefix>:transactions}, on which every
 * script publishes the PDP id, and turns the messages into hints. It checks
 * that its connection lives at an interval and connects again when it is lost.
 * Neither connection reconnects by itself, so that the store notices every
 * loss.
 * <p>
 * Redis keeps the values in memory. Whether they outlive a restart of Redis
 * depends on its persistence settings.
 *
 * @since 5.0.0
 */
@Slf4j
public final class RedisRepositoryStore implements RepositoryStore {

    static final String ERROR_DATABASE_FAILED    = "The Redis database of the attribute repository failed: %s";
    static final String ERROR_INVALID_PREFIX     = "The key prefix '%s' is not a valid name. It must match %s.";
    static final String ERROR_SUBSCRIBING_FAILED = "The attribute repository lost its messages from Redis and subscribes again in {} ms: {}";
    static final String ERROR_UNEXPECTED_ANSWER  = "A script of the attribute repository gave an answer it cannot read.";

    /** How long the database keeps the record of a transaction by default. */
    public static final Duration DEFAULT_RETENTION = Duration.ofHours(1);

    /**
     * How long the database keeps the receipt of a transaction id by default.
     * A held transaction committed again later can take effect twice.
     */
    public static final Duration DEFAULT_RECEIPT_RETENTION = Duration.ofDays(7);

    private static final Pattern  PREFIX_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,40}");
    private static final Duration HEARTBEAT      = Duration.ofSeconds(5);
    private static final Duration CHECK_INTERVAL = Duration.ofMillis(500);
    private static final Duration FIRST_RETRY    = Duration.ofMillis(200);
    private static final Duration MAX_RETRY      = Duration.ofSeconds(10);
    private static final Duration LOG_INTERVAL   = Duration.ofMinutes(1);
    private static final String   TIME_TO_LIVE   = "timeToLive";
    private static final int      PAGE_SIZE      = 256;
    private static final int      ALL            = Integer.MAX_VALUE;

    private final Connections         connections;
    private final String              prefix;
    private final String              channel;
    private final long                retentionMicros;
    private final long                receiptRetentionMillis;
    private final RateLimitedLogger   subscribingFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);
    private final Map<String, String> loadedScripts         = new HashMap<>();

    /** Used by the worker of the repository only. */
    private @Nullable StatefulRedisConnection<String, String> connection;

    private volatile boolean                                                 closed;
    private volatile @Nullable StatefulRedisPubSubConnection<String, String> subscribed;
    private volatile @Nullable Thread                                        subscriber;

    /**
     * A store that keeps records for {@link #DEFAULT_RETENTION} and receipts
     * for {@link #DEFAULT_RECEIPT_RETENTION}.
     *
     * @param connections opens the connections of the store
     * @param prefix the prefix of every key and the channel
     * @throws IllegalArgumentException if the prefix is not a valid name
     */
    public RedisRepositoryStore(@NonNull Connections connections, @NonNull String prefix) {
        this(connections, prefix, DEFAULT_RETENTION, DEFAULT_RECEIPT_RETENTION);
    }

    /**
     * @param connections opens the connections of the store
     * @param prefix the prefix of every key and the channel
     * @param retention how long the database keeps the record of a
     * transaction. An application that cannot read for longer misses records
     * and reports the current values instead
     * @param receiptRetention how long the database keeps the receipt of a
     * transaction id. A transaction held longer can take effect twice
     * @throws IllegalArgumentException if the prefix is not a valid name
     */
    public RedisRepositoryStore(@NonNull Connections connections,
            @NonNull String prefix,
            @NonNull Duration retention,
            @NonNull Duration receiptRetention) {
        if (!PREFIX_PATTERN.matcher(prefix).matches()) {
            throw new IllegalArgumentException(ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern()));
        }
        this.connections            = connections;
        this.prefix                 = prefix;
        this.channel                = prefix + ":transactions";
        this.retentionMicros        = retention.toNanos() / 1000;
        this.receiptRetentionMillis = receiptRetention.toMillis();
    }

    /**
     * @param client a client whose connections do not reconnect by themselves.
     * Closing the store shuts it down
     * @return connections opened by the client
     */
    public static Connections connectionsOf(@NonNull RedisClient client) {
        return new Connections() {
            @Override
            public StatefulRedisConnection<String, String> connect() {
                return client.connect();
            }

            @Override
            public StatefulRedisPubSubConnection<String, String> connectPubSub() {
                return client.connectPubSub();
            }

            @Override
            public void close() {
                client.shutdown();
            }
        };
    }

    @Override
    public void watch(Events events) {
        subscriber = Thread.ofVirtual().name("attribute-repository-redis-subscriber")
                .inheritInheritableThreadLocals(false).start(() -> subscribe(events));
    }

    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        val keys   = keysOf(pdpId, transactionId);
        val answer = run(RedisScripts.COMMIT, ScriptOutputType.VALUE, keys, pdpId, channel, encode(operations),
                Long.toString(receiptRetentionMillis), Long.toString(retentionMicros));
        return parseLong(answer);
    }

    @Override
    public void endDue(String pdpId) {
        run(RedisScripts.END_DUE, ScriptOutputType.INTEGER, keysOf(pdpId, null), pdpId, channel,
                Long.toString(retentionMicros));
    }

    @Override
    public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber) {
        val read = read(pdpId, sequenceNumber, List.of(), PAGE_SIZE);
        return read.transactions();
    }

    @Override
    public StoreRead read(String pdpId, @Nullable Long sequenceNumber, Set<AttributeAddress> addresses) {
        return read(pdpId, sequenceNumber, List.copyOf(addresses), ALL);
    }

    @Override
    public void close() {
        closed = true;
        val thread = subscriber;
        if (thread != null) {
            thread.interrupt();
        }
        closeQuietly(subscribed);
        closeQuietly(connection);
        connection = null;
        closeQuietly(connections);
    }

    private StoreRead read(String pdpId, @Nullable Long sequenceNumber, List<AttributeAddress> addresses,
            int mostRecords) {
        val arguments = new ArrayList<String>();
        arguments.add(sequenceNumber == null ? "" : Long.toString(sequenceNumber));
        arguments.add(Integer.toString(mostRecords));
        addresses.forEach(address -> arguments.add(AttributeEncoding.addressText(address)));
        val answer = run(RedisScripts.READ, ScriptOutputType.MULTI, keysOf(pdpId, null),
                arguments.toArray(String[]::new));
        if (!(answer instanceof List<?> parts) || parts.size() != 4 || !(parts.get(2) instanceof List<?> records)
                || !(parts.get(3) instanceof List<?> values)) {
            throw new IllegalStateException(ERROR_UNEXPECTED_ANSWER);
        }
        val point        = parseLong(parts.get(0));
        val nowMicros    = parseLong(parts.get(1));
        val transactions = sequenceNumber == null ? RecordedTransactions.NONE
                : transactions(pdpId, sequenceNumber, point, records, nowMicros, mostRecords);
        val stored       = new HashMap<AttributeAddress, StoredValue>();
        for (var index = 0; index < addresses.size(); index++) {
            val text      = values.get(2 * index);
            val expiresAt = values.get(2 * index + 1);
            stored.put(addresses.get(index),
                    text == null ? StoredValue.ABSENT
                            : RecordEncoding.stored(AttributeEncoding.valueFromText(text.toString()),
                                    expiresAt == null ? null : parseLong(expiresAt), nowMicros));
        }
        return new StoreRead(point, transactions, stored);
    }

    /**
     * Reads the records the script told. Missing or unreadable records make
     * them incomplete.
     */
    private static RecordedTransactions transactions(String pdpId, long sequenceNumber, long point, List<?> records,
            long nowMicros, int mostRecords) {
        if (point == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        if (point < sequenceNumber) {
            return RecordedTransactions.MISSING;
        }
        val transactions = new ArrayList<RecordedTransaction>();
        var expected     = sequenceNumber + 1;
        for (var index = 0; index + 1 < records.size(); index += 2) {
            val id      = String.valueOf(records.get(index));
            val number  = parseLong(id.substring(0, Math.max(0, id.indexOf('-'))));
            val changes = RecordEncoding.decodeChanges(String.valueOf(records.get(index + 1)), pdpId, nowMicros);
            if (number != expected || changes == null) {
                return RecordedTransactions.MISSING;
            }
            transactions.add(new RecordedTransaction(number, changes));
            expected++;
        }
        val last = Math.min(point, sequenceNumber + mostRecords);
        if (expected != last + 1) {
            return RecordedTransactions.MISSING;
        }
        return new RecordedTransactions(transactions, true, last < point);
    }

    private String[] keysOf(String pdpId, @Nullable UUID transactionId) {
        val tag  = "{" + prefix + ":" + pdpId + "}:";
        val keys = new ArrayList<>(List.of(tag + "values", tag + "expires", tag + "sequence", tag + "transactions"));
        if (transactionId != null) {
            keys.add(tag + "receipt:" + transactionId);
        }
        return keys.toArray(String[]::new);
    }

    /**
     * Runs a script on the connection of the worker, loading it once. A
     * failure gives up the connection.
     */
    private Object run(String script, ScriptOutputType type, String[] keys, String... arguments) {
        try {
            val commands = connection().sync();
            var sha      = loadedScripts.get(script);
            if (sha == null) {
                sha = commands.scriptLoad(script);
                loadedScripts.put(script, sha);
            }
            try {
                return commands.evalsha(sha, type, keys, arguments);
            } catch (RedisNoScriptException e) {
                loadedScripts.remove(script);
                return commands.eval(script, type, keys, arguments);
            }
        } catch (RedisException e) {
            closeQuietly(connection);
            connection = null;
            throw new IllegalStateException(ERROR_DATABASE_FAILED.formatted(e.getClass().getSimpleName()));
        }
    }

    private StatefulRedisConnection<String, String> connection() {
        val current = connection;
        if (current != null && current.isOpen()) {
            return current;
        }
        closeQuietly(current);
        val fresh = connections.connect();
        connection = fresh;
        return fresh;
    }

    private void subscribe(Events events) {
        var delay = FIRST_RETRY;
        while (!closed) {
            StatefulRedisPubSubConnection<String, String> pubSub = null;
            try {
                pubSub     = connections.connectPubSub();
                subscribed = pubSub;
                pubSub.addListener(new RedisPubSubAdapter<>() {
                    @Override
                    public void message(String ignored, String pdpId) {
                        events.recorded(pdpId);
                    }
                });
                pubSub.sync().subscribe(channel);
                events.mayHaveMissed();
                delay = FIRST_RETRY;
                watchConnection(pubSub);
            } catch (RedisException e) {
                if (closed) {
                    return;
                }
                subscribingFailureLog.warn(ERROR_SUBSCRIBING_FAILED, delay.toMillis(), e.getClass().getSimpleName());
            } finally {
                closeQuietly(pubSub);
            }
            if (!closed && !sleep(delay)) {
                return;
            }
            delay = delay.multipliedBy(2).compareTo(MAX_RETRY) > 0 ? MAX_RETRY : delay.multipliedBy(2);
        }
    }

    /** Returns when the connection is lost or the store closes. */
    private void watchConnection(StatefulRedisPubSubConnection<String, String> pubSub) {
        var lastCheck = System.nanoTime();
        while (!closed && pubSub.isOpen()) {
            if (!sleep(CHECK_INTERVAL)) {
                return;
            }
            if (System.nanoTime() - lastCheck > HEARTBEAT.toNanos()) {
                pubSub.sync().ping();
                lastCheck = System.nanoTime();
            }
        }
    }

    private static String encode(List<AttributeOperation> operations) {
        val encoded = new ArrayList<ObjectValue>();
        for (val operation : operations) {
            val builder = ObjectValue.builder().put(RecordEncoding.ADDRESS,
                    Value.of(AttributeEncoding.addressText(operation.address())));
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                builder.put(RecordEncoding.VALUE, Value.of(AttributeEncoding.valueText(value)));
                builder.put(TIME_TO_LIVE,
                        timeToLive instanceof Limited(var duration) ? Value.of(microsRoundedUp(duration)) : Value.NULL);
            }
            case Remove ignored                              -> builder.put(RecordEncoding.VALUE, Value.NULL);
            }
            encoded.add(builder.build());
        }
        return RecordEncoding.jsonArray(encoded);
    }

    /** A positive time to live below one microsecond still lives one microsecond. */
    private static long microsRoundedUp(Duration duration) {
        val micros = duration.toNanos() / 1000;
        return duration.toNanos() % 1000 == 0 ? micros : micros + 1;
    }

    private static long parseLong(@Nullable Object text) {
        if (text instanceof Long number) {
            return number;
        }
        try {
            return Long.parseLong(String.valueOf(text));
        } catch (NumberFormatException e) {
            throw new IllegalStateException(ERROR_UNEXPECTED_ANSWER);
        }
    }

    private static boolean sleep(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void closeQuietly(@Nullable AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) { // NOSONAR the connection is given up either way
            // Deliberately empty.
        }
    }

    /** Opens the connections of a store. Neither may reconnect by itself. */
    public interface Connections extends AutoCloseable {

        /**
         * @return a connection for commands
         */
        StatefulRedisConnection<String, String> connect();

        /**
         * @return a connection for subscriptions
         */
        StatefulRedisPubSubConnection<String, String> connectPubSub();

        /** Releases what the connections need. Called when the store closes. */
        @Override
        default void close() {
            // Nothing to release unless an implementation says otherwise.
        }
    }
}
