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
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.AttributeRepositoryContractTests;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.Recorder;
import io.sapl.extensions.attributerepository.RepositoryStore;
import lombok.SneakyThrows;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@DisplayName("Persistent attribute repository on PostgreSQL")
class PostgresRepositoryTests extends AttributeRepositoryContractTests {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6");

    private static final AtomicInteger INSTANCES = new AtomicInteger();

    private final String                                     prefix      = "test_" + INSTANCES.incrementAndGet();
    private final Map<RepositoryStore, SwitchableDataSource> dataSources = new ConcurrentHashMap<>();

    @Override
    protected RepositoryStore newStore() {
        val dataSource = new SwitchableDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        dataSource.setApplicationName(prefix + "_" + INSTANCES.incrementAndGet());
        dataSource.setSocketTimeout(10);
        val store = new PostgresRepositoryStore(dataSource, prefix, PostgresRepositoryStore.DEFAULT_RETENTION);
        dataSources.put(store, dataSource);
        return store;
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

    @Test
    @DisplayName("A writer outside SAPL that commits through the function of the schema reaches subscribers")
    void whenOutsideWriterCommitsThroughFunctionThenSubscriberSeesIt() {
        val reader = application(Recorder.recording());
        reader.subscribe(A);
        val operations = RecordEncoding.jsonArray(
                List.of(ObjectValue.builder().put(RecordEncoding.ADDRESS, Value.of(AttributeEncoding.addressText(A)))
                        .put(RecordEncoding.VALUE, Value.of(AttributeEncoding.valueText(Value.ofJson("""
                                {"level": 3}""")))).build()));
        execute("SELECT {p}_commit('" + PDP_ID + "', NULL, '" + operations + "')");
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().changesOf(A))
                .containsExactly(new io.sapl.attributes.repository.AttributeValue.Present(Value.ofJson("""
                        {"level": 3}""")));
    }

    @Test
    @DisplayName("A job without any application ends due values with a record, as pg_cron would")
    void whenDueValuesEndedWithoutApplicationThenRowsGoneAndRecorded() {
        val writer = application(Recorder.recording());
        writer.publish(
                new Put(A, Value.of(1), new io.sapl.attributes.repository.TimeToLive.Limited(Duration.ofMillis(200))),
                new Put(B, Value.of(2)));
        writer.repository().close();
        await().pollDelay(Duration.ofMillis(400)).atMost(WAIT).until(() -> true);
        execute("SELECT {p}_end_due_everywhere()");
        assertThat(count("SELECT count(*) FROM {p}_values")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM {p}_transactions")).isEqualTo(2);
        assertThat(application(Recorder.recording()).subscribe(A, B)).isEqualTo(Map.of(A, ABSENT, B, present(2)));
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
            applications.add(application(Recorder.recording()));
        }
        val threads = applications.stream().map(application -> Thread.ofVirtual().start(() -> application.subscribe(A)))
                .toList();
        threads.forEach(PostgresRepositoryTests::join);
        assertThat(applications).allSatisfy(application -> assertThat(application.recorder().told()).hasSize(1).first()
                .isEqualTo(new Recorder.Answer(Map.of(A, ABSENT))));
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

    private static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** A data source the test can cut off the database. */
    private static final class SwitchableDataSource extends PGSimpleDataSource {

        @Serial
        private static final long serialVersionUID = 1L;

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
