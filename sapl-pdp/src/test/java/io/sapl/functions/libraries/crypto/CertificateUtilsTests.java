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
package io.sapl.functions.libraries.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.BERTags;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERSequenceGenerator;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.asn1.DERUTF8String;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("CertificateUtils")
class CertificateUtilsTests {

    private static final String SUBJECT_DN  = "CN=Azathoth Nuclear Daemon,O=Center of Chaos,C=ZZ";
    private static final String OTHER_OID   = "1.3.6.1.4.1.99999.1";
    private static final String OTHER_VALUE = "shoggoth-principal";

    private static final String UTC_TIME_2024         = "240615120000Z";
    private static final String UTC_TIME_2026         = "260615120000Z";
    private static final String GENERALIZED_TIME_2024 = "20240615120000Z";
    private static final String GENERALIZED_TIME_2026 = "20260615120000Z";

    /**
     * A name whose common name is a BMPString of three bytes. A BMPString
     * holds two bytes for each character.
     */
    private static final byte[] NAME_WITH_BROKEN_BMP_STRING = { 0x30, 0x0e, 0x31, 0x0c, 0x30, 0x0a, 0x06, 0x03, 0x55,
            0x04, 0x03, 0x1e, 0x03, 0x00, 0x41, 0x00 };

    private static KeyPair keyPair;

    @BeforeAll
    static void generateKeyPair() throws NoSuchAlgorithmException {
        keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    }

