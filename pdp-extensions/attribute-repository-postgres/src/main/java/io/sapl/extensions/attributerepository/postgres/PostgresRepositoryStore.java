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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.postgresql.PGConnection;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.extensions.attributerepository.postgres.PostgresSchema.withPrefix;

/**
 * The PostgreSQL database behind a persistent attribute repository. See
 * {@link PostgresSchema} for its tables and the functions every writer uses.
 * <p>
 * The worker of the repository uses one connection. It reads the values and
 * the records of one point of the order in one read-only transaction at the
 * isolation level repeatable read. A second connection listens to the
 * notifications of the database and turns them into hints. It checks that its
 * connection lives at an interval and connects again when it is lost.
 *
 * @since 5.0.0
 */
@Slf4j
public final class PostgresRepositoryStore implements RepositoryStore {

    static final String ERROR_DATABASE_FAILED  = "The PostgreSQL database of the attribute repository failed: %s";
    static final String ERROR_INVALID_PREFIX   = "The table prefix '%s' is not a valid name. It must match %s and have at most %d characters.";
    static final String ERROR_LISTENING_FAILED = "The attribute repository lost its notifications from PostgreSQL and listens again in {} ms: {}";

    /** The longest prefix, so that every derived name fits the name length of PostgreSQL. */
    static final int MAX_PREFIX_LENGTH = 40;

    /** How long the database keeps the record of a transaction by default. */
    public static final Duration DEFAULT_RETENTION = Duration.ofHours(1);

    private static final Pattern  PREFIX_PATTERN = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Duration TRIM_INTERVAL  = Duration.ofMinutes(1);
    private static final Duration HEARTBEAT      = Duration.ofSeconds(5);
    private static final int      LISTEN_WAIT_MS = 500;
    private static final Duration FIRST_RETRY    = Duration.ofMillis(200);
    private static final Duration MAX_RETRY      = Duration.ofSeconds(10);
    private static final String   VALUE          = "value";
    private static final String   EXPIRES_AT     = "expiresAt";
    private static final String   TIME_TO_LIVE   = "timeToLive";
    private static final Duration LOG_INTERVAL   = Duration.ofMinutes(1);

