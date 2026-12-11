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
package io.sapl.attributes.libraries.util;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.SneakyThrows;
import lombok.val;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

public class JWTTestUtility {

    static final String ERROR_UNSUPPORTED_KEY = "The type of the provided key is not supported.";

    static final long TIME_UNIT             = 2000L; // two seconds in millis
    static final long SYNCHRONOUS_TIME_UNIT = 50L; // fifty milliseconds

    static final Instant BASE_INSTANT = Instant.parse("2026-01-01T00:00:00Z");

    static final String EC  = "EC";
    static final String RSA = "RSA";

    /**
     * @return timestamp one unit before the fixed base instant as Date object
     */
    public static Date timeOneUnitBeforeNow() {
        return Date.from(BASE_INSTANT.minusMillis(TIME_UNIT));
    }

    /**
     * @return timestamp one unit after the fixed base instant as Date object
     */
    public static Date timeOneUnitAfterNow() {
        return Date.from(BASE_INSTANT.plusMillis(TIME_UNIT));
    }

    /**
     * @return timestamp three units after the fixed base instant as Date object
     */
    static Date timeThreeUnitsAfterNow() {
        return Date.from(BASE_INSTANT.plusMillis(3 * TIME_UNIT));
    }

    /**
     * @return time interval of two units as Duration object
     */
    public static Duration twoUnitDuration() {
        return Duration.ofMillis(2 * TIME_UNIT);
    }

    /**
     * @return time interval of two synchronous units as Duration object
     */
    static Duration twoSynchronousUnitDuration() {
        return Duration.ofMillis(2 * SYNCHRONOUS_TIME_UNIT);
    }

    public static TextValue buildAndSignJwt(JWSHeader header, JWTClaimsSet claims, KeyPair keyPair)
            throws JOSEException {
        JWSSigner signer;
        if (EC.equalsIgnoreCase(keyPair.getPrivate().getAlgorithm())) {
            signer = new ECDSASigner((ECPrivateKey) keyPair.getPrivate());
        } else if (RSA.equalsIgnoreCase(keyPair.getPrivate().getAlgorithm())) {
            signer = new RSASSASigner(keyPair.getPrivate());
        } else
            throw new UnsupportedOperationException(ERROR_UNSUPPORTED_KEY);

        SignedJWT signedJwt = new SignedJWT(header, claims);
        signedJwt.sign(signer);
        return (TextValue) Value.of(signedJwt.serialize());
    }

    public static TextValue buildAndSignHmacJwt(JWSHeader header, JWTClaimsSet claims, SecretKey secretKey)
            throws JOSEException {
        val signer    = new MACSigner(secretKey);
        val signedJwt = new SignedJWT(header, claims);
        signedJwt.sign(signer);
        return (TextValue) Value.of(signedJwt.serialize());
    }

    public static String encodeSecretKey(SecretKey secretKey) {
        return Base64.getUrlEncoder().encodeToString(secretKey.getEncoded());
    }

    /**
     * @return the base64url text of some bytes, without padding
     */
    public static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * @return the base64url text of the UTF-8 bytes of a text, without padding
     */
    public static String base64Url(String text) {
        return base64Url(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @return the ES256 signature of some bytes as base64url, without padding
     */
    @SneakyThrows
    public static String es256Signature(byte[] signed, PrivateKey key) {
        val signature = Signature.getInstance("SHA256withECDSAinP1363Format");
        signature.initSign(key);
        signature.update(signed);
        return base64Url(signature.sign());
    }

    /**
     * Builds a token from two parts as they are, signed with ES256 over exactly
     * their text. The parts need not be what a library would write.
     *
     * @return the token in compact form
     */
    public static String es256TokenOfParts(String headerPart, String payloadPart, PrivateKey key) {
        val signedText = headerPart + "." + payloadPart;
        return signedText + "." + es256Signature(signedText.getBytes(StandardCharsets.UTF_8), key);
    }

    /**
     * Builds a token from the bytes of a header and of a payload as they are,
     * signed with ES256.
     *
     * @return the token in compact form
     */
    public static String es256TokenOf(byte[] header, byte[] payload, PrivateKey key) {
        return es256TokenOfParts(base64Url(header), base64Url(payload), key);
    }

    /**
     * Builds a token from the JSON of a header and of a payload as they are,
     * signed with ES256.
     *
     * @return the token in compact form
     */
    public static String es256TokenOf(String header, String payload, PrivateKey key) {
        return es256TokenOf(header.getBytes(StandardCharsets.UTF_8), payload.getBytes(StandardCharsets.UTF_8), key);
    }

    /**
     * Builds a token from the JSON of a header and of a payload as they are,
     * signed with RS256 or PS256. No library is asked whether the key may sign.
     *
     * @return the token in compact form
     */
    @SneakyThrows
    public static String rsaTokenOf(String algorithm, String header, String payload, PrivateKey key) {
        val isPss     = "PS256".equals(algorithm);
        val signature = Signature.getInstance(isPss ? "RSASSA-PSS" : "SHA256withRSA");
        if (isPss) {
            signature.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
        }
        val signedText = base64Url(header) + "." + base64Url(payload);
        signature.initSign(key);
        signature.update(signedText.getBytes(StandardCharsets.UTF_8));
        return signedText + "." + base64Url(signature.sign());
    }

    public static TextValue replacePayload(TextValue signedJWT, JWTClaimsSet tamperedPayload) {
        val parts       = signedJWT.value().split("\\.");
        val tamperedJWT = parts[0] + "." + tamperedPayload.toPayload().toBase64URL().toString() + "." + parts[2];
        return (TextValue) Value.of(tamperedJWT);
    }

}
