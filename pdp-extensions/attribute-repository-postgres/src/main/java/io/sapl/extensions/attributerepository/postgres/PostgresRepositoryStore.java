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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.postgresql.PGConnection;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.RecordEncoding;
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
 * The worker of the repository uses one connection, with a limit on how long
 * a statement and a lock may take. It reads the values and the records of one
 * point of the order in one read-only transaction at the isolation level
 * repeatable read. A second connection listens to the notifications of the
 * database and turns them into hints. It checks that its connection lives at
 * an interval and connects again when it is lost. Every new connection of the
 * worker creates what is missing of the schema.
 * <p>
 * The store deletes old records and receipts at an interval, as
 * {@code <prefix>_trim} does.
 *
 * @since 5.0.0
 */
@Slf4j
public final class PostgresRepositoryStore implements RepositoryStore {

    static final String ERROR_DATABASE_FAILED        = "The PostgreSQL database of the attribute repository failed with SQL state %s.";
    static final String ERROR_INVALID_PREFIX         = "The table prefix '%s' is not a valid name. It must match %s and have at most %d characters.";
    static final String ERROR_LISTENING_FAILED       = "The attribute repository lost its notifications from PostgreSQL with SQL state {} and listens again in {} ms.";
    static final String ERROR_RETENTION_OUT_OF_RANGE = "A retention must be longer than zero and at most %d days.";
    static final String ERROR_TRIM_FAILED            = "The attribute repository failed to delete old records in PostgreSQL with SQL state {} and tries again later.";

    /** The longest prefix, so that every derived name fits the name length of PostgreSQL. */
    static final int MAX_PREFIX_LENGTH = 40;

    /** How long the database keeps the record of a transaction by default. */
    public static final Duration DEFAULT_RETENTION = Duration.ofHours(1);

    /**
     * How long the database keeps the receipt of a transaction id by default.
     * A held transaction committed again later can take effect twice.
     */
    public static final Duration DEFAULT_RECEIPT_RETENTION = Duration.ofDays(7);

    private static final Pattern  PREFIX_PATTERN    = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Duration TRIM_INTERVAL     = Duration.ofMinutes(1);
    private static final Duration HEARTBEAT         = Duration.ofSeconds(5);
    private static final int      LISTEN_WAIT_MS    = 500;
    private static final Duration FIRST_RETRY       = Duration.ofMillis(200);
    private static final Duration MAX_RETRY         = Duration.ofSeconds(10);
    private static final Duration LOG_INTERVAL      = Duration.ofMinutes(1);
    private static final int      PAGE_SIZE         = 256;
    private static final String   STATEMENT_TIMEOUT = "SET statement_timeout = '30s'";
    private static final String   LOCK_TIMEOUT      = "SET lock_timeout = '10s'";
    private static final String   RESET_TIMEOUTS    = "RESET statement_timeout; RESET lock_timeout";
    private static final int      MOST_READ_RECORDS = 4 * PAGE_SIZE;
    private static final Duration MAX_RETENTION     = Duration.ofDays(3650);

    private final DataSource        dataSource;
    private final String            prefix;
    private final long              retentionMillis;
    private final long              receiptRetentionMillis;
    private final RateLimitedLogger listeningFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger trimFailureLog      = new RateLimitedLogger(log, LOG_INTERVAL);

    /** Used by the worker of the repository only. */
    private @Nullable Connection connection;
    private long                 nextTrim = System.nanoTime();

    private volatile boolean              closed;
    private volatile @Nullable Connection listening;
    private volatile @Nullable Thread     listener;

    /**
     * A store that keeps receipts for {@link #DEFAULT_RECEIPT_RETENTION}.
     *
     * @param dataSource where the connections come from
     * @param prefix the prefix of every table and function name
     * @param retention how long the database keeps the record of a
     * transaction
     * @throws IllegalArgumentException if the prefix is not a valid name
     */
    public PostgresRepositoryStore(@NonNull DataSource dataSource,
            @NonNull String prefix,
            @NonNull Duration retention) {
        this(dataSource, prefix, retention, DEFAULT_RECEIPT_RETENTION);
    }

