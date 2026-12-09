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

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import java.io.Serial;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import com.github.valfirst.slf4jtest.TestLoggerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.AttributeRepositoryContractTests;
import io.sapl.extensions.attributerepository.ContractRecorder;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.StoreFailedException;
import lombok.SneakyThrows;
import lombok.val;

@Testcontainers
@DisplayName("Persistent attribute repository on PostgreSQL")
class PostgresRepositoryIT extends AttributeRepositoryContractTests {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6");

    private static final AtomicInteger INSTANCES = new AtomicInteger();

    private final String                                     prefix      = "test_" + INSTANCES.incrementAndGet();
    private final Map<RepositoryStore, SwitchableDataSource> dataSources = new ConcurrentHashMap<>();

    @Test
    @DisplayName("A transaction too large for a jsonb of PostgreSQL is rejected at once, changes nothing, and the next transaction takes effect")
    void whenTransactionTooLargeForJsonbThenRejectedAndNextApplied() {
        // Each value is within the value limit, so the limit of PostgreSQL decides.
        val writer    = applicationWithMaxValueBytes(ContractRecorder.recording(),
                PostgresRepositoryStore.MOST_VALUE_BYTES).repository();
        val tooLarge  = new CompletableFuture<PublishResult>();
        val next      = new CompletableFuture<PublishResult>();
        val longest   = Value.of("x".repeat(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS.getMaxStringLength()));
        val addresses = Stream.of("a", "b", "c").map(name -> address("test.huge_" + name)).toList();

        writer.publish(Transaction.of(PDP_ID,
                addresses.stream().map(address -> new Put(address, longest)).toArray(AttributeOperation[]::new)),
                tooLarge::complete);
        writer.publish(Transaction.of(PDP_ID, new Put(B, Value.of(1))), next::complete);

        assertThat(tooLarge).isCompletedWithValue(new Rejected(TOO_LARGE));
        assertThat(next).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(addresses.getFirst(), B))
                .isEqualTo(Map.of(addresses.getFirst(), ABSENT, B, present(1)));
    }

    @Override
    protected RepositoryStore newStore() {
        val dataSource = dataSourceFor();
        val store      = new PostgresRepositoryStore(dataSource, prefix, PostgresRepositoryStore.DEFAULT_RETENTION);
        dataSources.put(store, dataSource);
        return store;
    }

    private SwitchableDataSource dataSourceFor() {
        val dataSource = new SwitchableDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        dataSource.setApplicationName(prefix + "_" + INSTANCES.incrementAndGet());
        dataSource.setSocketTimeout(10);
        return dataSource;
    }

    @Override
    @SneakyThrows
    protected void commitWithoutHint(String pdpId, AttributeOperation... operations) {
        try (val connection = adminConnection()) {
            connection.setAutoCommit(false);
            val sequenceNumber = queryLong(connection, "SELECT {p}_lock(?) + 1", pdpId);
            val changes        = new ArrayList<ObjectValue>();
            for (val operation : operations) {
                val put     = (Put) operation;
                val address = AttributeEncoding.addressText(put.address());
                val value   = AttributeEncoding.valueText(put.value());
                try (val statement = connection.prepareStatement(sql("""
                        INSERT INTO {p}_values (pdp_id, address_hash, address, value, expires_at, sequence_number)
                        VALUES (?, {p}_address_hash(?), ?, ?, NULL, ?)
                        ON CONFLICT ON CONSTRAINT {p}_values_address DO UPDATE SET value = EXCLUDED.value,
                            expires_at = NULL, sequence_number = EXCLUDED.sequence_number
                        """))) {
                    statement.setString(1, pdpId);
                    statement.setString(2, address);
                    statement.setString(3, address);
                    statement.setString(4, value);
                    statement.setLong(5, sequenceNumber);
                    statement.executeUpdate();
                }
                changes.add(RecordEncoding.change(address, put.value(), null));
            }
            try (val statement = connection.prepareStatement(sql("""
                    UPDATE {p}_sequence_numbers SET sequence_number = ? WHERE pdp_id = ?;
                    INSERT INTO {p}_transactions (pdp_id, sequence_number, recorded_at, changes)
                    VALUES (?, ?, clock_timestamp(), ?::jsonb)
                    """))) {
                statement.setLong(1, sequenceNumber);
                statement.setString(2, pdpId);
                statement.setString(3, pdpId);
                statement.setLong(4, sequenceNumber);
                statement.setString(5, RecordEncoding.jsonArray(changes));
                statement.execute();
            }
            connection.commit();
        }
    }

    @Override
    protected void loseRecords(String pdpId) {
        execute("DELETE FROM {p}_transactions WHERE pdp_id = '" + pdpId + "'");
    }

    @Override
    protected void setReachable(RepositoryStore store, boolean reachable) {
        val dataSource = dataSources.get(store);
        dataSource.reachable.set(reachable);
        if (!reachable) {
            execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = '"
                    + dataSource.getApplicationName() + "'");
        }
    }

    /** Drops every table and function of the prefix, also those a test created itself. */
    @Override
    protected void removeWhatTheTestLeft() {
        execute("""
                DO $$
                DECLARE
                    v_object record;
                BEGIN
                    FOR v_object IN SELECT tablename FROM pg_tables
                            WHERE schemaname = 'public' AND starts_with(tablename, '{p}_') LOOP
                        EXECUTE format('DROP TABLE IF EXISTS public.%I CASCADE', v_object.tablename);
                    END LOOP;
                    FOR v_object IN SELECT p.oid::regprocedure::text AS signature FROM pg_proc p
                            JOIN pg_namespace n ON n.oid = p.pronamespace
                            WHERE n.nspname = 'public' AND starts_with(p.proname, '{p}_') LOOP
                        EXECUTE format('DROP FUNCTION IF EXISTS %s CASCADE', v_object.signature);
                    END LOOP;
                END $$
                """);
    }

    @Test
    @DisplayName("A writer outside SAPL that commits through the function of the schema reaches subscribers")
    void whenOutsideWriterCommitsThroughFunctionThenSubscriberSeesIt() {
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A);
        val operations = RecordEncoding.jsonArray(
                List.of(ObjectValue.builder().put(RecordEncoding.ADDRESS, Value.of(AttributeEncoding.addressText(A)))
                        .put(RecordEncoding.VALUE, Value.of(AttributeEncoding.valueText(Value.ofJson("""
                                {"level": 3}""")))).build()));
        execute("SELECT {p}_commit('" + PDP_ID + "', NULL, '" + operations + "')");
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().changesOf(A)).containsExactly(new Present(Value.ofJson("""
                {"level": 3}""")));
    }

    @Test
    @DisplayName("A job without any application ends due values with a record, as pg_cron would")
    void whenDueValuesEndedWithoutApplicationThenRowsGoneAndRecorded() {
        val writer = application(ContractRecorder.recording());
        writer.publish(new Put(A, Value.of(1), new Limited(Duration.ofMillis(200))), new Put(B, Value.of(2)));
        writer.repository().close();
        await().pollDelay(Duration.ofMillis(400)).atMost(WAIT).until(() -> true);
        execute("SELECT {p}_end_due_everywhere()");
        assertThat(count("SELECT count(*) FROM {p}_values")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM {p}_transactions")).isEqualTo(2);
        assertThat(application(ContractRecorder.recording()).subscribe(A, B))
                .isEqualTo(Map.of(A, ABSENT, B, present(2)));
    }

    @Test
    @DisplayName("A transaction id committed before is not committed again")
    void whenSameTransactionIdCommittedTwiceThenOneEffect() {
        val store = newStore();
        try {
            val id     = UUID.randomUUID();
            val first  = store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))));
            val second = store.commit(id, PDP_ID, List.of(new Remove(A)));
            assertThat(second).isEqualTo(first);
            assertThat(count("SELECT count(*) FROM {p}_values")).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("Several applications that start at once create the schema once")
    void whenSeveralApplicationsStartAtOnceThenSchemaCreated() {
        val applications = new ArrayList<Application>();
        for (var i = 0; i < 4; i++) {
            applications.add(application(ContractRecorder.recording()));
        }
        val threads = applications.stream().map(application -> Thread.ofVirtual().start(() -> application.subscribe(A)))
                .toList();
        threads.forEach(PostgresRepositoryIT::join);
        assertThat(applications).allSatisfy(application -> assertThat(application.recorder().told()).hasSize(1).first()
                .isEqualTo(new ContractRecorder.Answer(Map.of(A, ABSENT))));
    }

    @Test
    @DisplayName("A transaction id is not committed again after its record was trimmed and another writer wrote")
    void whenRecordTrimmedThenTransactionIdStillNotCommittedAgain() {
        val store = newStore();
        try {
            val id    = UUID.randomUUID();
            val first = store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))));
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(2))));
            execute("DELETE FROM {p}_transactions");
            assertThat(store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(first);
            assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, present(2)));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("Two sessions that commit one transaction id at once both get its sequence number")
    void whenSameTransactionIdCommittedConcurrentlyThenBothGetOneSequenceNumber() throws SQLException {
        val id         = UUID.randomUUID();
        val operations = operationsText(A, Value.of(1));
        application(ContractRecorder.recording()).subscribe(B);
        try (val first = adminConnection(); val second = adminConnection()) {
            first.setAutoCommit(false);
            val firstNumber = commitThrough(first, id, operations);
            val secondCall  = Thread.ofVirtual().start(() -> commitThroughQuietly(second, id, operations));
            await().pollDelay(Duration.ofMillis(200)).atMost(WAIT).until(() -> true);
            first.commit();
            join(secondCall);
            assertThat(secondResult.get()).isEqualTo(firstNumber);
            assertThat(count("SELECT count(*) FROM {p}_transactions")).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Two sweeps at once that find the same due value record its end once")
    void whenTwoSweepsAtOnceThenOneRecord() throws SQLException {
        val writer = newStore();
        try {
            writer.commit(UUID.randomUUID(), PDP_ID,
                    List.of(new Put(A, Value.of(1), new Limited(Duration.ofMillis(1)))));
        } finally {
            writer.close();
        }
        await().pollDelay(Duration.ofMillis(50)).atMost(WAIT).until(() -> true);
        try (val first = adminConnection(); val second = adminConnection()) {
            first.setAutoCommit(false);
            try (val statement = first.createStatement()) {
                statement.execute(sql("SELECT {p}_end_due('" + PDP_ID + "')"));
            }
            val secondSweep = CompletableFuture
                    .runAsync(() -> executeQuietly(second, "SELECT {p}_end_due('" + PDP_ID + "')"));
            await().pollDelay(Duration.ofMillis(200)).atMost(WAIT).until(() -> true);
            first.commit();
            assertThat(secondSweep).succeedsWithin(WAIT);
        }
        assertThat(count("SELECT count(*) FROM {p}_transactions WHERE changes = '[]'::jsonb")).isZero();
        assertThat(count("SELECT max(sequence_number) FROM {p}_sequence_numbers")).isEqualTo(2);
    }

    @Test
    @DisplayName("After the database lost its schema an application connects again and creates it")
    void whenSchemaDroppedThenCreatedAgainOnReconnect() {
        val application = application(ContractRecorder.recording());
        application.publish(new Put(A, Value.of(1)));
        setReachable(application.store(), false);
        execute("""
                DROP TABLE {p}_values, {p}_sequence_numbers, {p}_transactions, {p}_receipts CASCADE
                """);
        setReachable(application.store(), true);
        await().atMost(WAIT).until(() -> application.publish(new Put(B, Value.of(2))) == APPLIED);
        assertThat(application.subscribe(A, B)).isEqualTo(Map.of(A, ABSENT, B, present(2)));
    }

    @Test
    @DisplayName("A transaction the database refuses for its data is rejected and does not hold up the next one")
    void whenDatabaseRefusesTransactionThenRejectedAndNextApplied() {
        val application = application(ContractRecorder.recording());
        application.subscribe(B);
        execute("""
                CREATE FUNCTION {p}_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.address LIKE '%sapl.refused%' THEN
                        RAISE EXCEPTION 'Refused.' USING ERRCODE = '22023';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER {p}_refuse BEFORE INSERT ON {p}_values FOR EACH ROW EXECUTE FUNCTION {p}_refuse();
                """);

        assertThat(application.publish(new Put(address("sapl.refused"), Value.of(1)))).isEqualTo(new Rejected(REFUSED));
        assertThat(application.publish(new Put(B, Value.of(2)))).isEqualTo(APPLIED);
    }

    @ParameterizedTest(name = "{0} microseconds")
    @ValueSource(longs = { 0, -1, 12_623_040_000_000_001L })
    @DisplayName("The commit function refuses a time to live of zero, below zero or over 100 years")
    void whenTimeToLiveOutOfRangeThenCommitRefused(long micros) {
        application(ContractRecorder.recording()).subscribe(B);
        val operations = RecordEncoding.jsonArray(
                List.of(ObjectValue.builder().put(RecordEncoding.ADDRESS, Value.of(AttributeEncoding.addressText(A)))
                        .put(RecordEncoding.VALUE, Value.of(AttributeEncoding.valueText(Value.of(1))))
                        .put(RecordEncoding.TIME_TO_LIVE, Value.of(micros)).build()));
        assertThatThrownBy(() -> execute("SELECT {p}_commit('" + PDP_ID + "', NULL, '" + operations + "')"))
                .isInstanceOf(SQLException.class);
    }

    @Test
    @DisplayName("A new application does not wait for a writer that holds a lock, since the schema exists")
    void whenWriterHoldsLockThenNewApplicationStillAnswers() throws SQLException {
        val writer = application(ContractRecorder.recording());
        writer.publish(new Put(A, Value.of(1)));
        try (val holding = adminConnection()) {
            holding.setAutoCommit(false);
            try (val statement = holding.createStatement()) {
                statement.execute(sql("UPDATE {p}_values SET value = value WHERE pdp_id = '" + PDP_ID + "'"));
            }
            val started = System.nanoTime();
            val other   = new AttributeAddress(null, "test.other", List.of());
            assertThat(application(ContractRecorder.recording()).subscribe(OTHER_PDP_ID, other))
                    .isEqualTo(Map.of(other, ABSENT));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            holding.rollback();
        }
    }

    @Test
    @DisplayName("A commit succeeds while another session holds an old record that is due for deletion")
    void whenOldRecordLockedThenCommitStillSucceeds() throws SQLException {
        try (val store = new PostgresRepositoryStore(dataSourceFor(), prefix,
                PostgresRepositoryStore.DEFAULT_RETENTION)) {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            try (val holding = adminConnection()) {
                holding.setAutoCommit(false);
                try (val statement = holding.createStatement()) {
                    assertThat(statement.executeQuery(sql("SELECT * FROM {p}_transactions FOR UPDATE")).next())
                            .isTrue();
                }
                await().pollDelay(Duration.ofMillis(20)).atMost(WAIT).until(() -> true);
                try (val fresh = new PostgresRepositoryStore(dataSourceFor(), prefix, Duration.ofMillis(1))) {
                    val started = System.nanoTime();
                    assertThat(fresh.commit(UUID.randomUUID(), OTHER_PDP_ID, List.of(new Put(B, Value.of(2)))))
                            .isEqualTo(1);
                    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
                }
                holding.rollback();
            }
        }
    }

    @Test
    @DisplayName("A missing function is created again although the version of the tables is current")
    void whenFunctionMissingThenCreatedAgain() {
        application(ContractRecorder.recording()).subscribe(B);
        execute("DROP FUNCTION {p}_commit(text, uuid, jsonb)");
        val store = newStore();
        try {
            assertThat(store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A schema another application completes while this one waits to create it is not changed again")
    void whenSchemaCompletedWhileWaitingThenNotChangedAgain() throws Exception {
        application(ContractRecorder.recording()).publish(new Put(A, Value.of(1)));
        final String definition;
        try (val reading = adminConnection();
                val statement = reading.createStatement();
                val result = statement
                        .executeQuery(sql("SELECT pg_get_functiondef('{p}_trim(interval, interval)'::regprocedure)"))) {
            result.next();
            definition = result.getString(1);
        }
        execute("DROP FUNCTION {p}_trim(interval, interval)");
        try (val checking = adminConnection(); val writing = adminConnection()) {
            checking.setAutoCommit(false);
            try (val statement = checking.createStatement()) {
                statement.execute(sql(PostgresSchema.SHARED_LOCK));
            }
            val store  = newStore();
            val commit = CompletableFuture
                    .supplyAsync(() -> store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(B, Value.of(2)))));
            try {
                await().atMost(WAIT).until(() -> waitsForExclusiveSchemaLock());
                execute(definition);
                writing.setAutoCommit(false);
                try (val statement = writing.createStatement()) {
                    statement.execute(sql("UPDATE {p}_values SET value = value"));
                }
                checking.commit();
                assertThat(commit).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(2L);
            } finally {
                writing.rollback();
                store.close();
            }
        }
    }

    private boolean waitsForExclusiveSchemaLock() throws SQLException {
        try (val connection = adminConnection();
                val statement = connection.createStatement();
                val result = statement.executeQuery(
                        "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND mode = 'ExclusiveLock' AND NOT granted")) {
            return result.next() && result.getLong(1) > 0;
        }
    }

    @Test
    @DisplayName("Tables of a newer version are refused and left as they are")
    void whenSchemaNewerThenRefusedAndKept() {
        application(ContractRecorder.recording()).subscribe(B);
        execute("CREATE OR REPLACE FUNCTION {p}_schema_version() RETURNS integer LANGUAGE sql IMMUTABLE AS $f$ SELECT "
                + (PostgresSchema.VERSION + 1) + " $f$");
        val store = newStore();
        try {
            val operations = List.<AttributeOperation>of(new Put(A, Value.of(1)));
            val commitId   = UUID.randomUUID();
            assertThatThrownBy(() -> store.commit(commitId, PDP_ID, operations))
                    .isInstanceOf(StoreFailedException.class).hasMessage(PostgresRepositoryStore.ERROR_SCHEMA_NEWER
                            .formatted(PostgresSchema.VERSION + 1, PostgresSchema.VERSION));
        } finally {
            store.close();
        }
        assertThat(count("SELECT {p}_schema_version()")).isEqualTo(PostgresSchema.VERSION + 1);
    }

    @Test
    @DisplayName("An operator learns both versions when the tables are of a newer version")
    void whenSchemaNewerThenOperatorLearnsBothVersions() {
        application(ContractRecorder.recording()).subscribe(B);
        execute("CREATE OR REPLACE FUNCTION {p}_schema_version() RETURNS integer LANGUAGE sql IMMUTABLE AS $f$ SELECT "
                + (PostgresSchema.VERSION + 1) + " $f$");
        val bothVersions = PostgresRepositoryStore.ERROR_SCHEMA_NEWER.formatted(PostgresSchema.VERSION + 1,
                PostgresSchema.VERSION);
        TestLoggerFactory.clearAll();

        application(ContractRecorder.recording()).subscribe(A);
        val       store      = newStore();
        val       operations = List.<AttributeOperation>of(new Put(A, Value.of(1)));
        val       commitId   = UUID.randomUUID();
        Throwable refusal;
        try {
            refusal = catchThrowable(() -> store.commit(commitId, PDP_ID, operations));
        } finally {
            store.close();
        }

        assertThat(toldToOperator(refusal)).anySatisfy(text -> assertThat(text).contains(bothVersions));
    }

    /**
     * What an operator can read: the messages of a failure and of its causes,
     * and everything the repository and its store logged with what they logged
     * as a failure.
     */
    private static List<String> toldToOperator(Throwable failure) {
        val told = new ArrayList<String>();
        addMessages(failure, told);
        for (val event : TestLoggerFactory.getAllLoggingEvents()) {
            if (event.getCreatingLogger().getName().startsWith("io.sapl")) {
                told.add(event.getFormattedMessage());
                event.getThrowable().ifPresent(logged -> addMessages(logged, told));
            }
        }
        return told;
    }

    private static void addMessages(Throwable failure, List<String> told) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            told.add(String.valueOf(cause.getMessage()));
        }
    }

    @ParameterizedTest(name = "expires_at {0}")
    @ValueSource(strings = { "infinity", "294276-12-31 00:00:00+00" })
    @DisplayName("A value whose time to live ends later than the store can tell does not make other addresses unavailable")
    void whenTimeToLiveEndsLaterThanStoreCanTellThenOtherAddressesStayAvailable(String expiresAt) {
        val application = application(ContractRecorder.recording());
        application.publish(new Put(A, Value.of(1), new Limited(Duration.ofHours(1))), new Put(B, Value.of(2)));
        execute("UPDATE {p}_values SET expires_at = '" + expiresAt + "' WHERE expires_at IS NOT NULL");
        application.subscribe(B);

        application.subscribe(A);

        assertThat(application).satisfies(a -> assertThat(a.recorder().changesOf(B)).isEmpty(),
                a -> assertThat(a.repository().get(PDP_ID, B)).isEqualTo(present(2)));
    }

    @ParameterizedTest(name = "expires_at {0}")
    @ValueSource(strings = { "infinity", "294276-12-31 00:00:00+00" })
    @DisplayName("A value whose time to live ends later than the store can tell is a malformed stored value")
    void whenTimeToLiveEndsLaterThanStoreCanTellThenValueIsMalformed(String expiresAt) {
        val application = application(ContractRecorder.recording());
        application.publish(new Put(A, Value.of(1), new Limited(Duration.ofHours(1))));
        execute("UPDATE {p}_values SET expires_at = '" + expiresAt + "' WHERE expires_at IS NOT NULL");

        assertThat(application.subscribe(A)).isEqualTo(Map.of(A, AttributeEncoding.MALFORMED));
    }

    @Test
    @DisplayName("A connection goes back with the timeouts and isolation it came with")
    void whenStoreClosedThenConnectionKeepsItsOwnTimeouts() throws SQLException {
        try (val physical = adminConnection()) {
            try (val statement = physical.createStatement()) {
                statement.execute("SET statement_timeout = '4s'; SET lock_timeout = '2s'");
            }
            physical.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            val store = new PostgresRepositoryStore(new SingleConnection(physical), prefix,
                    PostgresRepositoryStore.DEFAULT_RETENTION);
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            store.read(PDP_ID, Set.of(A));
            store.close();
            assertThat(physical.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_SERIALIZABLE);
            try (val statement = physical.createStatement();
                    val result = statement.executeQuery(
                            "SELECT current_setting('statement_timeout'), current_setting('lock_timeout')")) {
                result.next();
                assertThat(List.of(result.getString(1), result.getString(2))).containsExactly("4s", "2s");
            }
        }
    }

    @Test
    @DisplayName("A connection that listened to the channel before still listens to it after the store closed")
    void whenConnectionListenedBeforeThenStillListensAfterClose() throws SQLException {
        try (val physical = adminConnection()) {
            try (val statement = physical.createStatement()) {
                statement.execute(sql("LISTEN {p}_transactions"));
            }
            val store     = new PostgresRepositoryStore(new SingleConnection(physical), prefix,
                    PostgresRepositoryStore.DEFAULT_RETENTION);
            val listening = new CountDownLatch(1);
            store.watch(new RepositoryStore.Events() {
                @Override
                public void recorded(String pdpId) {
                    // Hints are not looked at here.
                }

                @Override
                public void mayHaveMissed() {
                    listening.countDown();
                }
            });
            assertThat(awaitLatch(listening)).isTrue();
            store.close();
            try (val statement = physical.createStatement();
                    val result = statement.executeQuery("SELECT pg_listening_channels()")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo(sql("{p}_transactions"));
            }
        }
    }

    @Test
    @DisplayName("A connection whose timeouts cannot be restored is discarded instead of given back")
    void whenTimeoutsCannotBeRestoredThenConnectionDiscarded() throws SQLException {
        try (val physical = adminConnection()) {
            val dataSource = new SingleConnection(physical);
            val store      = new PostgresRepositoryStore(dataSource, prefix, PostgresRepositoryStore.DEFAULT_RETENTION);
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            dataSource.restoreFails.set(true);
            store.close();
            assertThat(physical.isClosed()).isTrue();
        }
    }

    @SneakyThrows
    private static boolean awaitLatch(CountDownLatch latch) {
        return latch.await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Test
    @DisplayName("An unreadable record after the last one asked for does not hide the ones before it")
    void whenLaterRecordUnreadableThenEarlierStillTold() {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(99))));
            execute("UPDATE {p}_transactions SET changes = '\"x\"' WHERE sequence_number = 2");
            val recorded = store.transactionsAfter(PDP_ID, 0, 1);
            assertThat(recorded).satisfies(r -> assertThat(r.complete()).isTrue(), r -> assertThat(r.transactions())
                    .extracting(RepositoryStore.RecordedTransaction::sequenceNumber).containsExactly(1L));
        } finally {
            store.close();
        }
    }

    private final AtomicReference<Long> secondResult = new AtomicReference<>();

    private void commitThroughQuietly(Connection connection, UUID id, String operations) {
        try {
            secondResult.set(commitThrough(connection, id, operations));
        } catch (SQLException e) {
            secondResult.set(-1L);
        }
    }

    private long commitThrough(Connection connection, UUID id, String operations) throws SQLException {
        try (val statement = connection.prepareStatement(sql("SELECT {p}_commit(?, ?, ?::jsonb)"))) {
            statement.setString(1, PDP_ID);
            statement.setObject(2, id);
            statement.setString(3, operations);
            try (val result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    private void executeQuietly(Connection connection, String statement) {
        try (val sqlStatement = connection.createStatement()) {
            sqlStatement.execute(sql(statement));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String operationsText(AttributeAddress address, Value value) {
        return RecordEncoding.jsonArray(List
                .of(ObjectValue.builder().put(RecordEncoding.ADDRESS, Value.of(AttributeEncoding.addressText(address)))
                        .put(RecordEncoding.VALUE, Value.of(AttributeEncoding.valueText(value))).build()));
    }

    @SneakyThrows
    private static void join(Thread thread) {
        thread.join(WAIT);
    }

    private String sql(String statement) {
        return statement.replace("{p}", prefix);
    }

    @SneakyThrows
    private void execute(String statement) {
        try (val connection = adminConnection(); val sqlStatement = connection.createStatement()) {
            sqlStatement.execute(sql(statement));
        }
    }

    @SneakyThrows
    private long count(String query) {
        try (val connection = adminConnection();
                val statement = connection.createStatement();
                val result = statement.executeQuery(sql(query))) {
            result.next();
            return result.getLong(1);
        }
    }

    private long queryLong(Connection connection, String query, String parameter) throws SQLException {
        try (val statement = connection.prepareStatement(sql(query))) {
            statement.setString(1, parameter);
            try (val result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    /** A data source that lends one connection again and again, as a pool of one would. */
    private static final class SingleConnection extends PGSimpleDataSource {

        private final transient Connection    connection;
        private final transient AtomicBoolean restoreFails = new AtomicBoolean();

        SingleConnection(Connection connection) {
            this.connection = connection;
        }

        @Override
        public Connection getConnection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, (proxy, method, arguments) -> {
                        if ("close".equals(method.getName()) || "isClosed".equals(method.getName())) {
                            return "isClosed".equals(method.getName()) ? Boolean.FALSE : null;
                        }
                        if (restoreFails.get() && "prepareStatement".equals(method.getName())
                                && arguments[0].toString().contains("set_config")) {
                            throw new SQLException("The test failed restoring the connection.");
                        }
                        try {
                            return method.invoke(connection, arguments);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    private static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** A data source the test can cut off the database. */
    private static final class SwitchableDataSource extends PGSimpleDataSource {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        private final transient AtomicBoolean reachable = new AtomicBoolean(true);

        @Override
        public Connection getConnection() throws SQLException {
            if (!reachable.get()) {
                throw new SQLTransientConnectionException("The test cut the application off the database.");
            }
            return super.getConnection();
        }
    }
}
