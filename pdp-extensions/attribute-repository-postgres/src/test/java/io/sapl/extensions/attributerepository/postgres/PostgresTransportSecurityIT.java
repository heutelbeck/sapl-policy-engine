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

import static io.sapl.extensions.attributerepository.postgres.PostgresRepositoryStore.ERROR_DATABASE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLState;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import io.sapl.extensions.attributerepository.StoreFailedException;
import io.sapl.extensions.attributerepository.TransportSecurityContractTests;
import lombok.val;

/**
 * Connects to PostgreSQL in clear text and with TLS through the socket
 * factory that the provider registers for the driver.
 */
@DisplayName("PostgreSQL with and without TLS")
class PostgresTransportSecurityIT extends TransportSecurityContractTests {

    private static final String IMAGE = "postgres:18.6";

    /**
     * PostgreSQL reads its key only if the user of the database owns it and
     * nobody else may read it, so the container copies it before the start.
     */
    private static final String START_WITH_TLS = """
            install -o postgres -g postgres -m 0600 /certs/key.pem /tmp/server.key \
            && install -o postgres -g postgres -m 0644 /certs/certificate.pem /tmp/server.crt \
            && exec docker-entrypoint.sh "$0" "$@" -c ssl=on -c ssl_min_protocol_version=TLSv1.3 \
            -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key""";

    /** The sessions of the attribute repository with whether each uses TLS. */
    private static final String SESSIONS = """
            select a.pid, s.ssl from pg_stat_activity a join pg_stat_ssl s using (pid) \
            where a.application_name = 'sapl-attribute-repository'""";

    private static final String END_SESSIONS = """
            select pg_terminate_backend(pid) from pg_stat_activity \
            where application_name = 'sapl-attribute-repository'""";

    private static final Duration WAIT = Duration.ofSeconds(30);

    /**
     * A session of the attribute repository in the database.
     *
     * @param pid the process of the session
     * @param tls whether the session uses TLS
     */
    private record Session(int pid, boolean tls) {}

    private PostgreSQLContainer plain;
    private PostgreSQLContainer tls;

    static {
        // The driver logs a failed check of the host name through java.util.logging,
        // which would write to the console.
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
    }

    @Override
    protected AttributeRepositoryProvider provider() {
        return new PostgresAttributeRepositoryProvider();
    }

    @Override
    protected Endpoint startPlainServer() {
        plain = new PostgreSQLContainer(IMAGE);
        plain.start();
        return new Endpoint(plain.getHost(), plain.getFirstMappedPort());
    }

    @Override
    protected Endpoint startTlsServer(TestTlsMaterial material, Path directory) {
        tls = new PostgreSQLContainer(IMAGE)
                .withCopyToContainer(MountableFile.forHostPath(material.privateKeyFile()), "/certs/key.pem")
                .withCopyToContainer(MountableFile.forHostPath(material.certificateFile()), "/certs/certificate.pem")
                .withCreateContainerCmdModifier(command -> command.withEntrypoint("sh", "-c", START_WITH_TLS));
        tls.start();
        return new Endpoint(tls.getHost(), tls.getFirstMappedPort());
    }

    @Override
    protected void stopServers() {
        for (val container : new PostgreSQLContainer[] { plain, tls }) {
            if (container != null) {
                container.stop();
            }
        }
    }

    /**
     * The driver reports a connection that fails while it is secured as a
     * connection failure, and a database without TLS as a rejected connection.
     * A database that cannot be reached and refused credentials have other
     * SQL states.
     */
    @Override
    protected void assertConnectionRefused(Throwable failure) {
        assertThat(failure).isInstanceOf(StoreFailedException.class).message().isIn(
                ERROR_DATABASE_FAILED.formatted(PSQLState.CONNECTION_FAILURE.getState()),
                ERROR_DATABASE_FAILED.formatted(PSQLState.CONNECTION_REJECTED.getState()));
    }

    @Test
    @DisplayName("The connection that applies transactions and the one that listens use TLS, also after the database ended their sessions")
    void whenDatabaseEndsSessionsThenWorkerAndListenerConnectWithTlsAgain() throws SQLException {
        val address = new AttributeAddress(null, "transport.security", List.of());
        await().atMost(WAIT).until(() -> sessions().isEmpty());
        try (val repository = new PersistentAttributeRepository(storeWithTrustedTls(), 8, Duration.ofMillis(100),
                Duration.ofMillis(50), Duration.ofMillis(500))) {
            repository.registerListener((pdpId, changes) -> {});
            repository.subscribe("alpha", Set.of(address), values -> {});
            await().atMost(WAIT).until(() -> sessions().size() >= 2);
            val before = sessions();

            try (val connection = tls.createConnection(""); val statement = connection.createStatement()) {
                statement.execute(END_SESSIONS);
            }
            await().atMost(WAIT).until(() -> {
                val now = sessions();
                return now.size() >= 2 && now.stream().noneMatch(before::contains);
            });

            assertThat(List.of(before, sessions()))
                    .allSatisfy(sessions -> assertThat(sessions).hasSizeGreaterThanOrEqualTo(2).allMatch(Session::tls));
        }
    }

    private List<Session> sessions() throws SQLException {
        val sessions = new ArrayList<Session>();
        try (val connection = tls.createConnection("");
                val statement = connection.createStatement();
                val result = statement.executeQuery(SESSIONS)) {
            while (result.next()) {
                sessions.add(new Session(result.getInt(1), result.getBoolean(2)));
            }
        }
        return sessions;
    }

    /** Both databases have the same database, user and password. */
    @Override
    protected Map<String, Object> fields(Endpoint endpoint) {
        return Map.of("host", endpoint.host(), "port", endpoint.port(), "database", plain.getDatabaseName(), "username",
                plain.getUsername(), "password", plain.getPassword());
    }
}
