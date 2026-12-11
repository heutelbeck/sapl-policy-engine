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

import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lombok.val;

@DisplayName("Trust store of the JVM for tests")
class JvmTrustStoreTests {

    @Test
    @DisplayName("The JVM trusts the certificate and nothing else while the trust store is open, and afterwards what it trusted before")
    void whenOpenThenTheJvmTrustsOnlyTheCertificate(@TempDir Path directory) throws GeneralSecurityException {
        val certificate = TestTlsMaterial.generate(directory).certificate();
        val before      = trustedByTheJvm();

        try (val trustStore = JvmTrustStore.holding(certificate, directory)) {
            assertThat(trustedByTheJvm()).containsExactly(certificate);
        }

        assertThat(trustedByTheJvm()).doesNotContain(certificate).containsExactlyInAnyOrderElementsOf(before);
    }

    /** What trust managers created now without a key store trust. */
    private static List<X509Certificate> trustedByTheJvm() throws GeneralSecurityException {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        return List.of(((X509TrustManager) factory.getTrustManagers()[0]).getAcceptedIssuers());
    }
}
