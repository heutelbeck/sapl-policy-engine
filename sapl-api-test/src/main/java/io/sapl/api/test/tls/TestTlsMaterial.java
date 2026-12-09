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

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import lombok.val;

/**
 * A fresh self-signed TLS identity for {@code localhost} and {@code 127.0.0.1},
 * written to files that a test server and its clients use. A server loads the
 * PKCS12 key store, in a container as well as in process. A client trusts the
 * PEM certificate, so the test checks certificates the way production does
 * instead of switching the check off. A server in a container that reads no
 * PKCS12 loads the certificate and the private key in PEM form. The
 * certificate is valid for a day, so material can never outlive the test that
 * created it.
 *
 * @param keyStoreFile the PKCS12 key store with the key under {@link #ALIAS},
 * protected by {@link #PASSWORD}
 * @param certificateFile the certificate in PEM form, to be trusted by clients
 * @param keyStore the loaded key store
 * @param certificate the certificate
 */
public record TestTlsMaterial(Path keyStoreFile, Path certificateFile, KeyStore keyStore, X509Certificate certificate) {

    /** The alias of the key in the key store. */
    public static final String ALIAS = "sapl-test";

    /** The file name of the certificate in PEM form. */
    public static final String CERTIFICATE_FILE_NAME = "certificate.pem";

    /** The file name of the PKCS12 key store. */
    public static final String KEY_STORE_FILE_NAME = "keystore.p12";

    /** The file name of the private key in unencrypted PKCS8 PEM form. */
    public static final String PRIVATE_KEY_FILE_NAME = "key.pem";

    /** The password of the key store and of the key in it. */
    public static final String PASSWORD = "changeme";

    static final String ERROR_GENERATION_FAILED = "The TLS material for the test cannot be created: %s";

    private static final String PEM_LABEL_CERTIFICATE = "CERTIFICATE";
    private static final Duration CLOCK_SKEW = Duration.ofHours(1);
    private static final String PEM_LABEL_PRIVATE_KEY = "PRIVATE KEY";
    private static final String HOST_NAME = "localhost";
    private static final String HOST_IP = "127.0.0.1";
    private static final Duration VALIDITY = Duration.ofDays(1);

    /**
     * Creates a new key pair and its certificate and writes the key store, the
     * certificate and the private key to the directory, under
     * {@link #KEY_STORE_FILE_NAME}, {@link #CERTIFICATE_FILE_NAME} and
     * {@link #PRIVATE_KEY_FILE_NAME}.
     *
     * @param directory an existing directory, usually a JUnit {@code @TempDir}
     * @return the material
     * @throws IllegalStateException if the material cannot be created or written
     */
    public static TestTlsMaterial generate(Path directory) {
        try {
            val keyPairGenerator = KeyPairGenerator.getInstance("EC");
            keyPairGenerator.initialize(new ECGenParameterSpec("secp256r1"));
            val keyPair = keyPairGenerator.generateKeyPair();
            val now     = Instant.now();
            val subject = new X500Name("CN=" + HOST_NAME);
            val builder = new JcaX509v3CertificateBuilder(subject, new BigInteger(64, new SecureRandom()),
                    Date.from(now.minus(CLOCK_SKEW)), Date.from(now.plus(VALIDITY)), subject, keyPair.getPublic());
            builder.addExtension(Extension.subjectAlternativeName, false,
                    new GeneralNames(new GeneralName[] { new GeneralName(GeneralName.dNSName, HOST_NAME),
                            new GeneralName(GeneralName.iPAddress, HOST_IP) }));
            val signer      = new JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.getPrivate());
            val certificate = new JcaX509CertificateConverter().getCertificate(builder.build(signer));

            val keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(null, null);
            keyStore.setKeyEntry(ALIAS, keyPair.getPrivate(), PASSWORD.toCharArray(),
                    new Certificate[] { certificate });
            val keyStoreFile = directory.resolve(KEY_STORE_FILE_NAME);
            try (OutputStream out = Files.newOutputStream(keyStoreFile)) {
                keyStore.store(out, PASSWORD.toCharArray());
            }
            val certificateFile = directory.resolve(CERTIFICATE_FILE_NAME);
            Files.writeString(certificateFile, pem(PEM_LABEL_CERTIFICATE, certificate.getEncoded()),
                    StandardCharsets.US_ASCII);
            Files.writeString(directory.resolve(PRIVATE_KEY_FILE_NAME),
                    pem(PEM_LABEL_PRIVATE_KEY, keyPair.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
            return new TestTlsMaterial(keyStoreFile, certificateFile, keyStore, certificate);
        } catch (GeneralSecurityException | OperatorCreationException | IOException e) {
            throw new IllegalStateException(ERROR_GENERATION_FAILED.formatted(e.getMessage()), e);
        }
    }

    /**
     * Returns the file of the private key in PEM form, beside the key store.
     *
     * @return the file of the private key
     */
    public Path privateKeyFile() {
        return keyStoreFile.resolveSibling(PRIVATE_KEY_FILE_NAME);
    }

    /**
     * Returns key managers for an in-process server that presents this identity.
     *
     * @return the key manager factory
     * @throws IllegalStateException if the key managers cannot be created
     */
    public KeyManagerFactory keyManagerFactory() {
        try {
            val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore, PASSWORD.toCharArray());
            return factory;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(ERROR_GENERATION_FAILED.formatted(e.getMessage()), e);
        }
    }

    /**
     * Returns trust managers for a client that trusts this certificate and no
     * other, as a client trusts a server whose certificate it was given.
     *
     * @return the trust manager factory
     * @throws IllegalStateException if the trust managers cannot be created
     */
    public TrustManagerFactory trustManagerFactory() {
        try {
            val trustStore = KeyStore.getInstance("PKCS12");
            trustStore.load(null, null);
            trustStore.setCertificateEntry(ALIAS, certificate);
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(trustStore);
            return factory;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(ERROR_GENERATION_FAILED.formatted(e.getMessage()), e);
        }
    }

    /**
     * Returns an SSL context for a JDK client, such as {@code java.net.http}, that
     * trusts this certificate and no other.
     *
     * @return the SSL context
     * @throws IllegalStateException if the context cannot be created
     */
    public SSLContext clientSslContext() {
        try {
            val context = SSLContext.getInstance("TLS");
            context.init(null, trustManagerFactory().getTrustManagers(), null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(ERROR_GENERATION_FAILED.formatted(e.getMessage()), e);
        }
    }

    private static String pem(String label, byte[] encoded) {
        val encoder = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII));
        return "-----BEGIN " + label + "-----\n" + encoder.encodeToString(encoded) + "\n-----END " + label + "-----\n";
    }
}
