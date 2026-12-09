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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulConnection;
import io.lettuce.core.api.sync.RedisScriptingCommands;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeFilter.EntityCondition;
import io.sapl.attributes.repository.AttributeFilter.NameCondition;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.Retention;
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

    private static final Pattern  PREFIX_PATTERN       = Pattern.compile("[A-Za-z_]\\w{0,40}");
    private static final Duration HEARTBEAT            = Duration.ofSeconds(5);
    private static final Duration CHECK_INTERVAL       = Duration.ofMillis(500);
    private static final Duration FIRST_RETRY          = Duration.ofMillis(200);
    private static final Duration MAX_RETRY            = Duration.ofSeconds(10);
    private static final Duration LOG_INTERVAL         = Duration.ofMinutes(1);
    private static final int      PAGE_SIZE            = 256;
    private static final int      MOST_ENDED           = 1000;
    private static final Duration SUBSCRIBER_STOP_WAIT = Duration.ofSeconds(5);
    private static final int      MOST_ENDED_BATCHES   = 10;

    /**
     * Half of the 512 MiB that Redis takes at most in one argument and in one
     * text, since the commit script writes the record with more escapes than it
     * reads: it escapes every slash.
     */
    private static final long MOST_OPERATIONS_BYTES = 256L * 1024 * 1024;

    /** The most bytes of the text of a value, which the operations of its transaction hold. */
    static final int MOST_VALUE_BYTES = Math.toIntExact(MOST_OPERATIONS_BYTES);

    private final Connections         connections;
    private final String              prefix;
    private final String              channel;
    private final long                retentionMicros;
    private final long                receiptRetentionMillis;
    private final RateLimitedLogger   subscribingFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);
    private final Map<String, String> loadedScripts         = new HashMap<>();

    /** Used by the worker of the repository only. */
    private @Nullable CommandConnection connection;

    private volatile boolean                                                 closed;
    private volatile @Nullable StatefulRedisPubSubConnection<String, String> subscribed;
    private volatile @Nullable Thread                                        subscriber;

    /**
     * A store that keeps records for {@link #DEFAULT_RETENTION} and receipts
     * for {@link #DEFAULT_RECEIPT_RETENTION}.
     *
     * @param connections opens the connections of the store
     * @param prefix the prefix of every key and the channel
     * @throws InvalidSettingsException if the prefix is not a valid name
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
     * @throws InvalidSettingsException if the prefix is not a valid name or a
     * retention is not longer than zero or longer than ten years
     */
    public RedisRepositoryStore(@NonNull Connections connections,
            @NonNull String prefix,
            @NonNull Duration retention,
            @NonNull Duration receiptRetention) {
        requireValidPrefix(prefix);
        this.connections            = connections;
        this.prefix                 = prefix;
        this.channel                = prefix + ":transactions";
        this.retentionMicros        = Retention.micros(retention);
        this.receiptRetentionMillis = Retention.millis(receiptRetention);
    }

    /**
     * @param prefix a prefix of keys
     * @throws InvalidSettingsException if the prefix is not a valid name
     */
    static void requireValidPrefix(String prefix) {
        if (!PREFIX_PATTERN.matcher(prefix).matches()) {
            throw new InvalidSettingsException(ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern()));
        }
    }

    /**
     * @param client a client whose connections do not reconnect by themselves.
     * Closing the store shuts it down
     * @return connections opened by the client
     */
    public static Connections connectionsOf(@NonNull RedisClient client) {
        return new Connections() {
            @Override
            public CommandConnection connect() {
                val opened = client.connect();
                return new CommandConnection(opened, opened.sync());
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

    /**
     * Connections to a Redis Cluster. The keys of a PDP id share one hash tag,
     * so every script of a PDP id runs on the master that holds its slot. A
     * record is announced by {@code PUBLISH}, which the cluster delivers to the
     * subscribers on every node.
     *
     * @param client a client whose connections do not reconnect by themselves.
     * Closing the store shuts it down
     * @return connections opened by the client
     */
    public static Connections connectionsOf(@NonNull RedisClusterClient client) {
        return new Connections() {
            @Override
            public CommandConnection connect() {
                val opened = client.connect();
                return new CommandConnection(opened, opened.sync());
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

    /**
     * Commits in one script. Redis refuses no data of a transaction: the
     * script reads the operations before it writes, and every text stays
     * within the limits of Redis. A denied command or a lack of memory is a
     * matter of the setup of Redis and counts as an outage.
     */
    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        val keys   = keysOf(pdpId, transactionId);
        val answer = run(RedisScripts.COMMIT, ScriptOutputType.VALUE, keys, pdpId, channel,
                RecordEncoding.operationsText(operations), Long.toString(receiptRetentionMillis),
                Long.toString(retentionMicros));
        return parseLong(answer);
    }

    /**
     * A transaction fits if the text of its operations, the one argument of the
     * commit script, stays within {@value #MOST_OPERATIONS_BYTES} bytes. A lower
     * limit set up in Redis counts as an outage.
     */
    @Override
    public boolean fits(List<AttributeOperation> operations) {
        return RecordEncoding.operationsText(operations)
                .getBytes(StandardCharsets.UTF_8).length <= MOST_OPERATIONS_BYTES;
    }

    /**
     * Ends the due values in transactions of at most {@value #MOST_ENDED}
     * values each, so that no script keeps Redis busy for long. Ends at most
     * {@value #MOST_ENDED_BATCHES} of them per call, so that values that keep
     * becoming due do not keep the repository waiting. The rest are ended at
     * the next call.
     */
    @Override
    public void endDue(String pdpId) {
        var ended = (long) MOST_ENDED;
        for (var batch = 0; ended == MOST_ENDED && batch < MOST_ENDED_BATCHES; batch++) {
            ended = parseLong(run(RedisScripts.END_DUE, ScriptOutputType.INTEGER, keysOf(pdpId, null), pdpId, channel,
                    Long.toString(retentionMicros), Integer.toString(MOST_ENDED)));
        }
    }

    @Override
    public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
        return read(pdpId, sequenceNumber, through, List.of()).transactions();
    }

    @Override
    public StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
        val read = read(pdpId, null, Long.MAX_VALUE, List.copyOf(addresses));
        return new StoreRead(read.sequenceNumber(), read.values());
    }

    /**
     * Lists a filtered page. The set of addresses orders them by name, so a
     * name or a library is a range of it. Every other condition is checked
     * here on the read addresses, a block of them at a time.
     */
    @Override
    public SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset,
            int limit) {
        val range = rangeOf(filter);
        if (selectedByRangeAlone(filter)) {
            return block(pdpId, range, offset, limit).values();
        }
        val page   = new LinkedHashMap<AttributeAddress, AttributeValue>();
        var toSkip = offset;
        for (var at = 0;; at += PAGE_SIZE) {
            val block = block(pdpId, range, at, PAGE_SIZE);
            for (val entry : block.values().entrySet()) {
                if (!filter.matches(entry.getKey())) {
                    continue;
                }
                if (toSkip > 0) {
                    toSkip--;
                    continue;
                }
                page.put(entry.getKey(), entry.getValue());
                if (page.size() == limit) {
                    return page;
                }
            }
            if (block.lookedAt() < PAGE_SIZE) {
                return page;
            }
        }
    }

    @Override
    public long count(String pdpId, AttributeFilter filter) {
        val range = rangeOf(filter);
        if (selectedByRangeAlone(filter)) {
            return parseLong(
                    run(RedisScripts.COUNT, ScriptOutputType.INTEGER, keysOf(pdpId, null), range[0], range[1]));
        }
        var count = 0L;
        for (var at = 0;; at += PAGE_SIZE) {
            val block = block(pdpId, range, at, PAGE_SIZE);
            count += block.values().keySet().stream().filter(filter::matches).count();
            if (block.lookedAt() < PAGE_SIZE) {
                return count;
            }
        }
    }

    /** Reads the values of members of the set of addresses in a range of it. */
    private Block block(String pdpId, String[] range, int at, int size) {
        val answer = run(RedisScripts.LIST, ScriptOutputType.MULTI, keysOf(pdpId, null), range[0], range[1],
                Integer.toString(at), Integer.toString(size));
        if (!(answer instanceof List<?> items) || items.isEmpty()) {
            throw new IllegalStateException(ERROR_UNEXPECTED_ANSWER);
        }
        val values = new LinkedHashMap<AttributeAddress, AttributeValue>();
        for (var index = 1; index + 1 < items.size(); index += 2) {
            val address = AttributeEncoding.addressFromText(String.valueOf(items.get(index)), pdpId);
            if (address != null) {
                values.put(address, AttributeEncoding.valueFromText(String.valueOf(items.get(index + 1))));
            }
        }
        return new Block(parseLong(items.getFirst()), values);
    }

    /**
     * The range of the set of addresses that holds the name or the library of
     * the filter, as {@code ZRANGEBYLEX} takes it. A member starts with the
     * name and a zero byte, and a name holds neither '/' nor a byte below it
     * but '.', so the members of a name lie before its name and the byte one,
     * those of a library before the library and '/'.
     */
    private static String[] rangeOf(AttributeFilter filter) {
        return switch (filter.name()) {
        case NameCondition.Any ignored            -> new String[] { "-", "+" };
        case NameCondition.Exactly(var name)      -> new String[] { "[" + name + "\0", "(" + name + "\u0001" };
        case NameCondition.InLibrary(var library) -> new String[] { "[" + library + ".", "(" + library + "/" };
        };
    }

    private static boolean selectedByRangeAlone(AttributeFilter filter) {
        return filter.entity() instanceof EntityCondition.Any && filter.arguments().isEmpty()
                && filter.argumentCount() == null;
    }

    /** Read members of the set of addresses: how many, and their values. */
    private record Block(long lookedAt, SequencedMap<AttributeAddress, AttributeValue> values) {}

    /**
     * Stops the subscriber and waits for it a bounded time before the
     * connections close, so that it does not open one while they close.
     */
    @Override
    public void close() {
        closed = true;
        val thread = subscriber;
        if (thread != null) {
            thread.interrupt();
        }
        closeQuietly(subscribed);
        if (thread != null) {
            try {
                thread.join(SUBSCRIBER_STOP_WAIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        closeQuietly(connection);
        connection = null;
        closeQuietly(connections);
    }

    /**
     * Reads at one point the records after a sequence number up to another,
     * at most one page, and the values of addresses.
     */
    private ScriptRead read(String pdpId, @Nullable Long sequenceNumber, long through,
            List<AttributeAddress> addresses) {
        val arguments = new ArrayList<String>();
        arguments.add(sequenceNumber == null ? "" : Long.toString(sequenceNumber));
        arguments.add(Integer.toString(PAGE_SIZE));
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
                : transactions(pdpId, sequenceNumber, Math.min(point, through), records, nowMicros);
        val stored       = new HashMap<AttributeAddress, StoredValue>();
        for (var index = 0; index < addresses.size(); index++) {
            val text      = values.get(2 * index);
            val expiresAt = values.get(2 * index + 1);
            stored.put(addresses.get(index), storedValue(text, expiresAt, nowMicros));
        }
        return new ScriptRead(point, transactions, stored);
    }

    /**
     * Reads the records the script told up to a point. Missing or unreadable
     * records up to it make them incomplete. Records after it are left out.
     */
    private static RecordedTransactions transactions(String pdpId, long sequenceNumber, long point, List<?> records,
            long nowMicros) {
        if (point == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        if (point < sequenceNumber) {
            return RecordedTransactions.MISSING;
        }
        val transactions = new ArrayList<RecordedTransaction>();
        var expected     = sequenceNumber + 1;
        val last         = Math.min(point, sequenceNumber + PAGE_SIZE);
        for (var index = 0; index + 1 < records.size(); index += 2) {
            val id     = String.valueOf(records.get(index));
            val number = parseLong(id.substring(0, Math.max(0, id.indexOf('-'))));
            if (number > last) {
                break;
            }
            val changes = RecordEncoding.decodeChanges(String.valueOf(records.get(index + 1)), pdpId, nowMicros);
            if (number != expected || changes == null) {
                return RecordedTransactions.MISSING;
            }
            transactions.add(new RecordedTransaction(number, changes));
            expected++;
        }
        if (expected != last + 1) {
            return RecordedTransactions.MISSING;
        }
        return new RecordedTransactions(transactions, true, last < point);
    }

    private String[] keysOf(String pdpId, @Nullable UUID transactionId) {
        val tag  = "{" + prefix + ":" + pdpId + "}:";
        val keys = new ArrayList<>(
                List.of(tag + "values", tag + "expires", tag + "sequence", tag + "transactions", tag + "addresses"));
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
            val commands = connection().commands();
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

    private CommandConnection connection() {
        val current = connection;
        if (current != null && current.connection().isOpen()) {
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
                if (closed) {
                    return;
                }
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
            } catch (Throwable e) { // The subscriber survives every failure, an Error included.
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

    /** Reads the value of an address and its expiry as the script told them. */
    private static StoredValue storedValue(@Nullable Object text, @Nullable Object expiresAt, long nowMicros) {
        if (text == null) {
            return StoredValue.ABSENT;
        }
        val value = AttributeEncoding.valueFromText(text.toString());
        if (expiresAt == null) {
            return RecordEncoding.stored(value, null, nowMicros);
        }
        return RecordEncoding.stored(value, parseLong(expiresAt), nowMicros);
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
        } catch (Exception ignored) { // The connection is given up either way.
            // Deliberately empty.
        }
    }

    /** Opens the connections of a store. Neither may reconnect by itself. */
    public interface Connections extends AutoCloseable {

        /**
         * @return a connection for commands
         */
        CommandConnection connect();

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

    /**
     * A connection for commands, to one Redis or to a Redis Cluster, with the
     * scripting commands the store runs on it.
     *
     * @param connection the connection
     * @param commands its scripting commands
     */
    public record CommandConnection(
            StatefulConnection<String, String> connection,
            RedisScriptingCommands<String, String> commands) implements AutoCloseable {

        /** Closes the connection. */
        @Override
        public void close() {
            connection.close();
        }
    }

    /** What the read script told. */
    private record ScriptRead(
            long sequenceNumber,
            RecordedTransactions transactions,
            Map<AttributeAddress, StoredValue> values) {}
}
