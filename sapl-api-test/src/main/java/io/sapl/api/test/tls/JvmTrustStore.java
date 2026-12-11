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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.HashMap;
import java.util.Map;

import lombok.val;

/**
 * A trust store of the JVM that holds one certificate and nothing else, for as
 * long as it is open. A test stands in with it for the operator who starts the
 * JVM with a trust store, so the test checks certificates the way production
 * does. The JVM reads its trust store from system properties whenever trust
 * managers are created without a key store. Closing gives the properties the
 * values they had before.
 */
public final class JvmTrustStore implements AutoCloseable {

    static final String ERROR_CREATION_FAILED = "The trust store for the test cannot be created.";

    private static final String ALIAS                = "trusted";
    private static final String PASSWORD             = "changeit";
    private static final String TRUST_STORE          = "javax.net.ssl.trustStore";
    private static final String TRUST_STORE_PASSWORD = "javax.net.ssl.trustStorePassword";
    private static final String TRUST_STORE_TYPE     = "javax.net.ssl.trustStoreType";
    private static final String TYPE                 = "PKCS12";

    private final Map<String, String> propertiesBefore = new HashMap<>();

    private JvmTrustStore(Path file) {
        set(TRUST_STORE, file.toString());
        set(TRUST_STORE_PASSWORD, PASSWORD);
        set(TRUST_STORE_TYPE, TYPE);
    }

    /**
     * Makes a trust store with the certificate the trust store of the JVM.
     *
     * @param certificate the only certificate the JVM trusts from now on
     * @param directory an existing directory for the file of the trust store,
     * usually a JUnit {@code @TempDir}
     * @return what gives the JVM back the trust store it had before
     * @throws IllegalStateException if the trust store cannot be created or
     * written
     */
    public static JvmTrustStore holding(Certificate certificate, Path directory) {
        try {
            val trustStore = KeyStore.getInstance(TYPE);
            trustStore.load(null, null);
            trustStore.setCertificateEntry(ALIAS, certificate);
            val file = Files.createTempFile(directory, "trust-store", ".p12");
            try (val out = Files.newOutputStream(file)) {
                trustStore.store(out, PASSWORD.toCharArray());
            }
            return new JvmTrustStore(file);
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(ERROR_CREATION_FAILED, e);
        }
    }

    private void set(String property, String value) {
        propertiesBefore.put(property, System.setProperty(property, value));
    }

    /** Gives the JVM back the trust store it had before. */
    @Override
    public void close() {
        propertiesBefore.forEach((property, value) -> {
            if (value == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, value);
            }
        });
    }
}
