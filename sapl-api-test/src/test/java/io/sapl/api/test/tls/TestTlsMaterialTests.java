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
package io.sapl.api.test.tls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("TLS material for tests")
class TestTlsMaterialTests {

    @TempDir
    Path directory;

    @Timeout(10)
    @ValueSource(strings = { "localhost", "127.0.0.1" })
    @ParameterizedTest(name = "{0}")
    @DisplayName("A client that trusts the certificate file talks to a server that uses the key store file")
    void whenClientTrustsCertificateFileThenHandshakeWithKeyStoreServerSucceeds(String host) throws Exception {
        val material = TestTlsMaterial.generate(directory);

        assertThat(handshake(material, host, trustOnly(material.certificateFile()))).isTrue();
    }

    @Test
    @Timeout(10)
    @DisplayName("A client with the trust managers of the material talks to its server and not to another")
    void whenClientUsesTrustManagersThenOnlyItsServerIsTrusted(@TempDir Path otherDirectory) throws Exception {
        val material = TestTlsMaterial.generate(directory);
        val other    = TestTlsMaterial.generate(otherDirectory);
        val trust    = material.trustManagerFactory();

        assertThat(handshake(material, "localhost", trust)).isTrue();
        assertThatThrownBy(() -> handshake(other, "localhost", trust)).isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    @Timeout(10)
    @DisplayName("A client that trusts the certificate of other material does not talk to the server")
    void whenClientTrustsOtherCertificateThenHandshakeFails(@TempDir Path otherDirectory) throws Exception {
        val material = TestTlsMaterial.generate(directory);
        val other    = TestTlsMaterial.generate(otherDirectory);
        val trust    = trustOnly(other.certificateFile());

        assertThatThrownBy(() -> handshake(material, "localhost", trust)).isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    @DisplayName("The certificate is valid now and the key store holds its key under the alias and password")
    void whenGeneratedThenCertificateIsValidAndKeyStoreOpensWithAliasAndPassword() throws Exception {
        val material = TestTlsMaterial.generate(directory);
        val keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(material.keyStoreFile())) {
            keyStore.load(in, TestTlsMaterial.PASSWORD.toCharArray());
        }

        material.certificate().checkValidity();
        assertThat(keyStore.getCertificate(TestTlsMaterial.ALIAS)).isEqualTo(material.certificate());
        assertThat(keyStore.getKey(TestTlsMaterial.ALIAS, TestTlsMaterial.PASSWORD.toCharArray())).isNotNull();
    }

    @Test
    @DisplayName("The private key file holds the key of the certificate in PEM form, for a server in a container")
    void whenGeneratedThenPrivateKeyFileHoldsTheKeyOfTheCertificate() throws Exception {
        val material = TestTlsMaterial.generate(directory);
        val pem      = Files.readString(material.privateKeyFile(), StandardCharsets.US_ASCII);
        val encoded  = Base64.getMimeDecoder()
                .decode(pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", ""));
        val key      = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(encoded));

        assertThat(material.privateKeyFile()).hasFileName(TestTlsMaterial.PRIVATE_KEY_FILE_NAME);
        assertThat(pem).startsWith("-----BEGIN PRIVATE KEY-----\n").endsWith("-----END PRIVATE KEY-----\n");
        assertThat(key)
                .isEqualTo(material.keyStore().getKey(TestTlsMaterial.ALIAS, TestTlsMaterial.PASSWORD.toCharArray()));
    }

    @Test
    @DisplayName("Each call creates a key pair of its own")
    void whenGeneratedTwiceThenCertificatesDiffer(@TempDir Path otherDirectory) {
        val first  = TestTlsMaterial.generate(directory);
        val second = TestTlsMaterial.generate(otherDirectory);

        assertThat(first.certificate().getPublicKey()).isNotEqualTo(second.certificate().getPublicKey());
    }

    private static boolean handshake(TestTlsMaterial material, String host, TrustManagerFactory trust)
            throws Exception {
        val serverContext = SSLContext.getInstance("TLS");
        serverContext.init(material.keyManagerFactory().getKeyManagers(), null, null);
        val clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, trust.getTrustManagers(), null);
        try (val server = (SSLServerSocket) serverContext.getServerSocketFactory().createServerSocket(0, 1,
                InetAddress.getLoopbackAddress())) {
            val accepted = CompletableFuture.runAsync(() -> acceptOne(server));
            try (val client = (SSLSocket) clientContext.getSocketFactory().createSocket(host, server.getLocalPort())) {
                val parameters = client.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                client.setSSLParameters(parameters);
                client.startHandshake();
            }
            accepted.join();
            return true;
        }
    }

    private static void acceptOne(SSLServerSocket server) {
        try (val socket = (SSLSocket) server.accept()) {
            socket.startHandshake();
        } catch (IOException e) {
            // The client side reports the outcome of the handshake.
        }
    }

    private static TrustManagerFactory trustOnly(Path certificateFile) throws Exception {
        val trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        try (InputStream in = Files.newInputStream(certificateFile)) {
            val certificates = List.copyOf(CertificateFactory.getInstance("X.509").generateCertificates(in));
            for (int i = 0; i < certificates.size(); i++) {
                trustStore.setCertificateEntry("trusted-" + i, (X509Certificate) certificates.get(i));
            }
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trustStore);
        return factory;
    }
}