    private final DataSource        dataSource;
    private final String            prefix;
    private final long              retentionMillis;
    private final RateLimitedLogger listeningFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);

    /** Used by the worker of the repository only. */
    private @Nullable Connection connection;
    private boolean              schemaCreated;
    private long                 nextTrim = System.nanoTime();

    private volatile boolean              closed;
    private volatile @Nullable Connection listening;
    private volatile @Nullable Thread     listener;

    /**
     * @param dataSource where the connections come from
     * @param prefix the prefix of every table and function name
     * @param retention how long the database keeps the record of a
     * transaction. An application that cannot read for longer misses records
     * and reports the current values instead
     * @throws IllegalArgumentException if the prefix is not a valid name
     */
    public PostgresRepositoryStore(@NonNull DataSource dataSource,
            @NonNull String prefix,
            @NonNull Duration retention) {
        if (!PREFIX_PATTERN.matcher(prefix).matches() || prefix.length() > MAX_PREFIX_LENGTH) {
            throw new IllegalArgumentException(
                    ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern(), MAX_PREFIX_LENGTH));
        }
        this.dataSource      = dataSource;
        this.prefix          = prefix;
        this.retentionMillis = retention.toMillis();
    }

    @Override
    public void watch(Events events) {
        listener = Thread.ofVirtual().name("attribute-repository-postgres-listener")
                .inheritInheritableThreadLocals(false).start(() -> listen(events));
    }

    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        return withConnection(connection -> {
            try (val statement = connection.prepareStatement(sql(PostgresSchema.COMMIT))) {
                statement.setString(1, pdpId);
                statement.setObject(2, transactionId);
                statement.setString(3, AttributeEncoding.toJson(encode(operations)));
                try (val result = statement.executeQuery()) {
                    result.next();
                    return result.getLong(1);
                }
            }
        });
    }

    @Override
    public void endDue(String pdpId) {
        withConnection(connection -> {
            try (val statement = connection.prepareStatement(sql(PostgresSchema.END_DUE))) {
                statement.setString(1, pdpId);
                statement.executeQuery().close();
            }
            trimIfDue(connection);
            return null;
        });
    }

    @Override
    public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber) {
        return withConnection(connection -> inOnePoint(connection, () -> {
            val point = point(connection, pdpId);
            return recordedAfter(connection, pdpId, sequenceNumber, point);
        }));
    }

    @Override
    public StoreRead read(String pdpId, @Nullable Long sequenceNumber, Set<AttributeAddress> addresses) {
        return withConnection(connection -> inOnePoint(connection, () -> {
            val point        = point(connection, pdpId);
            val transactions = sequenceNumber == null ? RecordedTransactions.NONE
                    : recordedAfter(connection, pdpId, sequenceNumber, point);
            return new StoreRead(point.sequenceNumber(), transactions, values(connection, pdpId, addresses, point));
        }));
    }

    @Override
    public void close() {
        closed = true;
        val thread = listener;
        if (thread != null) {
            thread.interrupt();
        }
        closeQuietly(listening);
        closeQuietly(connection);
        connection = null;
    }

    private void listen(Events events) {
        var delay = FIRST_RETRY;
        while (!closed) {
            try (val listenConnection = dataSource.getConnection();
                    val statement = listenConnection.createStatement()) {
                listening = listenConnection;
                statement.execute("LISTEN " + sql(PostgresSchema.CHANNEL));
                events.mayHaveMissed();
                delay = FIRST_RETRY;
                val notifications = listenConnection.unwrap(PGConnection.class);
                var lastCheck     = System.nanoTime();
                while (!closed) {
                    val received = notifications.getNotifications(LISTEN_WAIT_MS);
                    if (received != null) {
                        for (val notification : received) {
                            hint(events, notification.getParameter());
                        }
                    }
                    if (System.nanoTime() - lastCheck > HEARTBEAT.toNanos()) {
                        statement.execute("SELECT 1");
                        lastCheck = System.nanoTime();
                    }
                }
            } catch (SQLException e) {
                if (closed) {
                    return;
                }
                listeningFailureLog.warn(ERROR_LISTENING_FAILED, delay.toMillis(), e.getMessage());
                if (!sleep(delay)) {
                    return;
                }
                delay = delay.multipliedBy(2).compareTo(MAX_RETRY) > 0 ? MAX_RETRY : delay.multipliedBy(2);
            }
        }
    }

    private static void hint(Events events, String pdpId) {
        if (pdpId.isEmpty()) {
            events.mayHaveMissed();
        } else {
            events.recorded(pdpId);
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

    private <T> T withConnection(SqlWork<T> work) {
        try {
            return work.perform(connection());
        } catch (SQLException e) {
            closeQuietly(connection);
            connection = null;
            throw new IllegalStateException(ERROR_DATABASE_FAILED.formatted(e.getMessage()), e);
        }
    }

    private Connection connection() throws SQLException {
        var current = connection;
        if (current == null || current.isClosed()) {
            current    = dataSource.getConnection();
            connection = current;
            current.setAutoCommit(true);
        }
        if (!schemaCreated) {
            createSchema(current);
            schemaCreated = true;
        }
        return current;
    }

    private void createSchema(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try (val statement = connection.createStatement()) {
            statement.execute(sql(PostgresSchema.CREATE));
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private void trimIfDue(Connection connection) throws SQLException {
        val now = System.nanoTime();
        if (now - nextTrim < 0) {
            return;
        }
        try (val statement = connection.prepareStatement(sql(PostgresSchema.TRIM))) {
            statement.setLong(1, retentionMillis);
            statement.executeUpdate();
        }
        nextTrim = now + TRIM_INTERVAL.toNanos();
    }

    /** Runs reads in one read-only transaction at the isolation level repeatable read. */
    private static <T> T inOnePoint(Connection connection, SqlRead<T> read) throws SQLException {
        connection.setAutoCommit(false);
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        connection.setReadOnly(true);
        try {
            val result = read.perform();
            connection.commit();
            return result;
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
            connection.setReadOnly(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        }
    }

    private Point point(Connection connection, String pdpId) throws SQLException {
        try (val statement = connection.prepareStatement(sql(PostgresSchema.POINT))) {
            statement.setString(1, pdpId);
            try (val result = statement.executeQuery()) {
                result.next();
                return new Point(result.getLong(1), result.getLong(2));
            }
        }
    }

    private RecordedTransactions recordedAfter(Connection connection, String pdpId, long sequenceNumber, Point point)
            throws SQLException {
        if (point.sequenceNumber() == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        val transactions = new ArrayList<RecordedTransaction>();
        try (val statement = connection.prepareStatement(sql(PostgresSchema.TRANSACTIONS_AFTER))) {
            statement.setString(1, pdpId);
            statement.setLong(2, sequenceNumber);
            try (val result = statement.executeQuery()) {
                var expected = sequenceNumber + 1;
                while (result.next()) {
                    val number = result.getLong(1);
                    if (number != expected) {
                        return new RecordedTransactions(List.of(), false);
                    }
                    transactions.add(new RecordedTransaction(number,
                            decodeChanges(result.getString(2), pdpId, point.nowMicros())));
                    expected++;
                }
                if (expected != point.sequenceNumber() + 1) {
                    return new RecordedTransactions(List.of(), false);
                }
            }
        }
        return new RecordedTransactions(transactions, true);
    }

    private Map<AttributeAddress, StoredValue> values(Connection connection, String pdpId,
            Set<AttributeAddress> addresses, Point point) throws SQLException {
        val ordered = List.copyOf(addresses);
        val values  = new HashMap<AttributeAddress, StoredValue>();
        ordered.forEach(address -> values.put(address, StoredValue.ABSENT));
        if (ordered.isEmpty()) {
            return values;
        }
        val requested = new ArrayList<Value>();
        ordered.forEach(address -> requested.add(AttributeEncoding.encodeAddress(address)));
        try (val statement = connection.prepareStatement(sql(PostgresSchema.VALUES))) {
            statement.setString(1, AttributeEncoding.toJson(Value.ofArray(requested)));
            statement.setString(2, pdpId);
            try (val result = statement.executeQuery()) {
                while (result.next()) {
                    val address = ordered.get((int) result.getLong(1) - 1);
                    values.put(address,
                            stored(AttributeEncoding.decodeValue(AttributeEncoding.fromJson(result.getString(2))),
                                    expiresAt(result, 3), point.nowMicros()));
                }
            }
        }
        return values;
    }

    private static @Nullable Long expiresAt(ResultSet result, int column) throws SQLException {
        val micros = result.getLong(column);
        return result.wasNull() ? null : micros;
    }

    /**
     * Decodes the record of a transaction. A later change of an address
     * decides its value. A change whose address cannot be read concerns no
     * address the repository can subscribe and is left out.
     */
    private static Map<AttributeAddress, StoredValue> decodeChanges(String json, String pdpId, long nowMicros) {
        val changes = new LinkedHashMap<AttributeAddress, StoredValue>();
        if (!(AttributeEncoding.fromJson(json) instanceof ArrayValue written)) {
            return changes;
        }
        for (val change : written) {
            if (change instanceof ObjectValue object) {
                val address = AttributeEncoding.decodeAddress(object, pdpId);
                if (address != null) {
                    changes.put(address, storedChange(object, nowMicros));
                }
            }
        }
        return changes;
    }

    private static StoredValue storedChange(ObjectValue change, long nowMicros) {
        val value = change.get(VALUE);
        if (value == null || value instanceof NullValue) {
            return StoredValue.ABSENT;
        }
        val expiresAt = change.get(EXPIRES_AT) instanceof NumberValue(var micros) ? micros.longValue() : null;
        return stored(AttributeEncoding.decodeValue(value), expiresAt, nowMicros);
    }

    private static StoredValue stored(AttributeValue value, @Nullable Long expiresAtMicros, long nowMicros) {
        return new StoredValue(value,
                expiresAtMicros == null ? null : Duration.of(expiresAtMicros - nowMicros, ChronoUnit.MICROS));
    }

    private static ArrayValue encode(List<AttributeOperation> operations) {
        val encoded = new ArrayList<Value>();
        for (val operation : operations) {
            val builder = ObjectValue.builder().putAll(AttributeEncoding.encodeAddress(operation.address()));
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                builder.put(VALUE, AttributeEncoding.encodeValue(value));
                builder.put(TIME_TO_LIVE,
                        timeToLive instanceof Limited(var duration) ? Value.of(microsRoundedUp(duration)) : Value.NULL);
            }
            case Remove ignored                              -> builder.put(VALUE, Value.NULL);
            }
            encoded.add(builder.build());
        }
        return (ArrayValue) Value.ofArray(encoded);
    }

    /** A positive time to live below one microsecond still lives one microsecond. */
    private static long microsRoundedUp(Duration duration) {
        val micros = duration.toNanos() / 1000;
        return duration.toNanos() % 1000 == 0 ? micros : micros + 1;
    }

    private String sql(String statement) {
        return withPrefix(statement, prefix);
    }

    private static void closeQuietly(@Nullable Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException ignored) {
            // The connection is given up either way.
        }
    }

    /** A point of the order of a PDP id: its sequence number and the time of the database. */
    private record Point(long sequenceNumber, long nowMicros) {}

    @FunctionalInterface
    private interface SqlWork<T> {
        T perform(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    private interface SqlRead<T> {
        T perform() throws SQLException;
    }
}
