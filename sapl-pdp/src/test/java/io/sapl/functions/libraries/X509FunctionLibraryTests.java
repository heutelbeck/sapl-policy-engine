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
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("X509FunctionLibrary")
class X509FunctionLibraryTests {

    @Test
    @DisplayName("the library loads into a function broker without error")
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new X509FunctionLibrary())).doesNotThrowAnyException();
    }

    private static final String CTHULHU_DN     = "CN=Cthulhu Accounting Services,O=Rlyeh Deep Ones LLC,C=US";
    private static final String YOG_SOTHOTH_DN = "CN=Yog-Sothoth Time Services,O=Beyond the Gate,C=XX";
    private static final String AZATHOTH_DN    = "CN=Azathoth Nuclear Daemon,O=Center of Chaos,C=ZZ";
    private static final String DEFAULT_DNS_1  = "ritual-chamber.rlyeh.deep";
    private static final String DEFAULT_DNS_2  = "shoggoth-services.antarctica";
    private static final String DEFAULT_IP     = "192.168.1.1";

    private static final Instant REFERENCE = Instant.parse("2025-01-01T00:00:00Z");

    private static String  cthulhuCertPem;
    private static String  expiredCertPem;
    private static String  certWithSansPem;
    private static KeyPair keyPair;

    @BeforeAll
    static void setup() throws NoSuchAlgorithmException, OperatorCreationException, CertificateException, IOException {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        keyPair = keyPairGenerator.generateKeyPair();

        val now = REFERENCE;
        cthulhuCertPem  = toPem(generateCertificate(CTHULHU_DN, now.minus(1, ChronoUnit.DAYS),
                now.plus(365, ChronoUnit.DAYS), false, null));
        expiredCertPem  = toPem(generateCertificate(YOG_SOTHOTH_DN, now.minus(365, ChronoUnit.DAYS),
                now.minus(1, ChronoUnit.DAYS), false, null));
        certWithSansPem = toPem(generateCertificate(AZATHOTH_DN, now.minus(1, ChronoUnit.DAYS),
                now.plus(365, ChronoUnit.DAYS), true, new String[] { DEFAULT_DNS_1, DEFAULT_DNS_2 }));
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource("validCertificates")
    @DisplayName("a valid PEM certificate is parsed with subject, issuer, serial number and validity")
    void whenParseCertificateWithValidPemThenExtractsAllFields(String certPem, String expectedFragment,
            String description) {
        val result = X509FunctionLibrary.parseCertificate(Value.of(certPem));

        assertThat(result).as("%s: should parse successfully", description).isNotInstanceOf(ErrorValue.class);

        val jsonNode = (ObjectValue) result;
        assertThat(jsonNode).satisfies(
                actual -> assertThat(actual.containsKey("subject")).as("%s: should have subject", description).isTrue(),
                actual -> assertThat(actual.containsKey("issuer")).as("%s: should have issuer", description).isTrue(),
                actual -> assertThat(actual.containsKey("serialNumber")).as("%s: should have serialNumber", description)
                        .isTrue(),
                actual -> assertThat(actual.containsKey("notBefore")).as("%s: should have notBefore", description)
                        .isTrue(),
                actual -> assertThat(actual.containsKey("notAfter")).as("%s: should have notAfter", description)
                        .isTrue());
        assertThat(getTextValue(jsonNode)).as("%s: subject should contain expected content", description)
                .contains(expectedFragment);
    }

    private static String getTextValue(ObjectValue obj) {
        val subject = obj.get("subject");
        assertThat(subject).as("subject field should not be null").isNotNull().isInstanceOf(TextValue.class);
        return ((TextValue) subject).value();
    }

    static Stream<Arguments> validCertificates() throws OperatorCreationException, CertificateException, IOException {
        val now = REFERENCE;
        // Chinese: "CN=Cthulhu Accounting Services,O=Rlyeh Deep Ones LLC,C=CN"
        val unicodeCertPem = toPem(generateCertificate("CN=克苏鲁会计服务,O=拉莱耶深潜者有限责任公司,C=CN", now.minus(1, ChronoUnit.DAYS),
                now.plus(365, ChronoUnit.DAYS), false, null));

        return Stream.of(arguments(cthulhuCertPem, "Cthulhu", "Standard certificate"),
                arguments(expiredCertPem, "Yog-Sothoth", "Hyphenated name"),
                // Expected fragment: "Cthulhu" in Chinese
                arguments(unicodeCertPem, "克苏鲁", "Chinese Unicode"));
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("malformedCertificates")
    @DisplayName("a malformed certificate yields an error")
    void whenParseCertificateWithMalformedThenReturnsError(String certInput, String description) {
        val result = X509FunctionLibrary.parseCertificate(Value.of(certInput));

        assertThat(result).as(description).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> malformedCertificates()
            throws OperatorCreationException, CertificateException, IOException {
        val now          = REFERENCE;
        val validCertPem = toPem(generateCertificate(CTHULHU_DN, now.minus(1, ChronoUnit.DAYS),
                now.plus(365, ChronoUnit.DAYS), false, null));

        return Stream.of(arguments("invalid certificate from Outer Gods", "Invalid format"),
                arguments(validCertPem.substring(0, validCertPem.length() / 2), "Truncated PEM"),
                arguments(validCertPem.replace('A', '!'), "Corrupted Base64"),
                arguments(validCertPem.replace("-----BEGIN CERTIFICATE-----", "").replace("-----END CERTIFICATE-----",
                        ""), "Missing PEM markers"),
                arguments(Base64.getEncoder().encodeToString(validCertPem.getBytes(StandardCharsets.UTF_8)),
                        "Base64 of the PEM text"));
    }

    @Test
    @DisplayName("a certificate whose validity starts before 1970 is read")
    void whenValidityStartsBefore1970ThenReadsCertificate()
            throws OperatorCreationException, CertificateException, IOException {
        val notBefore = Instant.parse("1950-01-01T00:00:00Z");
        val certPem   = toPem(
                generateCertificate(CTHULHU_DN, notBefore, REFERENCE.plus(365, ChronoUnit.DAYS), false, null));

        assertThat(X509FunctionLibrary.extractNotBefore(Value.of(certPem))).isEqualTo(Value.of(notBefore.toString()));
    }

    @ValueSource(strings = { " \n", "\r\n" })
    @ParameterizedTest(name = "[{index}] {0}")
    @DisplayName("a certificate padded with other line breaks is parsed")
    void whenParseCertificateWithWhitespaceVariationsThenSucceeds(String padding) {
        val modified = padding + cthulhuCertPem.replace("\n", padding) + padding;
        val result   = X509FunctionLibrary.parseCertificate(Value.of(modified));

        assertThat(result).isNotInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("fieldExtractors")
    @DisplayName("a field of a valid certificate is extracted")
    void whenExtractFieldWithValidCertThenReturnsExpectedValue(Function<TextValue, Value> extractor, String description,
            String expectedContent) {
        val result = extractor.apply(Value.of(cthulhuCertPem));

        assertThat(result).as(description).isNotInstanceOf(ErrorValue.class);
        if (!expectedContent.isEmpty()) {
            assertThat(((TextValue) result).value()).contains(expectedContent);
        }
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("fieldExtractors")
    @DisplayName("a field of text that is no certificate yields an error")
    void whenExtractFieldWithInvalidCertThenReturnsError(Function<TextValue, Value> extractor, String description) {
        val result = extractor.apply(Value.of("Ph'nglui mglw'nafh Cthulhu R'lyeh wgah'nagl fhtagn"));

        assertThat(result).as(description).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> fieldExtractors() {
        return Stream.of(
                arguments((Function<TextValue, Value>) X509FunctionLibrary::extractSubjectDn, "Subject DN", "Cthulhu"),
                arguments((Function<TextValue, Value>) X509FunctionLibrary::extractIssuerDn, "Issuer DN", "Cthulhu"),
                arguments((Function<TextValue, Value>) X509FunctionLibrary::extractCommonName, "Common Name",
                        "Cthulhu Accounting Services"),
                arguments((Function<TextValue, Value>) X509FunctionLibrary::extractSerialNumber, "Serial Number", ""));
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("validityDateExtractors")
    @DisplayName("a validity date of a certificate is an ISO 8601 timestamp in UTC")
    void whenExtractValidityDateWithValidCertThenReturnsIsoDate(Function<TextValue, Value> extractor,
            String description) {
        val result = extractor.apply(Value.of(cthulhuCertPem));

        assertThat(result).as(description).isNotInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((TextValue) actual).value()).endsWith("Z").contains("T"));
    }

    static Stream<Arguments> validityDateExtractors() {
        return Stream.of(arguments((Function<TextValue, Value>) X509FunctionLibrary::extractNotBefore, "NotBefore"),
                arguments((Function<TextValue, Value>) X509FunctionLibrary::extractNotAfter, "NotAfter"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "SHA-256, 64", "SHA-1, 40", "SHA-512, 128" })
    @DisplayName("a fingerprint has the hex length of its hash algorithm")
    void whenExtractFingerprintWithValidAlgorithmThenComputesCorrectLength(String algorithm, int expectedLength) {
        val result = X509FunctionLibrary.extractFingerprint(Value.of(cthulhuCertPem), Value.of(algorithm));

        assertThat(result).isNotInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((TextValue) actual).value()).hasSize(expectedLength));
    }

    @Test
    @DisplayName("a fingerprint with an unsupported hash algorithm yields an error")
    void whenExtractFingerprintWithInvalidAlgorithmThenReturnsError() {
        val result = X509FunctionLibrary.extractFingerprint(Value.of(cthulhuCertPem), Value.of("ELDER-SIGN-HASH"));

        assertThat(result).isEqualTo(
                Value.error(X509FunctionLibrary.ERROR_HASH_ALGORITHM_UNSUPPORTED.formatted("ELDER-SIGN-HASH")));
    }

    @Test
    @DisplayName("the fingerprint of a certificate is the same on every extraction")
    void whenExtractFingerprintMultipleTimesThenIsConsistent() {
        val result1 = X509FunctionLibrary.extractFingerprint(Value.of(cthulhuCertPem), Value.of("SHA-256"));
        val result2 = X509FunctionLibrary.extractFingerprint(Value.of(cthulhuCertPem), Value.of("SHA-256"));

        assertThat(((TextValue) result1).value()).isEqualTo(((TextValue) result2).value());
    }

    @Test
    @DisplayName("the correct fingerprint matches the certificate")
    void whenMatchesFingerprintWithCorrectFingerprintThenReturnsTrue()
            throws CertificateException, NoSuchAlgorithmException {
        val cert                = CertificateUtils.parseCertificate(cthulhuCertPem);
        val digest              = MessageDigest.getInstance("SHA-256");
        val expectedFingerprint = HexFormat.of().formatHex(digest.digest(cert.getEncoded()));

        assertThat(X509FunctionLibrary.matchesFingerprint(Value.of(cthulhuCertPem), Value.of(expectedFingerprint),
                Value.of("SHA-256"))).isEqualTo(Value.TRUE);
    }

    @Test
    @DisplayName("a wrong fingerprint does not match the certificate")
    void whenMatchesFingerprintWithWrongFingerprintThenReturnsFalse() {
        assertThat(X509FunctionLibrary.matchesFingerprint(Value.of(cthulhuCertPem), Value.of("deadbeefdeadbeef"),
                Value.of("SHA-256"))).isEqualTo(Value.FALSE);
    }

    @Test
    @DisplayName("a fingerprint matches in lower case and in upper case")
    void whenMatchesFingerprintThenIsCaseInsensitive() throws CertificateException, NoSuchAlgorithmException {
        val cert        = CertificateUtils.parseCertificate(cthulhuCertPem);
        val digest      = MessageDigest.getInstance("SHA-256");
        val fingerprint = HexFormat.of().formatHex(digest.digest(cert.getEncoded()));

        assertThat(List.of(fingerprint.toLowerCase(), fingerprint.toUpperCase()))
                .allSatisfy(variant -> assertThat(X509FunctionLibrary.matchesFingerprint(Value.of(cthulhuCertPem),
                        Value.of(variant), Value.of("SHA-256"))).isEqualTo(Value.TRUE));
    }

    @Test
    @DisplayName("the subject alternative names of a certificate without them are an empty array")
    void whenExtractSubjectAltNamesWithNoSansThenReturnsEmptyArray() {
        val result = X509FunctionLibrary.extractSubjectAltNames(Value.of(cthulhuCertPem));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isInstanceOf(ArrayValue.class);
    }

    @Test
    @DisplayName("the subject alternative names of a certificate are listed with type and value")
    void whenExtractSubjectAltNamesWithSansThenReturnsSanList() {
        val result = X509FunctionLibrary.extractSubjectAltNames(Value.of(certWithSansPem));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat(((ArrayValue) actual)).isNotEmpty());

        val firstSan = (ObjectValue) ((ArrayValue) result).getFirst();
        assertThat(firstSan).satisfies(actual -> assertThat(actual.containsKey("type")).isTrue(),
                actual -> assertThat(actual.containsKey("value")).isTrue());
    }

    static Stream<Arguments> dnsNamesOfCertificateWithSans() {
        return Stream.of(arguments("a DNS name in the subject alternative names matches", DEFAULT_DNS_1, Value.TRUE),
                arguments("a DNS name the certificate does not contain does not match", "miskatonic-university.edu",
                        Value.FALSE),
                arguments("a DNS name in upper case matches", "RITUAL-CHAMBER.RLYEH.DEEP", Value.TRUE),
                arguments("a DNS name in mixed case matches", "Ritual-Chamber.Rlyeh.Deep", Value.TRUE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dnsNamesOfCertificateWithSans")
    @DisplayName("a DNS name matches the subject alternative names regardless of its letter case")
    void whenHasDnsNameThenMatchesSubjectAlternativeNamesCaseInsensitive(String description, String dnsName,
            Value expected) {
        val result = X509FunctionLibrary.hasDnsName((TextValue) Value.of(certWithSansPem),
                (TextValue) Value.of(dnsName));

        assertThat(result).isEqualTo(expected);
    }

    static Stream<Arguments> dnsNamesOfGeneratedCertificates() {
        return Stream.of(
                arguments("a DNS name only in the common name of the subject does not match",
                        "CN=secure.rlyeh.deep,O=CN Only Services,C=US", null, "secure.rlyeh.deep", Value.FALSE),
                arguments("a DNS name in a subject alternative name matches although the common name differs",
                        "CN=other.rlyeh.deep,O=SAN Services,C=US", new String[] { "secure.rlyeh.deep" },
                        "secure.rlyeh.deep", Value.TRUE),
                arguments("a wildcard DNS name matches a name one label below it",
                        "CN=*.rlyeh.deep,O=Wildcard Services,C=US", new String[] { "*.rlyeh.deep" },
                        "temple.rlyeh.deep", Value.TRUE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dnsNamesOfGeneratedCertificates")
    @DisplayName("a DNS name matches only the subject alternative names of a certificate")
    void whenHasDnsNameThenOnlySubjectAlternativeNamesMatch(String description, String subjectDn, String[] dnsNames,
            String targetName, Value expected) throws OperatorCreationException, CertificateException, IOException {
        val cert = generateCertificate(subjectDn, REFERENCE.minus(1, ChronoUnit.DAYS),
                REFERENCE.plus(365, ChronoUnit.DAYS), dnsNames != null, dnsNames);
        val pem  = toPem(cert);

        val result = X509FunctionLibrary.hasDnsName((TextValue) Value.of(pem), (TextValue) Value.of(targetName));

        assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} vs {1} -> {2}")
    @DisplayName("a wildcard DNS name follows the label rules of RFC 9525")
    @CsvSource({
            // RFC 9525: wildcard spanning a public suffix or TLD must be rejected.
            "*.com,           evil.com,        false",
            // RFC 9525: single leftmost-label substitution, exactly one extra label.
            "*.example.com,   a.example.com,   true",
            // RFC 9525: wildcard substitutes exactly one label, never multiple.
            "*.example.com,   a.b.example.com, false",
            // RFC 9525: the wildcard substitutes a label, which is never empty.
            "*.example.com,   .example.com,    false" })
    void whenHasDnsNameWithWildcardThenFollowsRfc9525LabelRules(String wildcardName, String targetName,
            boolean expectedMatch) throws OperatorCreationException, CertificateException, IOException {
        val now      = REFERENCE;
        val cert     = generateCertificate("CN=" + wildcardName + ",O=Wildcard Services,C=US",
                now.minus(1, ChronoUnit.DAYS), now.plus(365, ChronoUnit.DAYS), true, new String[] { wildcardName });
        val pem      = toPem(cert);
        val expected = expectedMatch ? Value.TRUE : Value.FALSE;

        val result = X509FunctionLibrary.hasDnsName((TextValue) Value.of(pem), (TextValue) Value.of(targetName));

        assertThat(result).isEqualTo(expected);
    }

    static Stream<Arguments> ipAddressesOfCertificates() {
        return Stream.of(
                arguments("an IP address in the subject alternative names matches", certWithSansPem, DEFAULT_IP,
                        Value.TRUE),
                arguments("an IP address the certificate does not contain does not match", certWithSansPem, "10.0.0.1",
                        Value.FALSE),
                arguments("an IP address never matches a certificate without subject alternative names", cthulhuCertPem,
                        DEFAULT_IP, Value.FALSE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ipAddressesOfCertificates")
    @DisplayName("an IP address matches only the subject alternative names of a certificate")
    void whenHasIpAddressThenOnlySubjectAlternativeNamesMatch(String description, String certPem, String ipAddress,
            Value expected) {
        val result = X509FunctionLibrary.hasIpAddress((TextValue) Value.of(certPem), (TextValue) Value.of(ipAddress));

        assertThat(result).isEqualTo(expected);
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

    @ParameterizedTest(name = "{0}")
    @DisplayName("a certificate is valid only at a time within its validity period")
    @CsvSource({ "1, DAYS, true, Within validity period", "-365, DAYS, false, Before validity start",
            "400, DAYS, false, After validity end" })
    void whenIsValidAtWithVariousTimestampsThenReturnsExpectedResult(long amount, ChronoUnit unit, boolean expected,
            String description) {
        val timestamp = REFERENCE.plus(amount, unit).toString();
        val result    = X509FunctionLibrary.isValidAt((TextValue) Value.of(cthulhuCertPem),
                (TextValue) Value.of(timestamp));

        assertThat(result).as(description).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("a timestamp that cannot be read yields an error")
    @ValueSource(strings = { "not-a-timestamp", "invalid-format", "2024-13-45T99:99:99Z" })
    void whenIsValidAtWithInvalidTimestampThenReturnsError(String timestamp) {
        val result = X509FunctionLibrary.isValidAt((TextValue) Value.of(cthulhuCertPem),
                (TextValue) Value.of(timestamp));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("boundaryTimestamps")
    @DisplayName("a certificate is valid at the start and at the end of its validity period")
    void whenIsValidAtAtBoundariesThenIsValid(Function<TextValue, Value> extractDate) {
        val timestamp = ((TextValue) extractDate.apply((TextValue) Value.of(cthulhuCertPem))).value();
        val result    = X509FunctionLibrary.isValidAt((TextValue) Value.of(cthulhuCertPem),
                (TextValue) Value.of(timestamp));

        assertThat(result).isEqualTo(Value.TRUE);
    }

    static Stream<Arguments> boundaryTimestamps() {
        return Stream.of(
                arguments(named("start of the validity period",
                        (Function<TextValue, Value>) X509FunctionLibrary::extractNotBefore)),
                arguments(named("end of the validity period",
                        (Function<TextValue, Value>) X509FunctionLibrary::extractNotAfter)));
    }

    @MethodSource("unicodeDns")
    @ParameterizedTest(name = "{1}")
    @DisplayName("a subject in a non Latin script is parsed and extracted")
    void whenParseAndExtractWithVariousUnicodeScriptsThenSucceeds(String dn, String description)
            throws OperatorCreationException, CertificateException, IOException {
        val cert = generateCertificate(dn, REFERENCE.minus(1, ChronoUnit.DAYS), REFERENCE.plus(365, ChronoUnit.DAYS),
                false, null);
        val pem  = toPem(cert);

        val parseResult   = X509FunctionLibrary.parseCertificate((TextValue) Value.of(pem));
        val extractResult = X509FunctionLibrary.extractSubjectDn((TextValue) Value.of(pem));

        assertThat(List.of(parseResult, extractResult)).as(description)
                .allSatisfy(result -> assertThat(result).isNotInstanceOf(ErrorValue.class));
    }

    static Stream<Arguments> unicodeDns() {
        return Stream.of(
                // Chinese: "CN=Cthulhu Accounting Services,O=Rlyeh Deep Ones LLC,C=CN"
                arguments("CN=克苏鲁会计服务,O=拉莱耶深潜者有限责任公司,C=CN", "Chinese"),
                // Russian: "CN=Yog-Sothoth,O=Gates,C=RU"
                arguments("CN=Йог-Сотот,O=Врата,C=RU", "Russian"),
                // Japanese: "CN=Yog-Sothoth,O=Beyond the Gate,C=JP"
                arguments("CN=ヨグ-ソトース,O=門の向こう,C=JP", "Japanese"),
                // Arabic: "CN=Yog-Sothoth,O=Beyond the Gate,C=SA"
                arguments("CN=يوغ سوثوث,O=ما وراء البوابة,C=SA", "Arabic"),
                // Greek: "CN=Yog-Sothoth,O=Beyond the Gate,C=GR"
                arguments("CN=Γιογκ-Σόθοθ,O=Πέρα από την Πύλη,C=GR", "Greek"));
    }

    @Test
    @DisplayName("a certificate valid for two hours is valid only within them")
    void whenIsValidAtWithCertValidForOneHourThenHandlesCorrectly()
            throws OperatorCreationException, CertificateException, IOException {
        val now     = REFERENCE;
        val cert    = generateCertificate(CTHULHU_DN, now.minus(1, ChronoUnit.HOURS), now.plus(1, ChronoUnit.HOURS),
                false, null);
        val certPem = toPem(cert);

        val validNow    = X509FunctionLibrary.isValidAt((TextValue) Value.of(certPem),
                (TextValue) Value.of(now.toString()));
        val validBefore = X509FunctionLibrary.isValidAt((TextValue) Value.of(certPem),
                (TextValue) Value.of(now.minus(2, ChronoUnit.HOURS).toString()));
        val validAfter  = X509FunctionLibrary.isValidAt((TextValue) Value.of(certPem),
                (TextValue) Value.of(now.plus(2, ChronoUnit.HOURS).toString()));

        assertThat(List.of(validBefore, validNow, validAfter)).containsExactly(Value.FALSE, Value.TRUE, Value.FALSE);
    }

    @Nested
    @DisplayName("IPv6 and multi-valued RDN correctness")
    class AddressAndDistinguishedNameNormalization {

        @ParameterizedTest(name = "{2}")
        @DisplayName("an IPv6 address matches in every equivalent notation")
        @MethodSource("io.sapl.functions.libraries.X509FunctionLibraryTests#equivalentIpv6Forms")
        void whenHasIpAddressWithEquivalentIpv6FormThenReturnsTrue(String certificateIp, String policyIp,
                String description) throws Exception {
            val cert = generateCertificateWithIpSan(certificateIp);
            val pem  = toPem(cert);

            val result = X509FunctionLibrary.hasIpAddress((TextValue) Value.of(pem), (TextValue) Value.of(policyIp));

            assertThat(result).as(description).isEqualTo(Value.TRUE);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "300.300.300.300", "192.168.1.256", "999.0.0.1" })
        @DisplayName("out-of-range dotted quad never triggers DNS name resolution and does not match")
        void whenHasIpAddressWithOutOfRangeQuadThenNoNameResolutionAndNoMatch(String maliciousIp) throws Exception {
            val cert = generateCertificateWithIpSan(DEFAULT_IP);
            val pem  = toPem(cert);

            try (MockedStatic<InetAddress> inetAddressMock = mockStatic(InetAddress.class, CALLS_REAL_METHODS)) {
                val result = X509FunctionLibrary.hasIpAddress((TextValue) Value.of(pem),
                        (TextValue) Value.of(maliciousIp));

                inetAddressMock.verify(() -> InetAddress.getByName(maliciousIp), never());
                assertThat(result).isEqualTo(Value.FALSE);
            }
        }

        @ParameterizedTest(name = "{1}")
        @MethodSource("io.sapl.functions.libraries.X509FunctionLibraryTests#multiValuedRdnSubjects")
        @DisplayName("the common name of a multi-valued RDN is extracted without the other attributes")
        void whenExtractCommonNameWithMultiValuedRdnThenReturnsBareCommonName(String subjectDn, String expectedCn)
                throws Exception {
            val cert = generateCertificate(subjectDn, REFERENCE.minus(1, ChronoUnit.DAYS),
                    REFERENCE.plus(365, ChronoUnit.DAYS), false, null);
            val pem  = toPem(cert);

            val result = X509FunctionLibrary.extractCommonName((TextValue) Value.of(pem));

            assertThat(result).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                    .isEqualTo(expectedCn);
        }

        @Test
        @DisplayName("an escaped comma in the common name is extracted unescaped")
        void whenExtractCommonNameWithEscapedSeparatorThenReturnsUnescapedValue() throws Exception {
            val cert = generateCertificate("CN=evil\\,corp,O=Acme,C=US", REFERENCE.minus(1, ChronoUnit.DAYS),
                    REFERENCE.plus(365, ChronoUnit.DAYS), false, null);
            val pem  = toPem(cert);

            val result = X509FunctionLibrary.extractCommonName((TextValue) Value.of(pem));

            assertThat(result).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                    .isEqualTo("evil,corp");
        }
    }

    static Stream<Arguments> equivalentIpv6Forms() {
        return Stream.of(arguments("::1", "0:0:0:0:0:0:0:1", "Compressed vs expanded loopback"),
                arguments("2001:db8::1", "2001:0db8:0000:0000:0000:0000:0000:0001", "Compressed vs fully expanded"),
                arguments("2001:DB8::ABCD", "2001:db8::abcd", "Uppercase vs lowercase hex"));
    }

    static Stream<Arguments> multiValuedRdnSubjects() {
        return Stream.of(arguments("CN=trusted.example.com+OU=spoof,O=Acme,C=US", "trusted.example.com"),
                arguments("OU=spoof+CN=trusted.example.com,O=Acme,C=US", "trusted.example.com"));
    }

    private static X509Certificate generateCertificateWithIpSan(String ipAddress)
            throws OperatorCreationException, CertificateException, IOException {
        val subject     = new X500Name(AZATHOTH_DN);
        val certBuilder = new JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(System.currentTimeMillis()),
                Date.from(REFERENCE.minus(1, ChronoUnit.DAYS)), Date.from(REFERENCE.plus(365, ChronoUnit.DAYS)),
                subject, keyPair.getPublic());

        certBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));

        val ipBytes       = InetAddress.getByName(ipAddress).getAddress();
        val octetString   = new DEROctetString(ipBytes);
        val ipGeneralName = new GeneralName(GeneralName.iPAddress, octetString);
        val sans          = new GeneralNames(new GeneralName[] { ipGeneralName });
        certBuilder.addExtension(Extension.subjectAlternativeName, false, sans);

        val signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val holder = certBuilder.build(signer);

        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    private static X509Certificate generateCertificate(String subjectDn, Instant notBefore, Instant notAfter,
            boolean withSans, String[] dnsNames) throws OperatorCreationException, CertificateException, IOException {
        val subject     = new X500Name(subjectDn);
        val certBuilder = new JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(System.currentTimeMillis()),
                Date.from(notBefore), Date.from(notAfter), subject, keyPair.getPublic());

        certBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));

        if (withSans) {
            val ipBytes       = InetAddress.getByName(DEFAULT_IP).getAddress();
            val octetString   = new DEROctetString(ipBytes);
            val ipGeneralName = new GeneralName(GeneralName.iPAddress, octetString);

            val dnsEntries = dnsNames != null
                    ? Stream.of(dnsNames).map(dns -> new GeneralName(GeneralName.dNSName, dns))
                            .toArray(GeneralName[]::new)
                    : new GeneralName[] { new GeneralName(GeneralName.dNSName, DEFAULT_DNS_1),
                            new GeneralName(GeneralName.dNSName, DEFAULT_DNS_2) };

            val sanEntries = new GeneralName[dnsEntries.length + 1];
            System.arraycopy(dnsEntries, 0, sanEntries, 0, dnsEntries.length);
            sanEntries[dnsEntries.length] = ipGeneralName;

            val sans = new GeneralNames(sanEntries);
            certBuilder.addExtension(Extension.subjectAlternativeName, false, sans);
        }

        val signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val holder = certBuilder.build(signer);

        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    private static String toPem(X509Certificate certificate) throws CertificateEncodingException {
        val encoded = Base64.getEncoder().encodeToString(certificate.getEncoded());
        return "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----";
    }
}