    private static X509Certificate certificateWithOtherNameSan()
            throws IOException, OperatorCreationException, CertificateException {
        val subject     = new X500Name(SUBJECT_DN);
        val now         = Instant.now();
        val certBuilder = new JcaX509v3CertificateBuilder(subject, BigInteger.ONE,
                Date.from(now.minus(1, ChronoUnit.DAYS)), Date.from(now.plus(1, ChronoUnit.DAYS)), subject,
                keyPair.getPublic());

        val otherNameContent = new DERSequence(new ASN1Encodable[] { new ASN1ObjectIdentifier(OTHER_OID),
                new DERTaggedObject(true, 0, new DERUTF8String(OTHER_VALUE)) });
        val otherName        = new GeneralName(GeneralName.otherName, otherNameContent);
        val sans             = new GeneralNames(otherName);
        certBuilder.addExtension(Extension.subjectAlternativeName, false, sans);

        val signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val holder = certBuilder.build(signer);
        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    @Test
    @DisplayName("a byte[] SAN value is encoded as stable Base64, never an object identity string")
    void whenSanValueIsByteArrayThenValueIsStableBase64()
            throws IOException, OperatorCreationException, CertificateException {
        val certificate = certificateWithOtherNameSan();

        val firstParse  = CertificateUtils.extractSubjectAlternativeNames(certificate);
        val secondParse = CertificateUtils.extractSubjectAlternativeNames(certificate);

        assertThat(firstParse).hasSize(1).first().satisfies(san -> {
            assertThat(san.value()).doesNotStartWith("[B@");
            assertThat(Base64.getDecoder().decode(san.value())).isNotEmpty();
        });
        assertThat(firstParse.getFirst().value()).isEqualTo(secondParse.getFirst().value());
    }

    @Nested
    @DisplayName("parseCertificate")
    class ParseCertificate {

        @ParameterizedTest(name = "{0}")
        @DisplayName("a PEM text or Base64 of the DER is read as the certificate")
        @MethodSource("io.sapl.functions.libraries.crypto.CertificateUtilsTests#documentedEncodings")
        void whenTextIsPemOrBase64OfDerThenReadsCertificate(String description, byte[] der, String text)
                throws CertificateException {
            assertThat(CertificateUtils.parseCertificate(text).getEncoded()).as(description).isEqualTo(der);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("bytes that decode to a PEM text are refused")
        @MethodSource("io.sapl.functions.libraries.crypto.CertificateUtilsTests#encodingsOfPemText")
        void whenDecodedBytesArePemTextThenRefuses(String description, String text) {
            assertThatThrownBy(() -> CertificateUtils.parseCertificate(text)).as(description)
                    .isInstanceOf(CryptoException.class).hasMessage(PemUtils.ERROR_CERTIFICATE_NOT_DER);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a validity in GeneralizedTime with a fraction of a second is refused")
        @MethodSource("io.sapl.functions.libraries.crypto.CertificateUtilsTests#validitiesWithFraction")
        void whenValidityIsGeneralizedTimeWithFractionThenRefuses(String description, byte[] notBefore, byte[] notAfter)
                throws OperatorCreationException, IOException {
            val text = base64(certificate(name(), notBefore, notAfter));

            assertThatThrownBy(() -> CertificateUtils.parseCertificate(text)).as(description)
                    .isInstanceOf(CryptoException.class).hasMessage(CertificateUtils.ERROR_VALIDITY_FRACTIONAL_SECONDS);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("of a validity without a fraction of a second both times are read")
        @MethodSource("io.sapl.functions.libraries.crypto.CertificateUtilsTests#validitiesWithoutFraction")
        void whenValidityHasNoFractionThenReadsItsTimes(String description, byte[] notBefore, byte[] notAfter,
                Instant expectedNotBefore, Instant expectedNotAfter)
                throws CertificateException, OperatorCreationException, IOException {
            val certificate = CertificateUtils.parseCertificate(base64(certificate(name(), notBefore, notAfter)));

            assertThat(certificate).as(description).satisfies(
                    read -> assertThat(read.getNotBefore().toInstant()).isEqualTo(expectedNotBefore),
                    read -> assertThat(read.getNotAfter().toInstant()).isEqualTo(expectedNotAfter));
        }

        @Test
        @DisplayName("a certificate whose encoding cannot be inspected is refused")
        void whenEncodingCannotBeInspectedThenRefuses() throws OperatorCreationException, IOException {
            val text = base64(certificate(NAME_WITH_BROKEN_BMP_STRING, utcTime(UTC_TIME_2024), utcTime(UTC_TIME_2026)));

            assertThatThrownBy(() -> CertificateUtils.parseCertificate(text))
                    .isInstanceOf(CertificateParsingException.class);
        }
    }

    static List<Arguments> documentedEncodings() throws OperatorCreationException, IOException {
        val der         = certificate(name(), utcTime(UTC_TIME_2024), utcTime(UTC_TIME_2026));
        val withTrailer = new byte[der.length + 5];
        System.arraycopy(der, 0, withTrailer, 0, der.length);
        return List.of(arguments("PEM", der, pem(der)), arguments("Base64 of the DER", der, base64(der)),
                arguments("Base64 of the DER with bytes after it", der, base64(withTrailer)));
    }

    static List<Arguments> encodingsOfPemText() throws OperatorCreationException, IOException {
        val pem = pem(certificate(name(), utcTime(UTC_TIME_2024), utcTime(UTC_TIME_2026)));
        return List.of(arguments("Base64 of the PEM text", base64(pem.getBytes(StandardCharsets.UTF_8))),
                arguments("Base64 of the PEM text after a line feed",
                        base64(("\n" + pem).getBytes(StandardCharsets.UTF_8))),
                arguments("PEM block that holds the PEM text", pem(pem.getBytes(StandardCharsets.UTF_8))));
    }

    static List<Arguments> validitiesWithFraction() {
        val notBefore = utcTime(UTC_TIME_2024);
        return List.of(arguments("notAfter with a fraction", notBefore, generalizedTime("20260615120000.5Z")),
                arguments("notBefore with a fraction", generalizedTime("20240615120000.5Z"), utcTime(UTC_TIME_2026)),
                arguments("a fraction of zero", notBefore, generalizedTime("20260615120000.0Z")),
                arguments("a fraction below a millisecond", notBefore, generalizedTime("20260615120000.0004Z")),
                arguments("a fraction after a comma", notBefore, generalizedTime("20260615120000,5Z")));
    }

    static List<Arguments> validitiesWithoutFraction() {
        val in2024 = Instant.parse("2024-06-15T12:00:00Z");
        val in2026 = Instant.parse("2026-06-15T12:00:00Z");
        val in1950 = Instant.parse("1950-01-01T00:00:00Z");
        return List.of(arguments("UTCTime", utcTime(UTC_TIME_2024), utcTime(UTC_TIME_2026), in2024, in2026),
                arguments("GeneralizedTime", generalizedTime(GENERALIZED_TIME_2024),
                        generalizedTime(GENERALIZED_TIME_2026), in2024, in2026),
                arguments("UTCTime before 1970", utcTime("500101000000Z"), utcTime(UTC_TIME_2026), in1950, in2026),
                arguments("GeneralizedTime before 1970", generalizedTime("19500101000000Z"),
                        generalizedTime(GENERALIZED_TIME_2026), in1950, in2026));
    }

    /**
     * A certificate of version 1 with these encodings of its subject and of the
     * two times of its validity, written as they are given.
     */
    private static byte[] certificate(byte[] subject, byte[] notBefore, byte[] notAfter)
            throws OperatorCreationException, IOException {
        val signer         = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val algorithm      = signer.getAlgorithmIdentifier().getEncoded();
        val tbsCertificate = sequence(new ASN1Integer(BigInteger.ONE).getEncoded(), algorithm, name(),
                sequence(notBefore, notAfter), subject, keyPair.getPublic().getEncoded());
        try (val signed = signer.getOutputStream()) {
            signed.write(tbsCertificate);
        }
        return sequence(tbsCertificate, algorithm, new DERBitString(signer.getSignature()).getEncoded());
    }

    private static byte[] sequence(byte[]... elements) throws IOException {
        val encoded   = new ByteArrayOutputStream();
        val generator = new DERSequenceGenerator(encoded);
        for (val element : elements) {
            generator.getRawOutputStream().write(element);
        }
        generator.close();
        return encoded.toByteArray();
    }

    private static byte[] name() throws IOException {
        return new X500Name(SUBJECT_DN).getEncoded();
    }

    private static byte[] utcTime(String text) {
        return time(BERTags.UTC_TIME, text);
    }

    private static byte[] generalizedTime(String text) {
        return time(BERTags.GENERALIZED_TIME, text);
    }

    private static byte[] time(int tag, String text) {
        val characters = text.getBytes(StandardCharsets.US_ASCII);
        val encoded    = new byte[characters.length + 2];
        encoded[0] = (byte) tag;
        encoded[1] = (byte) characters.length;
        System.arraycopy(characters, 0, encoded, 2, characters.length);
        return encoded;
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String pem(byte[] bytes) {
        return "-----BEGIN CERTIFICATE-----\n" + base64(bytes) + "\n-----END CERTIFICATE-----\n";
    }
}
