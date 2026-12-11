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
package io.sapl.functions.libraries;

import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.libraries.crypto.CertificateUtils;
import io.sapl.functions.libraries.crypto.SubjectAlternativeName;
import lombok.val;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("X509FunctionLibrary")
class X509FunctionLibraryTests {

    @Test
    @DisplayName("the library loads into a function broker without error")
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new X509FunctionLibrary())).doesNotThrowAnyException();
    }

    private static final String CTHULHU_DN = "CN=Cthulhu Accounting Services,O=Rlyeh Deep Ones LLC,C=US";

    private static final Instant REFERENCE = Instant.parse("2025-01-01T00:00:00Z");

    private static String  cthulhuCertPem;
    private static KeyPair keyPair;

    @BeforeAll
    static void setup() throws NoSuchAlgorithmException, OperatorCreationException, CertificateException, IOException {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        keyPair = keyPairGenerator.generateKeyPair();

        cthulhuCertPem = toPem(generateCertificate(CTHULHU_DN, REFERENCE.minus(1, ChronoUnit.DAYS),
                REFERENCE.plus(365, ChronoUnit.DAYS)));
    }

    @Test
    @DisplayName("a certificate whose validity starts before 1970 is read")
    void whenValidityStartsBefore1970ThenReadsCertificate()
            throws OperatorCreationException, CertificateException, IOException {
        val notBefore = Instant.parse("1950-01-01T00:00:00Z");
        val certPem   = toPem(generateCertificate(CTHULHU_DN, notBefore, REFERENCE.plus(365, ChronoUnit.DAYS)));

        assertThat(X509FunctionLibrary.extractNotBefore(Value.of(certPem))).isEqualTo(Value.of(notBefore.toString()));
    }

    @Test
    @DisplayName("a fingerprint with an unsupported hash algorithm yields an error")
    void whenExtractFingerprintWithInvalidAlgorithmThenReturnsError() {
        val result = X509FunctionLibrary.extractFingerprint(Value.of(cthulhuCertPem), Value.of("ELDER-SIGN-HASH"));

        assertThat(result).isEqualTo(
                Value.error(X509FunctionLibrary.ERROR_HASH_ALGORITHM_UNSUPPORTED.formatted("ELDER-SIGN-HASH")));
    }

    @Test
    @DisplayName("non-IP-literal target never matches an IP SAN by raw string comparison")
    void whenHasIpAddressWithNonIpLiteralTargetEqualToRawSanThenReturnsFalse() {
        val ipSan = new SubjectAlternativeName(7, "not-a-normalized-ip");

        try (MockedStatic<CertificateUtils> certificateUtilsMock = mockStatic(CertificateUtils.class,
                CALLS_REAL_METHODS)) {
            certificateUtilsMock.when(() -> CertificateUtils.extractSubjectAlternativeNames(any()))
                    .thenReturn(List.of(ipSan));

            val result = X509FunctionLibrary.hasIpAddress((TextValue) Value.of(cthulhuCertPem),
                    (TextValue) Value.of("not-a-normalized-ip"));

            assertThat(result).isEqualTo(Value.FALSE);
        }
    }

    private static X509Certificate generateCertificate(String subjectDn, Instant notBefore, Instant notAfter)
            throws OperatorCreationException, CertificateException, IOException {
        val subject     = new X500Name(subjectDn);
        val certBuilder = new JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(System.currentTimeMillis()),
                Date.from(notBefore), Date.from(notAfter), subject, keyPair.getPublic());

        certBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));

        val signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val holder = certBuilder.build(signer);

        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    private static String toPem(X509Certificate certificate) throws CertificateEncodingException {
        val encoded = Base64.getEncoder().encodeToString(certificate.getEncoded());
        return "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----";
    }

}