    /**
     * @param dataSource where the connections come from
     * @param prefix the prefix of every table and function name
     * @param retention how long the database keeps the record of a
     * transaction. An application that cannot read for longer misses records
     * and reports the current values instead
     * @param receiptRetention how long the database keeps the receipt of a
     * transaction id. A transaction held longer can take effect twice
     * @throws IllegalArgumentException if the prefix is not a valid name
     */
    public PostgresRepositoryStore(@NonNull DataSource dataSource,
            @NonNull String prefix,
            @NonNull Duration retention,
            @NonNull Duration receiptRetention) {
        if (!PREFIX_PATTERN.matcher(prefix).matches() || prefix.length() > MAX_PREFIX_LENGTH) {
            throw new IllegalArgumentException(
                    ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern(), MAX_PREFIX_LENGTH));
        }
        requirePositive(retention);
        requirePositive(receiptRetention);
        this.dataSource             = dataSource;
        this.prefix                 = prefix;
        this.retentionMillis        = retention.toMillis();
        this.receiptRetentionMillis = receiptRetention.toMillis();
    }

    private static void requirePositive(Duration retention) {
        if (retention.isNegative() || retention.isZero() || retention.compareTo(MAX_RETENTION) > 0) {
            throw new IllegalArgumentException(ERROR_RETENTION_OUT_OF_RANGE.formatted(MAX_RETENTION.toDays()));
        }
    }

    @Override
    public void watch(Events events) {
        listener = Thread.ofVirtual().name("attribute-repository-postgres-listener")
                .inheritInheritableThreadLocals(false).start(() -> listen(events));
    }

    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        return withConnection(connection -> {
            final long sequenceNumber;
            try (val statement = connection.prepareStatement(sql(PostgresSchema.COMMIT))) {
                statement.setString(1, pdpId);
                statement.setObject(2, transactionId);
                statement.setString(3, RecordEncoding.operationsText(operations));
                try (val result = statement.executeQuery()) {
                    result.next();
                    sequenceNumber = result.getLong(1);
                }
            }
            trimIfDue(connection);
            return sequenceNumber;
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
            return page(connection, pdpId, sequenceNumber, point);
        }));
    }

    @Override
    public StoreRead read(String pdpId, @Nullable Long sequenceNumber, Set<AttributeAddress> addresses) {
        return withConnection(connection -> inOnePoint(connection, () -> {
            val point        = point(connection, pdpId);
            val transactions = sequenceNumber == null ? RecordedTransactions.NONE
                    : allAfter(connection, pdpId, sequenceNumber, point);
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
        giveUp(connection);
        connection = null;
    }

    /**
     * Gives a connection of the worker back as it came, so that a pool does
     * not hand its timeouts to another user.
     */
    private static void giveUp(@Nullable Connection connection) {
        if (connection == null) {
            return;
        }
        try (val statement = connection.createStatement()) {
            statement.execute(RESET_TIMEOUTS);
        } catch (SQLException ignored) {
            // A broken connection is closed either way.
        }
        closeQuietly(connection);
    }

    private void listen(Events events) {
        var delay = FIRST_RETRY;
        while (!closed) {
            try (val listenConnection = dataSource.getConnection();
                    val statement = listenConnection.createStatement()) {
                listening = listenConnection;
                listenConnection.setAutoCommit(true);
                statement.execute("LISTEN " + sql(PostgresSchema.CHANNEL));
                try {
                    events.mayHaveMissed();
                    delay = FIRST_RETRY;
                    receive(events, listenConnection, statement);
                } finally {
                    unlisten(statement);
                }
            } catch (SQLException e) {
                if (closed) {
                    return;
                }
                listeningFailureLog.warn(ERROR_LISTENING_FAILED, e.getSQLState(), delay.toMillis());
                if (!sleep(delay)) {
                    return;
                }
                delay = delay.multipliedBy(2).compareTo(MAX_RETRY) > 0 ? MAX_RETRY : delay.multipliedBy(2);
            }
        }
    }

    private void receive(Events events, Connection listenConnection, Statement statement) throws SQLException {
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
    }

    /** Ends the listening before the connection goes back to a pool. */
    private static void unlisten(Statement statement) {
        try {
            statement.execute("UNLISTEN *");
        } catch (SQLException ignored) {
            // A broken connection is closed either way.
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

    /**
     * Runs work on the connection of the worker. A failure gives up the
     * connection and is reported by its SQL state only, since the message of
     * the database may quote attribute values.
     */
    private <T> T withConnection(SqlWork<T> work) {
        try {
            return work.perform(connection());
        } catch (SQLException e) {
            giveUp(connection);
            connection = null;
            throw new IllegalStateException(ERROR_DATABASE_FAILED.formatted(e.getSQLState()));
        }
    }

    private Connection connection() throws SQLException {
        val current = connection;
        if (current != null && !current.isClosed()) {
            return current;
        }
        val fresh = dataSource.getConnection();
        try {
            fresh.setAutoCommit(true);
            try (val statement = fresh.createStatement()) {
                statement.execute(STATEMENT_TIMEOUT);
                statement.execute(LOCK_TIMEOUT);
            }
            createSchema(fresh);
        } catch (SQLException e) {
            giveUp(fresh);
            throw e;
        }
        connection = fresh;
        return fresh;
    }

    /** Creates the tables and functions unless this version of them exists, which needs no lock. */
    private void createSchema(Connection connection) throws SQLException {
        if (schemaIsCurrent(connection)) {
            return;
        }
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

    /**
     * Deletes old records and receipts once a minute. A failure does not
     * fail what was done before. It is logged and tried again a minute later.
     */
    private boolean schemaIsCurrent(Connection connection) throws SQLException {
        try (val statement = connection.createStatement();
                val exists = statement.executeQuery(sql(PostgresSchema.CURRENT))) {
            if (!exists.next() || !exists.getBoolean(1)) {
                return false;
            }
        }
        try (val statement = connection.createStatement();
                val version = statement.executeQuery(sql(PostgresSchema.VERSION_OF))) {
            return version.next() && version.getInt(1) == PostgresSchema.VERSION;
        }
    }

    private void trimIfDue(Connection connection) {
        val now = System.nanoTime();
        if (now - nextTrim < 0) {
            return;
        }
        nextTrim = now + TRIM_INTERVAL.toNanos();
        try (val statement = connection.prepareStatement(sql(PostgresSchema.TRIM))) {
            statement.setLong(1, retentionMillis);
            statement.setLong(2, receiptRetentionMillis);
            statement.executeQuery().close();
        } catch (SQLException e) {
            trimFailureLog.warn(ERROR_TRIM_FAILED, e.getSQLState());
        }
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

    private RecordedTransactions allAfter(Connection connection, String pdpId, long sequenceNumber, Point point)
            throws SQLException {
        val all  = new ArrayList<RecordedTransaction>();
        var page = page(connection, pdpId, sequenceNumber, point);
        all.addAll(page.transactions());
        while (page.complete() && page.more() && all.size() < MOST_READ_RECORDS) {
            page = page(connection, pdpId, all.getLast().sequenceNumber(), point);
            all.addAll(page.transactions());
        }
        if (page.more()) {
            return RecordedTransactions.MISSING;
        }
        return page.complete() ? new RecordedTransactions(all, true, false) : RecordedTransactions.MISSING;
    }

    /**
     * Reads the records after a sequence number up to the point, at most one
     * page. Missing or unreadable records make the page incomplete.
     */
    private RecordedTransactions page(Connection connection, String pdpId, long sequenceNumber, Point point)
            throws SQLException {
        if (point.sequenceNumber() == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        if (point.sequenceNumber() < sequenceNumber) {
            return RecordedTransactions.MISSING;
        }
        val last         = Math.min(point.sequenceNumber(), sequenceNumber + PAGE_SIZE);
        val transactions = new ArrayList<RecordedTransaction>();
        try (val statement = connection.prepareStatement(sql(PostgresSchema.TRANSACTIONS_AFTER))) {
            statement.setString(1, pdpId);
            statement.setLong(2, sequenceNumber);
            statement.setLong(3, last);
            statement.setInt(4, PAGE_SIZE);
            try (val result = statement.executeQuery()) {
                var expected = sequenceNumber + 1;
                while (result.next()) {
                    val number  = result.getLong(1);
                    val changes = RecordEncoding.decodeChanges(result.getString(2), pdpId, point.nowMicros());
                    if (number != expected || changes == null) {
                        return RecordedTransactions.MISSING;
                    }
                    transactions.add(new RecordedTransaction(number, changes));
                    expected++;
                }
                if (expected != last + 1) {
                    return RecordedTransactions.MISSING;
                }
            }
        }
        return new RecordedTransactions(transactions, true, last < point.sequenceNumber());
    }

    private Map<AttributeAddress, StoredValue> values(Connection connection, String pdpId,
            Set<AttributeAddress> addresses, Point point) throws SQLException {
        val ordered = List.copyOf(addresses);
        val values  = new HashMap<AttributeAddress, StoredValue>();
        ordered.forEach(address -> values.put(address, StoredValue.ABSENT));
        if (ordered.isEmpty()) {
            return values;
        }
        val texts = ordered.stream().map(AttributeEncoding::addressText).toArray(String[]::new);
        try (val statement = connection.prepareStatement(sql(PostgresSchema.VALUES))) {
            statement.setArray(1, connection.createArrayOf("text", texts));
            statement.setString(2, pdpId);
            try (val result = statement.executeQuery()) {
                while (result.next()) {
                    val address = ordered.get((int) result.getLong(1) - 1);
                    values.put(address, RecordEncoding.stored(AttributeEncoding.valueFromText(result.getString(2)),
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
