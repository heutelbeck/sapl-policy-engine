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
package io.sapl.extensions.attributerepository;

import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.sapl.api.test.tls.JvmTrustStore;
import io.sapl.api.test.tls.TestTlsMaterial;
import lombok.val;

/**
 * The guarantees of every provider of a database for the attribute repository
 * on the way it connects: it connects with TLS and verifies the certificate of
 * the server with the trust store of the JVM and the host name, and it
 * connects in clear text only when the instance allows insecure transport. A
 * subclass starts a database in clear text and one that requires TLS with the
 * certificate of the test and speaks only TLS 1.3. The trust store of the JVM
 * holds the certificate of the test while the tests of a subclass run.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class TransportSecurityContractTests {

    private static final String PDP_ID = "alpha";

    /** An address of the loopback device that the certificate does not name. */
    private static final String HOST_NOT_IN_CERTIFICATE = "127.0.0.2";

    /**
     * Where a database listens.
     *
     * @param host the host of the database
     * @param port the port of the database
     */
    public record Endpoint(String host, int port) {}

    private Endpoint        plainServer;
    private Endpoint        tlsServer;
    private TestTlsMaterial material;
    private Path            directory;
    private JvmTrustStore   trustStore;

    /**
     * @return the provider under test
     */
    protected abstract AttributeRepositoryProvider provider();

    /**
     * @return a started database that accepts connections in clear text
     */
    protected abstract Endpoint startPlainServer();

    /**
     * @param material the certificate and key the database presents
     * @param directory a directory for files the database needs beside them
     * @return a started database that accepts connections only with TLS 1.3
     */
    protected abstract Endpoint startTlsServer(TestTlsMaterial material, Path directory);

    /** Stops both databases. */
    protected abstract void stopServers();

    /**
     * @param endpoint where the database listens
     * @return the fields of an instance on the database
     */
    protected abstract Map<String, Object> fields(Endpoint endpoint);

    /**
     * Asserts that a failure is the one the store reports for a connection to
     * the database that was not established, and no other failure, as narrowly
     * as the store tells its failures apart.
     *
     * @param failure what the store threw, or null if it threw nothing
     */
    protected abstract void assertConnectionRefused(Throwable failure);

    @BeforeAll
    void startServers(@TempDir Path temporaryDirectory) {
        directory   = temporaryDirectory;
        material    = TestTlsMaterial.generate(directory);
        plainServer = startPlainServer();
        tlsServer   = startTlsServer(material, directory);
        trustStore  = JvmTrustStore.holding(material.certificate(), directory);
    }

    @AfterAll
    void stop() {
        try {
            if (trustStore != null) {
                trustStore.close();
            }
        } finally {
            stopServers();
        }
    }

    @Test
    @DisplayName("TLS connects when the trust store of the JVM holds the certificate of the database")
    void whenTrustStoreOfTheJvmHoldsCertificateThenConnected() {
        assertConnected(tlsServer, TransportSecurity.TLS);
    }

    @Test
    @DisplayName("TLS is refused when the trust store of the JVM does not hold the certificate of the database")
    void whenTrustStoreOfTheJvmLacksCertificateThenRefused() {
        trustStore.close();
        try {
            assertRefused(tlsServer, TransportSecurity.TLS);
        } finally {
            trustStore = JvmTrustStore.holding(material.certificate(), directory);
        }
    }

    @Test
    @DisplayName("TLS to a host name the certificate does not name is refused, though the trust store of the JVM holds the certificate")
    void whenHostNotInCertificateThenRefused() {
        assertRefused(new Endpoint(HOST_NOT_IN_CERTIFICATE, tlsServer.port()), TransportSecurity.TLS);
    }

    @Test
    @DisplayName("A database without TLS is refused unless the instance allows insecure transport")
    void whenDatabaseWithoutTlsThenRefusedUnlessInsecureTransportAllowed() {
        assertRefused(plainServer, TransportSecurity.TLS);
        assertConnected(plainServer, TransportSecurity.PLAIN_TEXT);
    }

    private void assertConnected(Endpoint endpoint, TransportSecurity transport) {
        try (val store = store(endpoint, transport)) {
            assertThatCode(() -> store.count(PDP_ID, ALL)).doesNotThrowAnyException();
        }
    }

    /**
     * The database listens, so a store that got no connection to it was refused
     * while the connection was secured.
     */
    private void assertRefused(Endpoint endpoint, TransportSecurity transport) {
        assertThat(reachable(endpoint)).as("the database listens on %s:%d", endpoint.host(), endpoint.port()).isTrue();
        try (val store = store(endpoint, transport)) {
            assertConnectionRefused(catchThrowable(() -> store.count(PDP_ID, ALL)));
        }
    }

    /**
     * @return a store on the database with TLS, whose certificate the trust
     * store of the JVM holds
     */
    protected RepositoryStore storeWithTrustedTls() {
        return store(tlsServer, TransportSecurity.TLS);
    }

    private RepositoryStore store(Endpoint endpoint, TransportSecurity transport) {
        return provider().createStore(new Binder(new MapConfigurationPropertySource(fields(endpoint))), transport);
    }

    private static boolean reachable(Endpoint endpoint) {
        try (val socket = new Socket()) {
            socket.connect(new InetSocketAddress(endpoint.host(), endpoint.port()), 1_000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
