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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleKey;
import org.springframework.boot.ssl.SslOptions;
import org.springframework.boot.ssl.SslStoreBundle;

import io.sapl.api.test.tls.TestTlsMaterial;
import lombok.val;

/**
 * The guarantees of every provider of a database for the attribute repository
 * on the way it connects: it connects with TLS and verifies the certificate of
 * the server with the trust of the SSL bundle and the host name, and it
 * connects in clear text only when the instance allows insecure transport. It
 * enables only the protocols and cipher suites the options of the SSL bundle
 * name. A subclass starts a database in clear text and one that requires TLS
 * with the certificate of the test and speaks only TLS 1.3.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class TransportSecurityContractTests {

    private static final String PDP_ID = "default";

    /** An address of the loopback device that the certificate does not name. */
    private static final String HOST_NOT_IN_CERTIFICATE = "127.0.0.2";

    /**
     * Where a database listens.
     *
     * @param host the host of the database
     * @param port the port of the database
     */
    public record Endpoint(String host, int port) {}

    private Endpoint       plainServer;
    private Endpoint       tlsServer;
    private SslStoreBundle trustingStores;
    private SslBundle      trustingBundle;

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
    void startServers(@TempDir Path directory) throws GeneralSecurityException, IOException {
        val material   = TestTlsMaterial.generate(directory);
        val trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry(TestTlsMaterial.ALIAS, material.certificate());
        trustingStores = SslStoreBundle.of(null, null, trustStore);
        trustingBundle = SslBundle.of(trustingStores);
        plainServer    = startPlainServer();
        tlsServer      = startTlsServer(material, directory);
    }

    @AfterAll
    void stop() {
        stopServers();
    }

    @Test
    @DisplayName("TLS whose SSL bundle trusts the certificate of the database connects")
    void whenBundleTrustsCertificateThenConnected() {
        assertConnected(tlsServer, TransportSecurity.tls(trustingBundle));
    }

    @Test
    @DisplayName("TLS whose trust does not hold the certificate of the database is refused")
    void whenTrustLacksCertificateThenRefused() {
        assertRefused(tlsServer, TransportSecurity.tls(SslBundle.systemDefault()));
    }

    @Test
    @DisplayName("TLS to a host name the certificate does not name is refused, though the bundle trusts the certificate")
    void whenHostNotInCertificateThenRefused() {
        assertRefused(new Endpoint(HOST_NOT_IN_CERTIFICATE, tlsServer.port()), TransportSecurity.tls(trustingBundle));
    }

    @Test
    @DisplayName("A database without TLS is refused unless the instance allows insecure transport")
    void whenDatabaseWithoutTlsThenRefusedUnlessInsecureTransportAllowed() {
        assertRefused(plainServer, TransportSecurity.tls(trustingBundle));
        assertRefused(plainServer, TransportSecurity.tls(SslBundle.systemDefault()));
        assertConnected(plainServer, TransportSecurity.plainText());
    }

    @MethodSource("optionsTheDatabaseSharesAndLacks")
    @ParameterizedTest(name = "{0}")
    @DisplayName("TLS whose SSL bundle allows only what the database does not offer is refused, though the bundle trusts the certificate")
    void whenOptionsOfBundleExcludeTheDatabaseThenRefused(String description, SslOptions shared, SslOptions lacking) {
        assertConnected(tlsServer, TransportSecurity.tls(SslBundle.of(trustingStores, SslBundleKey.NONE, shared)));
        assertRefused(tlsServer, TransportSecurity.tls(SslBundle.of(trustingStores, SslBundleKey.NONE, lacking)));
    }

    static Stream<Arguments> optionsTheDatabaseSharesAndLacks() {
        return Stream.of(
                arguments("an older protocol", SslOptions.of(null, Set.of("TLSv1.3")),
                        SslOptions.of(null, Set.of("TLSv1.2"))),
                arguments("a cipher suite of an older protocol", SslOptions.of(Set.of("TLS_AES_128_GCM_SHA256"), null),
                        SslOptions.of(Set.of("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), null)));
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
     * @return a store on the database with TLS whose SSL bundle trusts the
     * certificate of the database
     */
    protected RepositoryStore storeWithTrustedTls() {
        return store(tlsServer, TransportSecurity.tls(trustingBundle));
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
