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
package io.sapl.attributes.libraries;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.functions.libraries.X509FunctionLibrary;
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
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.function.BiFunction;

@DisplayName("X509PolicyInformationPoint (vnext)")
class X509PolicyInformationPointTests {

    private static final String  CTHULHU_DN     = "CN=Cthulhu Accounting Services,O=Rlyeh Deep Ones LLC,C=US";
    private static final String  YOG_SOTHOTH_DN = "CN=Yog-Sothoth Time Services,O=Beyond the Gate,C=XX";
    private static final Instant NOW            = Instant.parse("2025-06-15T12:00:00Z");

    /**
     * RFC 5280 "no well-defined expiration date" value (99991231235959Z),
     * routinely used as the notAfter of long-lived CA root certificates.
     */
    private static final Instant RFC5280_NO_EXPIRATION = Instant.parse("9999-12-31T23:59:59Z");

    private static final Instant NOT_BEFORE = NOW.minus(1, ChronoUnit.DAYS);
    private static final Instant NOT_AFTER  = NOW.plus(30, ChronoUnit.SECONDS);

    private static final Named<Instant> BEFORE_NOT_BEFORE = named("one nanosecond before notBefore",
            NOT_BEFORE.minusNanos(1));
    private static final Named<Instant> AT_NOT_BEFORE     = named("at notBefore", NOT_BEFORE);
    private static final Named<Instant> BEFORE_NOT_AFTER  = named("one nanosecond before notAfter",
            NOT_AFTER.minusNanos(1));
    private static final Named<Instant> AT_NOT_AFTER      = named("at notAfter", NOT_AFTER);
    private static final Named<Instant> AFTER_NOT_AFTER   = named("one nanosecond after notAfter",
            NOT_AFTER.plusNanos(1));

    /**
     * How long a test waits for a value that must not come.
     */
    private static final Duration PATIENCE = Duration.ofMillis(200);

    private static final Named<BiFunction<X509PolicyInformationPoint, TextValue, Stream<Value>>> IS_CURRENTLY_VALID = named(
            "isCurrentlyValid", X509PolicyInformationPoint::isCurrentlyValid);
    private static final Named<BiFunction<X509PolicyInformationPoint, TextValue, Stream<Value>>> IS_EXPIRED         = named(
            "isExpired", X509PolicyInformationPoint::isExpired);

    /**
     * Valid from 2025-06-14T12:00:00Z, and its notAfter is the GeneralizedTime
     * 20250615120030.5Z.
     */
    private static final String EXPIRES_AT_A_FRACTION_OF_A_SECOND = """
            -----BEGIN CERTIFICATE-----
            MIIBpTCCAUygAwIBAgICA/QwCgYIKoZIzj0EAwIwUTEkMCIGA1UEAwwbQ3RodWxo
            dSBBY2NvdW50aW5nIFNlcnZpY2VzMRwwGgYDVQQKDBNSbHllaCBEZWVwIE9uZXMg
            TExDMQswCQYDVQQGEwJVUzAiFw0yNTA2MTQxMjAwMDBaGBEyMDI1MDYxNTEyMDAz
            MC41WjBRMSQwIgYDVQQDDBtDdGh1bGh1IEFjY291bnRpbmcgU2VydmljZXMxHDAa
            BgNVBAoME1JseWVoIERlZXAgT25lcyBMTEMxCzAJBgNVBAYTAlVTMFkwEwYHKoZI
            zj0CAQYIKoZIzj0DAQcDQgAE4v/qf1iGw6RIxWMFJjgH3K4pjTGyeDUU2zz4RKVj
            FHY1ZANXgi9c9DyOY8HrOD05gIDezFj49KqtzXEhdWXnRqMQMA4wDAYDVR0TAQH/
            BAIwADAKBggqhkjOPQQDAgNHADBEAiAxZmMbnyOwGMox4AeCdSp9Tz1bYcSHNoPG
            PIJlMq3OwAIgP8k7x8D+iqr6Pp11hKFSEsf9BFpyMhpK3rT+91rHtVE=
            -----END CERTIFICATE-----
            """;

