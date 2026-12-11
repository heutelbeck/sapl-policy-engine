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

import com.heutelbeck.rustregex4j.IsMatch;
import com.heutelbeck.rustregex4j.Regex;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.compiler.util.LinearRegex;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * A token in the compact form of a JWS as RFC 7515 defines it: three parts of
 * base64url without padding, separated by dots. The header and the payload are
 * read by the JSON reader of the engine, so that what is checked is what a
 * policy reads.
 *
 * @param header the header
 * @param algorithm the name of the algorithm of the signature
 * @param keyId the id of the key of the signature, if the header names one
 * @param namesCriticalParameters whether the header names parameters that must
 * be understood
 * @param hasUnencodedPayload whether the header declares the payload as not
 * encoded
 * @param payload the payload, if it is a JSON object
 * @param claims the time claims, if the payload is a JSON object whose
 * registered claims are of their kinds
 * @param signingInput the text the signature is over
 * @param signature the signature as base64url
 */
record JWTToken(
        ObjectValue header,
        String algorithm,
        @Nullable String keyId,
        boolean namesCriticalParameters,
        boolean hasUnencodedPayload,
        @Nullable ObjectValue payload,
        @Nullable TimeClaims claims,
        String signingInput,
        String signature) {

    static final int MAX_HEADER_LENGTH_UTF16_UNITS = 20_000;

    private static final char BYTE_ORDER_MARK = '\uFEFF';
    private static final int NUMBER_OF_PARTS = 3;
    private static final String UNSECURED_ALGORITHM = "none";

    private static final List<String> TEXT_PARAMETERS = List.of("typ", "cty", "kid", "jku", "x5u", "x5t", "x5t#S256");
    private static final List<String> URI_PARAMETERS = List.of("jku", "x5u");

    // RFC 3986: a scheme, a colon and at least one character, all of them
    // characters a URI may hold, a percent sign only before two hex digits.
    private static final Regex ABSOLUTE_URI = LinearRegex.compileWholeTextOrRefuse(
            "[A-Za-z][A-Za-z0-9+.-]*:(?:[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=-]|%[0-9A-Fa-f]{2})+");

    // RFC 7518, 6: the parts a public key of each key type needs, and the parts
    // only a private or symmetric key has.
    private static final Map<String, List<String>> PUBLIC_KEY_PARTS = Map.of("RSA", List.of("n", "e"), "EC",
            List.of("crv", "x", "y"), "OKP", List.of("crv", "x"));
    private static final List<String> PRIVATE_KEY_PARTS = List.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");
    private static final List<String> TEXT_CLAIMS = List.of("iss", "jti");
    private static final List<String> TIME_CLAIMS = List.of("exp", "nbf", "iat");

    /**
     * The claims that bound the validity of a token, each as the number of seconds
     * since the epoch that the payload holds.
     *
     * @param expiresAt the claim {@code exp}
     * @param notBefore the claim {@code nbf}
     * @param issuedAt the claim {@code iat}
     */
    record TimeClaims(@Nullable BigDecimal expiresAt, @Nullable BigDecimal notBefore, @Nullable BigDecimal issuedAt) {}

    /**
     * Reads a text as a token. White space around the token is dropped.
     *
     * @param text the text
     * @return the token, or nothing if the text is no signed token
     */
    static Optional<JWTToken> read(String text) {
        val parts = text.trim().split("\\.", -1);
        if (parts.length != NUMBER_OF_PARTS) {
            return Optional.empty();
        }
        val headerPart    = parts[0];
        val payloadPart   = parts[1];
        val signaturePart = parts[2];
        val header        = base64Url(headerPart).flatMap(JWTToken::headerOf).orElse(null);
        if (header == null || !(header.get("alg") instanceof TextValue(var algorithm))
                || !isHeaderOfSignedToken(header, algorithm) || signaturePart.isEmpty()
                || base64Url(signaturePart).isEmpty()) {
            return Optional.empty();
        }
        val payload = base64Url(payloadPart).flatMap(JWTToken::utf8TextOf).flatMap(JWTToken::objectOf).orElse(null);
        return Optional
                .of(new JWTToken(header, algorithm, textOf(header.get("kid")), header.get("crit") instanceof ArrayValue,
                        header.get("b64") instanceof BooleanValue(var isEncoded) && !isEncoded, payload,
                        timeClaimsOf(payload), headerPart + "." + payloadPart, signaturePart));
    }

    // The bytes of a part, if the part is the one base64url text of them. A
    // decoder alone would also read padding and bits that belong to no byte.
    private static Optional<byte[]> base64Url(String part) {
        try {
            val bytes = Base64.getUrlDecoder().decode(part);
            if (Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(part)) {
                return Optional.of(bytes);
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Optional<String> utf8TextOf(byte[] utf8) {
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(utf8)).toString());
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
    }

    // A byte order mark before the JSON is skipped, as it is for JSON read from
    // bytes.
    private static Optional<ObjectValue> objectOf(String json) {
        var document = json;
        if (!document.isEmpty() && document.charAt(0) == BYTE_ORDER_MARK) {
            document = document.substring(1);
        }
        if (ValueJsonMarshaller.json(document) instanceof ObjectValue object) {
            return Optional.of(object);
        }
        return Optional.empty();
    }

    private static Optional<ObjectValue> headerOf(byte[] bytes) {
        return utf8TextOf(bytes).filter(text -> text.length() <= MAX_HEADER_LENGTH_UTF16_UNITS)
                .flatMap(JWTToken::objectOf);
    }

    private static boolean isHeaderOfSignedToken(ObjectValue header, String algorithm) {
        if (UNSECURED_ALGORITHM.equals(algorithm) || header.containsKey("enc")) {
            return false;
        }
        return TEXT_PARAMETERS.stream().allMatch(name -> isTextOrAbsent(header.get(name)))
                && URI_PARAMETERS.stream().allMatch(name -> isUriOrAbsent(header.get(name)))
                && isPublicKeyOrAbsent(header.get("jwk"))
                && isListOrAbsent(header.get("x5c"), TextValue.class::isInstance)
                && isListOrAbsent(header.get("crit"), name -> name instanceof TextValue || name instanceof NullValue)
                && (header.get("b64") == null || header.get("b64") instanceof BooleanValue);
    }

    private static @Nullable TimeClaims timeClaimsOf(@Nullable ObjectValue payload) {
        if (payload == null) {
            return null;
        }
        val subject  = payload.get("sub");
        val audience = payload.get("aud");
        if (TEXT_CLAIMS.stream().allMatch(name -> isTextOrAbsent(payload.get(name)))
                && (isTextOrAbsent(subject) || subject instanceof NumberValue)
                && (isTextOrAbsent(audience)
                        || isListOrAbsent(audience, item -> item instanceof TextValue || item instanceof NullValue))
                && TIME_CLAIMS.stream().allMatch(name -> isNumberOrAbsent(payload.get(name)))) {
            return new TimeClaims(numberOf(payload.get("exp")), numberOf(payload.get("nbf")),
                    numberOf(payload.get("iat")));
        }
        return null;
    }

    private static @Nullable String textOf(@Nullable Value value) {
        if (value instanceof TextValue(var text)) {
            return text;
        }
        return null;
    }

    private static @Nullable BigDecimal numberOf(@Nullable Value value) {
        if (value instanceof NumberValue(var number)) {
            return number;
        }
        return null;
    }

    private static boolean isTextOrAbsent(@Nullable Value value) {
        return value == null || value instanceof NullValue || value instanceof TextValue;
    }

    private static boolean isNumberOrAbsent(@Nullable Value value) {
        return value == null || value instanceof NullValue || value instanceof NumberValue;
    }

    private static boolean isListOrAbsent(@Nullable Value value, Predicate<Value> isItem) {
        if (value instanceof ArrayValue items) {
            return items.stream().allMatch(isItem);
        }
        return value == null || value instanceof NullValue;
    }

    private static boolean isUriOrAbsent(@Nullable Value value) {
        return !(value instanceof TextValue(var text))
                || ABSOLUTE_URI.isMatch(text) instanceof IsMatch(var absolute) && absolute;
    }

    // The key comes from a token nobody has verified yet and is used for
    // nothing. It is checked for the parts of a public key and not read as a
    // key.
    private static boolean isPublicKeyOrAbsent(@Nullable Value value) {
        if (isAbsent(value)) {
            return true;
        }
        if (!(value instanceof ObjectValue key) || !(key.get("kty") instanceof TextValue(var keyType))) {
            return false;
        }
        val publicParts = PUBLIC_KEY_PARTS.get(keyType);
        return publicParts != null && publicParts.stream().allMatch(part -> key.get(part) instanceof TextValue)
                && PRIVATE_KEY_PARTS.stream().allMatch(part -> isAbsent(key.get(part)));
    }

    private static boolean isAbsent(@Nullable Value value) {
        return value == null || value instanceof NullValue;
    }

}
