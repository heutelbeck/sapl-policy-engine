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

import java.io.Serial;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.postgresql.PGConnection;

import io.sapl.api.SaplVersion;
import io.sapl.api.stream.EngineThreads;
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
import io.sapl.extensions.attributerepository.StoreFailedException;
import io.sapl.extensions.attributerepository.TransactionRefusedException;
import io.sapl.extensions.attributerepository.ValueLimit;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.experimental.StandardException;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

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

    static final String ERROR_DATABASE_FAILED     = "The PostgreSQL database of the attribute repository failed with SQL state %s.";
    static final String ERROR_LISTENING_FAILED    = "The attribute repository lost its notifications from PostgreSQL with SQL state {} and listens again in {} ms.";
    static final String ERROR_SCHEMA_NEWER        = "The tables of the attribute repository are of version %d. This version of the repository uses version %d and does not change them.";
    static final String ERROR_TRANSACTION_REFUSED = "The PostgreSQL database refuses the transaction with SQL state %s.";
    static final String ERROR_TRIM_FAILED         = "The attribute repository failed to delete old records in PostgreSQL with SQL state {} and tries again later.";

    /** How long the database keeps the record of a transaction by default. */
    public static final Duration DEFAULT_RETENTION = Duration.ofHours(1);

    /**
     * How long the database keeps the receipt of a transaction id by default.
     * A held transaction committed again later can take effect twice.
     */
    public static final Duration DEFAULT_RECEIPT_RETENTION = Duration.ofDays(7);

    private static final Duration TRIM_INTERVAL      = Duration.ofMinutes(1);
    private static final Duration HEARTBEAT          = Duration.ofSeconds(5);
    private static final int      LISTEN_WAIT_MS     = 500;
    private static final Duration FIRST_RETRY        = Duration.ofMillis(200);
    private static final Duration MAX_RETRY          = Duration.ofSeconds(10);
    private static final Duration LOG_INTERVAL       = Duration.ofMinutes(1);
    private static final int      PAGE_SIZE          = 256;
    private static final String   STATEMENT_TIMEOUT  = "SET statement_timeout = '30s'";
    private static final String   LOCK_TIMEOUT       = "SET lock_timeout = '10s'";
    private static final String   SAVE_TIMEOUTS      = "SELECT current_setting('statement_timeout'), current_setting('lock_timeout')";
    private static final String   RESTORE_TIMEOUTS   = "SELECT set_config('statement_timeout', ?, false), set_config('lock_timeout', ?, false)";
    private static final Duration LISTENER_STOP_WAIT = Duration.ofSeconds(5);

    /**
     * Half of the 256 MiB a jsonb holds at most, since the commit statement
     * reads the operations as one jsonb and builds the record from them as
     * another, which also holds the ends of the time to live.
     */
    private static final long MOST_OPERATIONS_BYTES = 128L * 1024 * 1024;

    /** The most bytes of the text of a value, which the operations of its transaction hold. */
    static final int MOST_VALUE_BYTES = Math.toIntExact(MOST_OPERATIONS_BYTES);

    private final DataSource         dataSource;
    private final PostgresStatements statements;
    private final long               retentionMillis;
    private final long               receiptRetentionMillis;
    private final RateLimitedLogger  listeningFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger  trimFailureLog      = new RateLimitedLogger(log, LOG_INTERVAL);
    private final Runnable           released;

    /** Used by the worker of the repository only. */
    private @Nullable Connection connection;
    private @Nullable Timeouts   savedTimeouts;
    private long                 nextTrim = System.nanoTime();

    /** Whether the last connection of the listener got as far as listening, so that retrying starts over. */
    private boolean                       listenedLastTime;
    private final CountDownLatch          closing = new CountDownLatch(1);
    private volatile boolean              closed;
    private volatile @Nullable Connection listening;
    private volatile @Nullable Thread     listener;

    /**
     * A store that keeps receipts for {@link #DEFAULT_RECEIPT_RETENTION}.
     *
     * @param dataSource where the connections come from. It must bound the time
     * to hand out a connection and to wait on the network, since the
     * repository waits for it
     * @param prefix the prefix of every table and function name
     * @param retention how long the database keeps the record of a
     * transaction
     * @throws InvalidSettingsException if the prefix is not a valid name or a
     * retention is not longer than zero or longer than ten years
     */
    public PostgresRepositoryStore(@NonNull DataSource dataSource,
            @NonNull String prefix,
            @NonNull Duration retention) {
        this(dataSource, prefix, retention, DEFAULT_RECEIPT_RETENTION);
    }

    /**
     * @param dataSource where the connections come from. It must bound the time
     * to hand out a connection and to wait on the network, since the
     * repository waits for it
     * @param prefix the prefix of every table and function name
     * @param retention how long the database keeps the record of a
     * transaction. An application that cannot read for longer misses records
     * and reports the current values instead
     * @param receiptRetention how long the database keeps the receipt of a
     * transaction id. A transaction held longer can take effect twice
     * @throws InvalidSettingsException if the prefix is not a valid name or a
     * retention is not longer than zero or longer than ten years
     */
    public PostgresRepositoryStore(@NonNull DataSource dataSource,
            @NonNull String prefix,
            @NonNull Duration retention,
            @NonNull Duration receiptRetention) {
        this(dataSource, PostgresStatements.forPrefix(prefix), Retention.millis(retention),
                Retention.millis(receiptRetention), () -> {});
    }

    /**
     * @param dataSource where the connections come from
     * @param statements the statements for the tables and functions of the
     * store
     * @param retentionMillis how long the database keeps the record of a
     * transaction
     * @param receiptRetentionMillis how long the database keeps the receipt
     * of a transaction
     * @param released runs once the store is closed and opens no connection
     * any more
     */
    PostgresRepositoryStore(DataSource dataSource,
            PostgresStatements statements,
            long retentionMillis,
            long receiptRetentionMillis,
            Runnable released) {
        this.dataSource             = dataSource;
        this.statements             = statements;
        this.retentionMillis        = retentionMillis;
        this.receiptRetentionMillis = receiptRetentionMillis;
        this.released               = released;
    }

    @Override
    public void watch(Events events) {
        listener = EngineThreads.virtual().name("attribute-repository-postgres-listener")
                .inheritInheritableThreadLocals(false).start(() -> listen(events));
    }

    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        return withConnection(connection -> {
            final long sequenceNumber;
            try (val statement = connection.prepareStatement(statements.commit())) {
                statement.setString(1, pdpId);
                statement.setObject(2, transactionId);
                statement.setString(3, RecordEncoding.operationsText(operations));
                try (val result = statement.executeQuery()) {
                    result.next();
                    sequenceNumber = result.getLong(1);
                }
            } catch (SQLException e) {
                if (refusesData(e)) {
                    throw new TransactionRefusedException(ERROR_TRANSACTION_REFUSED.formatted(e.getSQLState()));
                }
                throw e;
            }
            trimIfDue(connection);
            return sequenceNumber;
        });
    }

    /**
     * A transaction fits if the text of its operations, which the commit
     * statement reads as one jsonb, stays within {@value #MOST_OPERATIONS_BYTES}
     * bytes.
     */
    @Override
    public boolean fits(List<AttributeOperation> operations) {
        return ValueLimit.operationsFit(operations, MOST_OPERATIONS_BYTES);
    }

    @Override
    public void endDue(String pdpId) {
        withConnection(connection -> {
            try (val statement = connection.prepareStatement(statements.endDue())) {
                statement.setString(1, pdpId);
                statement.executeQuery().close();
            }
            trimIfDue(connection);
            return null;
        });
    }

    @Override
    public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
        return withConnection(connection -> inOnePoint(connection, () -> {
            val point = point(connection, pdpId);
            return page(connection, pdpId, sequenceNumber,
                    new Point(Math.min(point.sequenceNumber(), through), point.nowMicros()));
        }));
    }

    @Override
    public StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
        return withConnection(connection -> inOnePoint(connection, () -> {
            val point = point(connection, pdpId);
            return new StoreRead(point.sequenceNumber(), values(connection, pdpId, addresses, point));
        }));
    }

    @Override
    public SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset,
            int limit) {
        val selection = Selection.of(filter);
        return withConnection(connection -> {
            val page = new LinkedHashMap<AttributeAddress, AttributeValue>();
            try (val statement = connection.prepareStatement(statements.list(selection.conditions()))) {
                statement.setString(1, pdpId);
                val next = selection.bind(statement, 2);
                statement.setInt(next, offset);
                statement.setInt(next + 1, limit);
                try (val result = statement.executeQuery()) {
                    while (result.next()) {
                        val address = AttributeEncoding.addressFromText(result.getString(1), pdpId);
                        if (address != null) {
                            page.put(address, AttributeEncoding.valueFromText(result.getString(2)));
                        }
                    }
                }
            }
            return page;
        });
    }

    @Override
    public long count(String pdpId, AttributeFilter filter) {
        val selection = Selection.of(filter);
        return withConnection(connection -> {
            try (val statement = connection.prepareStatement(statements.count(selection.conditions()))) {
                statement.setString(1, pdpId);
                selection.bind(statement, 2);
                try (val result = statement.executeQuery()) {
                    result.next();
                    return result.getLong(1);
                }
            }
        });
    }

    /**
     * Lets the listener end its listening and give its connection back
     * itself, waiting a bounded time. A listener that does not finish in time
     * has its connection discarded, so that its listening cannot reach the
     * next user of a pooled connection.
     */
    @Override
    public void close() {
        closed = true;
        closing.countDown();
        val thread = listener;
        if (thread != null) {
            try {
                if (!thread.join(LISTENER_STOP_WAIT)) {
                    discard(listening);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                discard(listening);
            }
        }
        giveUp(connection, savedTimeouts);
        connection = null;
        released.run();
    }

    /**
     * Gives a connection of the worker back with the timeouts it came with,
     * so that a pool does not hand ours to another user. A connection whose
     * timeouts cannot be restored is discarded.
     */
    private void giveUp(@Nullable Connection given, @Nullable Timeouts timeouts) {
        if (given == null) {
            return;
        }
        if (timeouts != null) {
            try (val statement = given.prepareStatement(RESTORE_TIMEOUTS)) {
                statement.setString(1, timeouts.statement());
                statement.setString(2, timeouts.lock());
                statement.executeQuery().close();
            } catch (SQLException e) {
                discard(given);
                return;
            }
        }
        closeQuietly(given);
    }

    private void listen(Events events) {
        var delay = FIRST_RETRY;
        while (!closed) {
            try {
                listenOnce(events, dataSource.getConnection());
            } catch (SQLException e) {
                if (closed) {
                    return;
                }
                if (listenedLastTime) {
                    delay = FIRST_RETRY;
                }
                listeningFailureLog.warn(ERROR_LISTENING_FAILED, e.getSQLState(), delay.toMillis());
                if (!waitUnlessClosing(delay)) {
                    return;
                }
                delay = delay.multipliedBy(2).compareTo(MAX_RETRY) > 0 ? MAX_RETRY : delay.multipliedBy(2);
            }
        }
    }

    /**
     * Listens on a connection until it fails or the store closes. Gives the
     * connection back as it came: listening only if it listened before and
     * with its own auto-commit. A connection that cannot be brought back so is
     * discarded.
     */
    private void listenOnce(Events events, Connection listenConnection) throws SQLException {
        listenedLastTime = false;
        var restored = false;
        try (val statement = listenConnection.createStatement()) {
            listening = listenConnection;
            val autoCommit       = listenConnection.getAutoCommit();
            val alreadyListening = listensAlready(statement);
            listenConnection.setAutoCommit(true);
            if (!alreadyListening) {
                statement.execute(statements.listen());
            }
            listenedLastTime = true;
            try {
                events.mayHaveMissed();
                receive(events, listenConnection, statement);
            } finally {
                restored = (alreadyListening || unlisten(statement)) && restoreAutoCommit(listenConnection, autoCommit);
            }
        } finally {
            if (restored) {
                closeQuietly(listenConnection);
            } else {
                discard(listenConnection);
            }
        }
    }

    private boolean listensAlready(Statement statement) throws SQLException {
        try (val channels = statement.executeQuery("SELECT pg_listening_channels()")) {
            while (channels.next()) {
                if (statements.channel().equals(channels.getString(1))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean restoreAutoCommit(Connection given, boolean autoCommit) {
        try {
            given.setAutoCommit(autoCommit);
            return true;
        } catch (SQLException e) {
            return false;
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

    /**
     * Ends its own listening before the connection goes back to a pool.
     *
     * @return whether it ended
     */
    private boolean unlisten(Statement statement) {
        try {
            statement.execute(statements.unlisten());
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private static void hint(Events events, String pdpId) {
        if (pdpId.isEmpty()) {
            events.mayHaveMissed();
        } else {
            events.recorded(pdpId);
        }
    }

    /**
     * Waits before the listener tries again. Closing ends the wait without an
     * interrupt, since an interrupt of a virtual thread that reads from a
     * socket closes the socket, and with it a pooled connection.
     *
     * @return false if the store closes
     */
    private boolean waitUnlessClosing(Duration delay) {
        try {
            return !closing.await(delay.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Tells whether the database refuses the data of a statement, so that
     * running it again never succeeds: a data exception (class 22) or a
     * program limit (class 54), such as an index row that is too large.
     */
    private static boolean refusesData(SQLException e) {
        val state = e.getSQLState();
        return state != null && (state.startsWith("22") || state.startsWith("54"));
    }

    /**
     * Runs work on the connection of the worker. A failure gives up the
     * connection. A failure of the database is reported by its SQL state only,
     * since the message of the database may quote attribute values. A failure
     * the store finds itself is reported with its own message.
     */
    private <T> T withConnection(SqlWork<T> work) {
        try {
            return work.perform(connection());
        } catch (SQLException e) {
            giveUp(connection, savedTimeouts);
            connection = null;
            throw new StoreFailedException(reasonOf(e));
        }
    }

    private static String reasonOf(SQLException e) {
        if (e instanceof SchemaNewerException) {
            return e.getMessage();
        }
        return ERROR_DATABASE_FAILED.formatted(e.getSQLState());
    }

    private Connection connection() throws SQLException {
        val current = connection;
        if (current != null && !current.isClosed()) {
            return current;
        }
        val      fresh    = dataSource.getConnection();
        Timeouts timeouts = null;
        try {
            fresh.setAutoCommit(true);
            try (val statement = fresh.createStatement()) {
                try (val saved = statement.executeQuery(SAVE_TIMEOUTS)) {
                    saved.next();
                    timeouts = new Timeouts(saved.getString(1), saved.getString(2));
                }
                statement.execute(STATEMENT_TIMEOUT);
                statement.execute(LOCK_TIMEOUT);
            }
            createSchema(fresh);
        } catch (SQLException e) {
            giveUp(fresh, timeouts);
            throw e;
        }
        connection    = fresh;
        savedTimeouts = timeouts;
        return fresh;
    }

    /**
     * Creates the tables and functions unless this version of them exists. The
     * check holds the lock of the schema shared, so that no application changes
     * the schema between reading its version and its parts. Creating holds the
     * lock alone and checks again first, so that a schema another application
     * just completed is not changed again. That check runs in a transaction
     * begun after the lock was granted, because a transaction keeps seeing a
     * function as missing that it once looked up as missing.
     */
    private void createSchema(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try {
            run(connection, statements.sharedLock());
            val current = schemaIsCurrent(connection);
            connection.commit();
            if (!current) {
                createSchemaAlone(connection);
            }
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private void createSchemaAlone(Connection connection) throws SQLException {
        run(connection, statements.lockAlone());
        connection.commit();
        try {
            if (!schemaIsCurrent(connection)) {
                run(connection, statements.create());
            }
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            run(connection, statements.unlockAlone());
            connection.commit();
        }
    }

    private static void run(Connection connection, String sql) throws SQLException {
        try (val statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * @return true if every table and function exists in this version
     * @throws SQLException if they are of a newer version, which this version
     * must not replace
     */
    private boolean schemaIsCurrent(Connection connection) throws SQLException {
        if (!queryBoolean(connection, statements.hasVersion())) {
            return false;
        }
        final int version;
        try (val statement = connection.createStatement();
                val result = statement.executeQuery(statements.versionOf())) {
            result.next();
            version = result.getInt(1);
        }
        if (version > PostgresSchema.VERSION) {
            throw new SchemaNewerException(ERROR_SCHEMA_NEWER.formatted(version, PostgresSchema.VERSION));
        }
        return version == PostgresSchema.VERSION && queryBoolean(connection, statements.complete());
    }

    private static boolean queryBoolean(Connection connection, String query) throws SQLException {
        try (val statement = connection.createStatement(); val result = statement.executeQuery(query)) {
            return result.next() && result.getBoolean(1);
        }
    }

    /**
     * Deletes old records and receipts once a minute. A failure does not
     * fail what was done before. It is logged and tried again a minute later.
     */
    private void trimIfDue(Connection connection) {
        val now = System.nanoTime();
        if (now - nextTrim < 0) {
            return;
        }
        nextTrim = now + TRIM_INTERVAL.toNanos();
        try (val statement = connection.prepareStatement(statements.trim())) {
            statement.setLong(1, retentionMillis);
            statement.setLong(2, receiptRetentionMillis);
            statement.executeQuery().close();
        } catch (SQLException e) {
            trimFailureLog.warn(ERROR_TRIM_FAILED, e.getSQLState());
        }
    }

    /** Runs reads in one read-only transaction at the isolation level repeatable read. */
    private static <T> T inOnePoint(Connection connection, SqlRead<T> read) throws SQLException {
        val isolation = connection.getTransactionIsolation();
        val readOnly  = connection.isReadOnly();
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
            connection.setReadOnly(readOnly);
            connection.setTransactionIsolation(isolation);
        }
    }

    private Point point(Connection connection, String pdpId) throws SQLException {
        try (val statement = connection.prepareStatement(statements.point())) {
            statement.setString(1, pdpId);
            try (val result = statement.executeQuery()) {
                result.next();
                return new Point(result.getLong(1), result.getLong(2));
            }
        }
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
        try (val statement = connection.prepareStatement(statements.transactionsAfter())) {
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
        try (val statement = connection.prepareStatement(statements.values())) {
            statement.setArray(1, connection.createArrayOf("text", texts));
            statement.setString(2, pdpId);
            try (val result = statement.executeQuery()) {
                while (result.next()) {
                    val address = ordered.get((int) result.getLong(1) - 1);
                    values.put(address, storedValue(result, point));
                }
            }
        }
        return values;
    }

    /**
     * Reads a row of the values statement. The statement tells the end of a
     * time to live in microseconds only where they fit its number. A time to
     * live that ends beyond that, or never, cannot be told and makes the value
     * of its address a malformed stored value.
     */
    private static StoredValue storedValue(ResultSet result, Point point) throws SQLException {
        val value = AttributeEncoding.valueFromText(result.getString(2));
        if (!result.getBoolean(3)) {
            return RecordEncoding.stored(value, null, point.nowMicros());
        }
        val expiresAtMicros = result.getLong(4);
        if (result.wasNull()) {
            return RecordEncoding.MALFORMED;
        }
        return RecordEncoding.stored(value, expiresAtMicros, point.nowMicros());
    }

    /**
     * Ends the session of a connection, so that a pool cannot hand it to
     * another user in the state it is in.
     */
    private static void discard(@Nullable Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            closeQuietly(connection);
        }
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

    /** The timeouts a connection came with. */
    private record Timeouts(String statement, String lock) {}

    /**
     * The tables are of a newer version than this store uses. The store words
     * the message itself, so it quotes no attribute value.
     */
    @StandardException
    private static final class SchemaNewerException extends SQLException {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;
    }

    /**
     * The conditions of a filter on the parts of an address and their
     * parameters in order.
     */
    private record Selection(List<FilterCondition> conditions, List<Object> parameters) {

        static Selection of(AttributeFilter filter) {
            val conditions = new ArrayList<FilterCondition>();
            val parameters = new ArrayList<Object>();
            switch (filter.name()) {
            case NameCondition.Any ignored            -> {
                // Every name.
            }
            case NameCondition.Exactly(var name)      -> {
                conditions.add(FilterCondition.NAME_IS);
                parameters.add(name);
            }
            case NameCondition.InLibrary(var library) -> {
                // The names of a library lie from "library." to before "library/",
                // since '/' follows '.' and a name holds neither.
                conditions.add(FilterCondition.NAME_FROM_TO);
                parameters.add(library + ".");
                parameters.add(library + "/");
            }
            }
            switch (filter.entity()) {
            case EntityCondition.Any ignored         -> {
                // Every entity and none.
            }
            case EntityCondition.Environment ignored -> conditions.add(FilterCondition.NO_ENTITY);
            case EntityCondition.EqualTo(var entity) -> {
                conditions.add(FilterCondition.ENTITY_IS);
                parameters.add(AttributeEncoding.partText(entity));
            }
            }
            filter.arguments().forEach((position, argument) -> {
                conditions.add(FilterCondition.ARGUMENT_IS);
                parameters.add(position);
                parameters.add(AttributeEncoding.partText(argument));
            });
            if (filter.argumentCount() != null) {
                conditions.add(FilterCondition.ARGUMENT_COUNT_IS);
                parameters.add(filter.argumentCount());
            }
            return new Selection(conditions, parameters);
        }

        /** Binds the parameters from the given index on and returns the next index. */
        int bind(PreparedStatement statement, int first) throws SQLException {
            var index = first;
            for (val parameter : parameters) {
                statement.setObject(index++, parameter);
            }
            return index;
        }
    }
}