    /**
     * Valid from 1950-01-01T00:00:00Z to 2026-06-15T12:00:00Z.
     */
    private static final String VALID_SINCE_1950 = """
            -----BEGIN CERTIFICATE-----
            MIIBojCCAUigAwIBAgICA/MwCgYIKoZIzj0EAwIwUTEkMCIGA1UEAwwbQ3RodWxo
            dSBBY2NvdW50aW5nIFNlcnZpY2VzMRwwGgYDVQQKDBNSbHllaCBEZWVwIE9uZXMg
            TExDMQswCQYDVQQGEwJVUzAeFw01MDAxMDEwMDAwMDBaFw0yNjA2MTUxMjAwMDBa
            MFExJDAiBgNVBAMMG0N0aHVsaHUgQWNjb3VudGluZyBTZXJ2aWNlczEcMBoGA1UE
            CgwTUmx5ZWggRGVlcCBPbmVzIExMQzELMAkGA1UEBhMCVVMwWTATBgcqhkjOPQIB
            BggqhkjOPQMBBwNCAATi/+p/WIbDpEjFYwUmOAfcrimNMbJ4NRTbPPhEpWMUdjVk
            A1eCL1z0PI5jwes4PTmAgN7MWPj0qq3NcSF1ZedGoxAwDjAMBgNVHRMBAf8EAjAA
            MAoGCCqGSM49BAMCA0gAMEUCIE+kDP3JH6r7c3tR1pBsNZxMSRHYE1pVW4/pYOJh
            VS0ZAiEAjx/rlpqUrY0WnPcb9yzZHqCCcvai+joUBugGkufpjQc=
            -----END CERTIFICATE-----
            """;

    private static KeyPair keyPair;

    @BeforeAll
    static void setup() throws NoSuchAlgorithmException {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        keyPair = keyPairGenerator.generateKeyPair();
    }

    @Nested
    @DisplayName("isCurrentlyValid")
    class IsCurrentlyValid {

