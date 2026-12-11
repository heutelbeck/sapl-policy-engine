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
import lombok.val;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("KeysFunctionLibrary")
class KeysFunctionLibraryTests {

    private static final KeysFunctionLibrary KEYS      = new KeysFunctionLibrary();
    private static final Instant             REFERENCE = Instant.parse("2025-01-01T00:00:00Z");

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new KeysFunctionLibrary())).doesNotThrowAnyException();
    }

    private static String rsa2048PublicKeyPem;
    private static String rsa4096PublicKeyPem;
    private static String ecP256PublicKeyPem;
    private static String ecP384PublicKeyPem;
    private static String ecP521PublicKeyPem;
    private static String ed25519PublicKeyPem;
    private static String rsaCertificatePem;

    @BeforeAll
    static void setup() throws Exception {
        // Generate Necronomicon RSA keys with varying strengths
        val rsaGenerator = KeyPairGenerator.getInstance("RSA");
        rsaGenerator.initialize(2048);
        val rsa2048KeyPair = rsaGenerator.generateKeyPair();
        rsa2048PublicKeyPem = toPem(rsa2048KeyPair.getPublic());

        rsaGenerator.initialize(4096);
        val rsa4096KeyPair = rsaGenerator.generateKeyPair();
        rsa4096PublicKeyPem = toPem(rsa4096KeyPair.getPublic());

        // Generate eldritch EC keys across different curves
        val ecGenerator = KeyPairGenerator.getInstance("EC");

        ecGenerator.initialize(256);
        val ecP256KeyPair = ecGenerator.generateKeyPair();
        ecP256PublicKeyPem = toPem(ecP256KeyPair.getPublic());

        ecGenerator.initialize(384);
        val ecP384KeyPair = ecGenerator.generateKeyPair();
        ecP384PublicKeyPem = toPem(ecP384KeyPair.getPublic());

        ecGenerator.initialize(521);
        val ecP521KeyPair = ecGenerator.generateKeyPair();
        ecP521PublicKeyPem = toPem(ecP521KeyPair.getPublic());

        // Generate Ed25519 key used by the cult of Azathoth
        val edGenerator = KeyPairGenerator.getInstance("Ed25519");
        val edKeyPair   = edGenerator.generateKeyPair();
        ed25519PublicKeyPem = toPem(edKeyPair.getPublic());

        // Generate certificates for the Miskatonic University researchers
        rsaCertificatePem = toCertPem(generateCertificate(rsa2048KeyPair));
    }

    @Test
    void whenExtractPublicKeyFromCertificateRoundTripThenMaintainsKeyProperties() {
        val extractedKey = KEYS.publicKeyFromCertificate(Value.of(rsaCertificatePem));
        val parsedKey    = (ObjectValue) KEYS.publicKeyFromPem((TextValue) extractedKey);

        assertThat(parsedKey).containsEntry("algorithm", Value.of("RSA")).containsEntry("size", Value.of(2048));
    }

    static Stream<String> nonEcKeys() {
        return Stream.of(rsa2048PublicKeyPem, rsa4096PublicKeyPem, ed25519PublicKeyPem);
    }

    @MethodSource("nonEcKeys")
    @ParameterizedTest(name = "{0}")
    void whenExtractEcCurveWithNonEcKeyThenReturnsError(String nonEcKeyPem) {
        val result = KEYS.curveFromKey(Value.of(nonEcKeyPem));

        assertThat(result).isEqualTo(Value.error(KeysFunctionLibrary.ERROR_KEY_NOT_EC));
    }

    /* Round-trip Conversion Tests */

    static Stream<Arguments> roundTripTestCases() {
        return Stream.of(arguments(rsa2048PublicKeyPem, "RSA", "n", "e"),
                arguments(rsa4096PublicKeyPem, "RSA", "n", "e"), arguments(ecP256PublicKeyPem, "EC", "x", "y"),
                arguments(ecP384PublicKeyPem, "EC", "x", "y"), arguments(ecP521PublicKeyPem, "EC", "x", "y"),
                arguments(ed25519PublicKeyPem, "OKP", "x", null));
    }

    @MethodSource("roundTripTestCases")
    @ParameterizedTest(name = "{1} key round-trip")
    void whenKeyRoundTripPemToJwkToPemThenMaintainsKeyMaterial(String originalPem, String keyType, String param1,
            String param2) {
        val originalJwkValue = (ObjectValue) KEYS.jwkFromPublicKey(Value.of(originalPem));
        val convertedPem     = KEYS.publicKeyFromJwk(originalJwkValue);
        val finalJwkValue    = (ObjectValue) KEYS.jwkFromPublicKey((TextValue) convertedPem);

        assertThat(originalJwkValue).isNotInstanceOf(ErrorValue.class);
        assertThat(convertedPem).isNotInstanceOf(ErrorValue.class);
        assertThat(finalJwkValue).isNotInstanceOf(ErrorValue.class).containsEntry("kty", Value.of(keyType));

        // Verify key material is preserved
        assertThat(finalJwkValue.get(param1)).isEqualTo(originalJwkValue.get(param1));
        if (param2 != null) {
            assertThat(finalJwkValue.get(param2)).isEqualTo(originalJwkValue.get(param2));
        }
    }

    @Test
    void whenKeyRoundTripMultipleCyclesThenMaintainsStability() {
        var currentPem = rsa2048PublicKeyPem;

        // Perform 5 round-trips
        for (int i = 0; i < 5; i++) {
            val jwk = (ObjectValue) KEYS.jwkFromPublicKey(Value.of(currentPem));
            val pem = (TextValue) KEYS.publicKeyFromJwk(jwk);
            assertThat(pem).as("Round-trip " + i + " failed").isNotInstanceOf(ErrorValue.class);
            currentPem = pem.value();
        }

        // Verify final key still matches original
        val finalJwk    = (ObjectValue) KEYS.jwkFromPublicKey(Value.of(currentPem));
        val originalJwk = (ObjectValue) KEYS.jwkFromPublicKey(Value.of(rsa2048PublicKeyPem));

        assertThat(finalJwk).satisfies(jwk -> {
            assertThat(jwk).satisfies(actual -> assertThat(actual.get("n")).isEqualTo(originalJwk.get("n")),
                    actual -> assertThat(actual.get("e")).isEqualTo(originalJwk.get("e")));
        });
    }

    /* Integration Tests */

    @Test
    void whenCertificateExtractionConvertedToJwkAndBackThenSucceeds() {
        val extractedKey = KEYS.publicKeyFromCertificate(Value.of(rsaCertificatePem));
        val jwk          = (ObjectValue) KEYS.jwkFromPublicKey((TextValue) extractedKey);
        val reconverted  = KEYS.publicKeyFromJwk(jwk);

        assertThat(jwk).isNotInstanceOf(ErrorValue.class).containsEntry("kty", Value.of("RSA"));
        assertThat(reconverted).isNotInstanceOf(ErrorValue.class);
    }

    @Test
    void whenAllKeyOperationsUsedTogetherThenWorksSeamlessly() {
        // Parse original key
        val parsedKey = (ObjectValue) KEYS.publicKeyFromPem(Value.of(ecP256PublicKeyPem));
        assertThat(parsedKey).containsEntry("algorithm", Value.of("EC"));

        // Extract information
        val algorithm = KEYS.algorithmFromKey(Value.of(ecP256PublicKeyPem));
        val size      = KEYS.sizeFromKey(Value.of(ecP256PublicKeyPem));
        val curve     = KEYS.curveFromKey(Value.of(ecP256PublicKeyPem));

        assertThat(algorithm).isEqualTo(Value.of("EC"));
        assertThat(size).isEqualTo(Value.of(256));
        assertThat(curve).isEqualTo(Value.of("secp256r1"));

        // Convert to JWK and back to PEM
        val jwk       = (ObjectValue) KEYS.jwkFromPublicKey(Value.of(ecP256PublicKeyPem));
        val converted = (TextValue) KEYS.publicKeyFromJwk(jwk);

        assertThat(jwk).containsEntry("kty", Value.of("EC")).containsEntry("crv", Value.of("P-256"));
        assertThat(converted).isNotInstanceOf(ErrorValue.class);

        // Verify converted key has same properties
        assertThat(KEYS.algorithmFromKey(converted)).isEqualTo(algorithm);
        assertThat(KEYS.sizeFromKey(converted)).isEqualTo(size);
        assertThat(KEYS.curveFromKey(converted)).isEqualTo(curve);
    }

    /* Helper Methods */

    private static String toPem(PublicKey publicKey) {
        val encoded = Base64.getEncoder().encodeToString(publicKey.getEncoded());
        return """
                -----BEGIN PUBLIC KEY-----
                %s
                -----END PUBLIC KEY-----""".formatted(encoded);
    }

    private static String toCertPem(X509Certificate certificate) throws Exception {
        val encoded = Base64.getEncoder().encodeToString(certificate.getEncoded());
        return """
                -----BEGIN CERTIFICATE-----
                %s
                -----END CERTIFICATE-----""".formatted(encoded);
    }

    private static X509Certificate generateCertificate(KeyPair keyPair) throws Exception {
        val now       = REFERENCE;
        val notBefore = now.minus(1, ChronoUnit.DAYS);
        val notAfter  = now.plus(365, ChronoUnit.DAYS);

        val subject = new X500Name("CN=Cthulhu,O=R'lyeh Deep One Society,C=PA");

        val certBuilder = new JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(System.currentTimeMillis()),
                Date.from(notBefore), Date.from(notAfter), subject, keyPair.getPublic());

        certBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));

        val signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        val holder = certBuilder.build(signer);

        return new JcaX509CertificateConverter().getCertificate(holder);
    }

}