        @Test
        @DisplayName("when cert is currently valid then emits true")
        void whenCertIsCurrentlyValidThenEmitsTrue()
                throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(
                    generateCertificate(CTHULHU_DN, NOW.minus(1, ChronoUnit.DAYS), NOW.plus(365, ChronoUnit.DAYS)));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
            }
        }

        @Test
        @DisplayName("when cert is expired then emits false and completes")
        void whenCertIsExpiredThenEmitsFalse() throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(generateCertificate(YOG_SOTHOTH_DN, NOW.minus(365, ChronoUnit.DAYS),
                    NOW.minus(1, ChronoUnit.DAYS)));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when cert is not yet valid then emits false then true at notBefore")
        void whenCertIsNotYetValidThenEmitsFalseThenTrueAtNotBefore()
                throws OperatorCreationException, CertificateException, IOException {
            val notBefore = NOW.plus(10, ChronoUnit.SECONDS);
            val notAfter  = NOW.plus(60, ChronoUnit.SECONDS);
            val certPem   = toPem(generateCertificate(CTHULHU_DN, notBefore, notAfter));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE);
                scheduler.advanceTo(notBefore);
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
            }
        }

        @Test
        @DisplayName("when cert is valid then emits true then false at the first instant after notAfter")
        void whenCertIsValidThenEmitsTrueThenFalseAfterNotAfter()
                throws OperatorCreationException, CertificateException, IOException {
            val notAfter  = NOW.plus(30, ChronoUnit.SECONDS);
            val certPem   = toPem(generateCertificate(CTHULHU_DN, NOW.minus(1, ChronoUnit.DAYS), notAfter));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                scheduler.advanceTo(notAfter.plusNanos(1));
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when cert is not yet valid then emits all three transitions")
        void whenCertIsNotYetValidThenEmitsAllTransitions()
                throws OperatorCreationException, CertificateException, IOException {
            val notBefore = NOW.plus(10, ChronoUnit.SECONDS);
            val notAfter  = NOW.plus(60, ChronoUnit.SECONDS);
            val certPem   = toPem(generateCertificate(CTHULHU_DN, notBefore, notAfter));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE);
                scheduler.advanceTo(notBefore);
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                scheduler.advanceTo(notAfter.plusNanos(1));
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when cert ends at the instant it starts then it is valid at exactly that instant")
        void whenCertEndsWhenItStartsThenValidAtExactlyThatInstant()
                throws OperatorCreationException, CertificateException, IOException {
            val onlyInstant = NOW.plus(10, ChronoUnit.SECONDS);
            val certPem     = toPem(generateCertificate(CTHULHU_DN, onlyInstant, onlyInstant));
            val clock       = new MutableClock(NOW);
            val scheduler   = new TestTimeScheduler(NOW);
            val sut         = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE);
                scheduler.advanceTo(onlyInstant);
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                scheduler.advanceTo(onlyInstant.plusNanos(1));
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when cert that ends at the instant it starts is read at that instant then emits true then false")
        void whenCertEndsWhenItStartsAndIsReadAtThatInstantThenEmitsTrueThenFalse()
                throws OperatorCreationException, CertificateException, IOException {
            val onlyInstant = NOW.plus(10, ChronoUnit.SECONDS);
            val certPem     = toPem(generateCertificate(CTHULHU_DN, onlyInstant, onlyInstant));
            val clock       = new MutableClock(onlyInstant);
            val scheduler   = new TestTimeScheduler(onlyInstant);
            val sut         = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                scheduler.advanceTo(onlyInstant.plusNanos(1));
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when cert validity window is inverted then never emits true")
        void whenCertValidityWindowIsInvertedThenNeverEmitsTrue()
                throws OperatorCreationException, CertificateException, IOException {
            val notBefore = NOW.plus(10, ChronoUnit.SECONDS);
            val notAfter  = NOW.plus(5, ChronoUnit.SECONDS);
            val certPem   = toPem(generateCertificate(CTHULHU_DN, notBefore, notAfter));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when PEM is malformed then emits error")
        void whenCertPemIsMalformedThenEmitsError() {
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isCurrentlyValid(Value.of("Ph'nglui mglw'nafh Cthulhu R'lyeh"))) {
                StreamAssertions.assertThat(stream).awaitsNext(v -> {
                    if (!(v instanceof ErrorValue)) {
                        throw new AssertionError("Expected ErrorValue, got: " + v);
                    }
                }).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when valid cert has far-future notAfter then emits true without crashing the PIP")
        void whenValidCertHasFarFutureNotAfterThenEmitsTrueWithoutCrashing()
                throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(
                    generateCertificate(CTHULHU_DN, NOW.minus(1, ChronoUnit.DAYS), RFC5280_NO_EXPIRATION));
            val clock     = new MutableClock(NOW);
            val scheduler = new RealTimeScheduler(clock);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            assertThatCode(() -> {
                try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                    StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                }
            }).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("when not-yet-valid cert has far-future notAfter then emits false without crashing the PIP")
        void whenNotYetValidCertHasFarFutureNotAfterThenEmitsFalseWithoutCrashing()
                throws OperatorCreationException, CertificateException, IOException {
            val notBefore = NOW.plus(10, ChronoUnit.SECONDS);
            val certPem   = toPem(generateCertificate(CTHULHU_DN, notBefore, RFC5280_NO_EXPIRATION));
            val clock     = new MutableClock(NOW);
            val scheduler = new RealTimeScheduler(clock);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            assertThatCode(() -> {
                try (val stream = sut.isCurrentlyValid(Value.of(certPem))) {
                    StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE);
                }
            }).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("isExpired")
    class IsExpired {

        @Test
        @DisplayName("when cert is valid then isExpired emits false")
        void whenCertIsValidThenIsExpiredEmitsFalse()
                throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(
                    generateCertificate(CTHULHU_DN, NOW.minus(1, ChronoUnit.DAYS), NOW.plus(365, ChronoUnit.DAYS)));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isExpired(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.FALSE);
            }
        }

        @Test
        @DisplayName("when cert is expired then isExpired emits true")
        void whenCertIsExpiredThenIsExpiredEmitsTrue()
                throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(generateCertificate(YOG_SOTHOTH_DN, NOW.minus(365, ChronoUnit.DAYS),
                    NOW.minus(1, ChronoUnit.DAYS)));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isExpired(Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("when PEM is malformed then isExpired emits error")
        void whenCertPemIsMalformedThenIsExpiredEmitsError() {
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = sut.isExpired(Value.of("not a certificate"))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(2)).awaitsNext(v -> {
                    if (!(v instanceof ErrorValue)) {
                        throw new AssertionError("Expected ErrorValue, got: " + v);
                    }
                }).awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("end of the validity period")
    class EndOfValidityPeriod {

        @ParameterizedTest(name = "{0} opened {1} tells {2}")
        @MethodSource("io.sapl.attributes.libraries.X509PolicyInformationPointTests#firstValuesAroundNotAfter")
        @DisplayName("the first value of an attribute opened around notAfter is the one value of that instant")
        void whenOpenedAroundNotAfterThenTellsTheOneValueOfThatInstant(
                BiFunction<X509PolicyInformationPoint, TextValue, Stream<Value>> attribute, Instant openedAt,
                Value expected) throws OperatorCreationException, CertificateException, IOException {
            val certPem = toPem(generateCertificate(CTHULHU_DN, NOT_BEFORE, NOT_AFTER));
            val sut     = new X509PolicyInformationPoint(new MutableClock(openedAt), new TestTimeScheduler(openedAt));

            try (val stream = attribute.apply(sut, Value.of(certPem))) {
                assertThat(toldBy(stream)).containsExactly(expected);
            }
        }

        @ParameterizedTest(name = "{0} opened before tells {3} when the clock is {2}")
        @DisplayName("when the clock passes notAfter then the change comes at the first instant after it")
        @MethodSource("io.sapl.attributes.libraries.X509PolicyInformationPointTests#changesAroundNotAfter")
        void whenClockPassesNotAfterThenChangeComesAtTheFirstInstantAfterIt(
                BiFunction<X509PolicyInformationPoint, TextValue, Stream<Value>> attribute, Value whileValid,
                Instant later, List<Value> expected)
                throws OperatorCreationException, CertificateException, IOException {
            val certPem   = toPem(generateCertificate(CTHULHU_DN, NOT_BEFORE, NOT_AFTER));
            val clock     = new MutableClock(NOW);
            val scheduler = new TestTimeScheduler(NOW);
            val sut       = new X509PolicyInformationPoint(clock, scheduler);

            try (val stream = attribute.apply(sut, Value.of(certPem))) {
                StreamAssertions.assertThat(stream).awaitsNext(whileValid);
                clock.setInstant(later);
                scheduler.advanceTo(later);
                assertThat(toldBy(stream)).isEqualTo(expected);
            }
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("an attribute opened at a boundary agrees with the function isValidAt")
        @MethodSource("io.sapl.attributes.libraries.X509PolicyInformationPointTests#boundaryInstants")
        void whenOpenedAtBoundaryThenAgreesWithFunctionIsValidAt(Instant instant)
                throws OperatorCreationException, CertificateException, IOException {
            val certPem         = Value.of(toPem(generateCertificate(CTHULHU_DN, NOT_BEFORE, NOT_AFTER)));
            val sut             = new X509PolicyInformationPoint(new MutableClock(instant),
                    new TestTimeScheduler(instant));
            val validByFunction = X509FunctionLibrary.isValidAt(certPem, Value.of(instant.toString()));

            try (val stream = sut.isCurrentlyValid(certPem)) {
                assertThat(toldBy(stream)).containsExactly(validByFunction);
            }
        }
    }

    @Nested
    @DisplayName("certificate encodings")
    class CertificateEncodings {

        @ParameterizedTest(name = "{0}")
        @DisplayName("when the text is no certificate in a supported encoding then emits error")
        @MethodSource("io.sapl.attributes.libraries.X509PolicyInformationPointTests#textsInUnsupportedEncodings")
        void whenTextIsInUnsupportedEncodingThenEmitsError(String description, String text) {
            val sut = new X509PolicyInformationPoint(new MutableClock(NOW), new TestTimeScheduler(NOW));

            try (val stream = sut.isCurrentlyValid(Value.of(text))) {
                assertThat(toldBy(stream)).as(description).singleElement().isInstanceOf(ErrorValue.class);
            }
        }

        @Test
        @DisplayName("when the validity starts before 1970 then the certificate is read")
        void whenValidityStartsBefore1970ThenCertificateIsRead() {
            val sut = new X509PolicyInformationPoint(new MutableClock(NOW), new TestTimeScheduler(NOW));

            try (val stream = sut.isCurrentlyValid(Value.of(VALID_SINCE_1950))) {
                assertThat(toldBy(stream)).containsExactly(Value.TRUE);
            }
        }
    }

    @Nested
    @DisplayName("broker registration")
    class StoreRegistration {

        @Test
        @DisplayName("loads under the x509 namespace without errors")
        void whenLoadedIntoStoreThenRegistersUnderX509Namespace() {
            try (val broker = new PolicyInformationPointAttributeBroker()) {
                val handle = broker
                        .load(new X509PolicyInformationPoint(new MutableClock(NOW), new TestTimeScheduler(NOW)));

                assertThat(handle.pipName()).isEqualTo(X509PolicyInformationPoint.NAME);
                assertThat(handle.isLoaded()).isTrue();
                assertThat(broker.catalog()).containsExactly(handle);
            }
        }
    }

    static List<Arguments> firstValuesAroundNotAfter() {
        return List.of(arguments(IS_CURRENTLY_VALID, BEFORE_NOT_AFTER, Value.TRUE),
                arguments(IS_CURRENTLY_VALID, AT_NOT_AFTER, Value.TRUE),
                arguments(IS_CURRENTLY_VALID, AFTER_NOT_AFTER, Value.FALSE),
                arguments(IS_EXPIRED, BEFORE_NOT_AFTER, Value.FALSE), arguments(IS_EXPIRED, AT_NOT_AFTER, Value.FALSE),
                arguments(IS_EXPIRED, AFTER_NOT_AFTER, Value.TRUE));
    }

    static List<Arguments> changesAroundNotAfter() {
        return List.of(arguments(IS_CURRENTLY_VALID, Value.TRUE, BEFORE_NOT_AFTER, List.of()),
                arguments(IS_CURRENTLY_VALID, Value.TRUE, AT_NOT_AFTER, List.of()),
                arguments(IS_CURRENTLY_VALID, Value.TRUE, AFTER_NOT_AFTER, List.of(Value.FALSE)),
                arguments(IS_EXPIRED, Value.FALSE, BEFORE_NOT_AFTER, List.of()),
                arguments(IS_EXPIRED, Value.FALSE, AT_NOT_AFTER, List.of()),
                arguments(IS_EXPIRED, Value.FALSE, AFTER_NOT_AFTER, List.of(Value.TRUE)));
    }

    static List<Arguments> textsInUnsupportedEncodings()
            throws OperatorCreationException, CertificateException, IOException {
        val certPem     = toPem(generateCertificate(CTHULHU_DN, NOT_BEFORE, NOT_AFTER));
        val base64OfPem = Base64.getEncoder().encodeToString(certPem.getBytes(StandardCharsets.UTF_8));
        return List.of(arguments("Base64 of a PEM text", base64OfPem),
                arguments("a GeneralizedTime with a fraction of a second", EXPIRES_AT_A_FRACTION_OF_A_SECOND));
    }

    static List<Arguments> boundaryInstants() {
        return List.of(arguments(BEFORE_NOT_BEFORE), arguments(AT_NOT_BEFORE), arguments(BEFORE_NOT_AFTER),
                arguments(AT_NOT_AFTER), arguments(AFTER_NOT_AFTER));
    }

    /**
     * The values a stream tells until it ends or the patience of the test is
     * over.
     */
    private static List<Value> toldBy(Stream<Value> stream) {
        return StreamAssertions.assertThat(stream).withinTimeout(PATIENCE).drain();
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
