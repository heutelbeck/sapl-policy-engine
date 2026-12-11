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

import io.sapl.api.model.Value;
import io.sapl.attributes.libraries.JWTPolicyInformationPoint.ValidityState;
import io.sapl.attributes.libraries.util.Base64DataUtil;
import io.sapl.attributes.libraries.util.JsonTestUtility;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.sapl.attributes.libraries.JWTAttributeTestSupport.told;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.toldOf;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.toldOfNoToken;
import static io.sapl.attributes.libraries.util.JWTTestUtility.base64Url;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256Signature;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256TokenOf;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256TokenOfParts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * A token is the compact form of a JWS as RFC 7515 defines it: three parts of
 * base64url without padding or any other character, of which the header and
 * the payload are JSON as the engine reads it everywhere. What the attribute
 * exposes of a token is what it checked.
 */
@ExtendWith(MockitoExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("JWT reading of a token")
class JWTTokenReadingTests {

    private static final String     KEY_ID  = "key-1";
    private static final KeyPair    SIGNER  = Base64DataUtil.generateECKeyPair();
    private static final PrivateKey KEY     = SIGNER.getPrivate();
    private static final String     HEADER  = """
            {"alg":"ES256","kid":"key-1"}""";
    private static final String     PAYLOAD = """
            {"sub":"user"}""";

    // Six tildes are bytes whose base64url has a '-' wherever they start.
    private static final String HEADER_WITH_MINUS_IN_BASE64URL = """
            {"alg":"ES256","kid":"key-1","x":"~~~~~~"}""";

    private static final String BASE64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    private static final byte[] BYTE_ORDER_MARK    = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
    private static final byte[] NO_UTF8            = { (byte) 0xFF };

    @Mock
    private HttpClient keyServer;

    private List<Value> toldOfTokenOfTheSigner(String token) {
        return toldOf(token, JsonTestUtility.publicKeyWhitelistVariablesWithConfig(KEY_ID, SIGNER, null), keyServer);
    }

    private static String padded(String part) {
        return part + "=".repeat((4 - part.length() % 4) % 4);
    }

    private static String withInserted(String part, String inserted) {
        return part.substring(0, 4) + inserted + part.substring(4);
    }

    // The last character of a part that is no multiple of three bytes long holds
    // bits that belong to no byte. A decoder that ignores them reads the same
    // bytes from several texts.
    private static String withUnusedBitsSet(String part) {
        val last   = part.length() - 1;
        val sextet = BASE64URL_ALPHABET.indexOf(part.charAt(last));
        return part.substring(0, last) + BASE64URL_ALPHABET.charAt(sextet | 1);
    }

    private static byte[] joined(byte[]... chunks) {
        val joined = new ByteArrayOutputStream();
        for (val chunk : chunks) {
            joined.writeBytes(chunk);
        }
        return joined.toByteArray();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String headerWith(String member) {
        return """
                {"alg":"ES256","kid":"key-1","x":%s}""".formatted(member);
    }

    private static String payloadWith(String claim) {
        return """
                {"sub":"user","x":%s}""".formatted(claim);
    }

    @Nested
    @DisplayName("base64url of the three parts")
    class Base64UrlOfTheParts {

        static List<Arguments> tokensWithPartThatIsNotItsOneBase64UrlText() {
            val header    = base64Url(HEADER);
            val payload   = base64Url(PAYLOAD);
            val token     = es256TokenOfParts(header, payload, KEY);
            val signature = token.substring(token.lastIndexOf('.') + 1);
            val signed    = header + "." + payload + ".";
            val unexposed = toldOfNoToken(ValidityState.MALFORMED);
            val noPayload = told(HEADER, "null", ValidityState.MALFORMED);
            return List.of(arguments("header with padding", es256TokenOfParts(padded(header), payload, KEY), unexposed),
                    arguments("header with a space inside", es256TokenOfParts(withInserted(header, " "), payload, KEY),
                            unexposed),
                    arguments("header in the standard alphabet",
                            es256TokenOfParts(base64Url(HEADER_WITH_MINUS_IN_BASE64URL).replace('-', '+'), payload,
                                    KEY),
                            unexposed),
                    arguments("signature with padding", signed + padded(signature), unexposed),
                    arguments("signature with a line feed inside", signed + withInserted(signature, "\n"), unexposed),
                    arguments("signature with padding and in the standard alphabet",
                            signed + padded(signature).replace('-', '+').replace('_', '/'), unexposed),
                    arguments("signature with bits set that belong to no byte", signed + withUnusedBitsSet(signature),
                            unexposed),
                    arguments("no-break space after the token", token + "\u00A0", unexposed),
                    arguments("payload with padding", es256TokenOfParts(header, padded(payload), KEY), noPayload),
                    arguments("payload with a character that is none of base64url",
                            es256TokenOfParts(header, withInserted(payload, "*"), KEY), noPayload));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokensWithPartThatIsNotItsOneBase64UrlText")
        @DisplayName("when a part is not the one base64url text of its bytes then the token is malformed")
        void whenPartIsNotItsOneBase64UrlTextThenTokenIsMalformed(String description, String token, Value expected) {
            assertThat(toldOfTokenOfTheSigner(token)).containsExactly(expected);
        }
    }

    @Nested
    @DisplayName("JSON of header and payload")
    class JsonOfHeaderAndPayload {

        static List<Arguments> tokensWithJsonTheEngineDoesNotRead() {
            val unexposed = toldOfNoToken(ValidityState.MALFORMED);
            val noPayload = told(HEADER, "null", ValidityState.MALFORMED);
            return List.of(arguments("header null", es256TokenOf("null", PAYLOAD, KEY), unexposed),
                    arguments("header with content after the object", es256TokenOf(HEADER + "{}", PAYLOAD, KEY),
                            unexposed),
                    arguments("header of more than the admitted length",
                            es256TokenOf(headerWith("\"" + "x".repeat(JWTToken.MAX_HEADER_LENGTH_UTF16_UNITS) + "\""),
                                    PAYLOAD, KEY),
                            unexposed),
                    arguments("payload with content after the object", es256TokenOf(HEADER, PAYLOAD + "{}", KEY),
                            noPayload),
                    arguments("header with a duplicate member in a nested object", es256TokenOf(headerWith("""
                            {"a":1,"a":2}"""), PAYLOAD, KEY), unexposed),
                    arguments("header with a number outside the value model",
                            es256TokenOf(headerWith("[1E-1001]"), PAYLOAD, KEY), unexposed),
                    arguments("header with a surrogate without its pair",
                            es256TokenOf(headerWith("\"\\ud800\""), PAYLOAD, KEY), unexposed),
                    arguments("header with bytes that are no UTF-8",
                            es256TokenOf(
                                    joined(utf8("{\"alg\":\"ES256\",\"kid\":\"key-1\",\"x\":\""), NO_UTF8, utf8("\"}")),
                                    utf8(PAYLOAD), KEY),
                            unexposed),
                    arguments("payload with a duplicate claim in a nested object", es256TokenOf(HEADER, payloadWith("""
                            {"a":1,"a":2}"""), KEY), noPayload),
                    arguments("payload with a number outside the value model",
                            es256TokenOf(HEADER, payloadWith("[1E-1001]"), KEY), noPayload),
                    arguments("payload with a surrogate without its pair",
                            es256TokenOf(HEADER, payloadWith("\"\\ud800\""), KEY), noPayload),
                    arguments("payload with bytes that are no UTF-8", es256TokenOf(utf8(HEADER),
                            joined(utf8("{\"sub\":\"user\",\"x\":\""), NO_UTF8, utf8("\"}")), KEY), noPayload));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokensWithJsonTheEngineDoesNotRead")
        @DisplayName("when header or payload is JSON the engine does not read then the token is malformed and the part is not exposed")
        void whenJsonIsNotReadByTheEngineThenTokenIsMalformed(String description, String token, Value expected) {
            assertThat(toldOfTokenOfTheSigner(token)).containsExactly(expected);
        }

        static List<Arguments> tokensWithByteOrderMark() {
            return List.of(
                    arguments("before the header",
                            es256TokenOf(joined(BYTE_ORDER_MARK, utf8(HEADER)), utf8(PAYLOAD), KEY)),
                    arguments("before the payload",
                            es256TokenOf(utf8(HEADER), joined(BYTE_ORDER_MARK, utf8(PAYLOAD)), KEY)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokensWithByteOrderMark")
        @DisplayName("when a byte order mark stands before the JSON then the token is valid and exposed")
        void whenByteOrderMarkStandsBeforeJsonThenTokenIsValidAndExposed(String description, String token) {
            assertThat(toldOfTokenOfTheSigner(token)).containsExactly(told(HEADER, PAYLOAD, ValidityState.VALID));
        }
    }

    @Nested
    @DisplayName("header parameters that name a key")
    class HeaderParametersThatNameAKey {

        private static final List<String> PARAMETERS_OF_A_URI = List.of("jku", "x5u");
        private static final String       COORDINATE          = "A".repeat(43);
        private static final String       RSA_KEY             = """
                "kty":"RSA","n":"%s","e":"AQAB\"""".formatted(COORDINATE);
        private static final String       EC_KEY              = """
                "kty":"EC","crv":"P-256","x":"%s","y":"%s\"""".formatted(COORDINATE, COORDINATE);
        private static final String       OKP_KEY             = """
                "kty":"OKP","crv":"Ed25519","x":"%s\"""".formatted(COORDINATE);

        private static String headerWithParameter(String name, String content) {
            return """
                    {"alg":"ES256","kid":"key-1","%s":%s}""".formatted(name, content);
        }

        private static List<Arguments> casesOf(Map<String, String> uris, Map<String, String> keys) {
            val cases = new ArrayList<Arguments>();
            for (val parameter : PARAMETERS_OF_A_URI) {
                uris.forEach((description, uri) -> cases
                        .add(arguments(parameter + " " + description, headerWithParameter(parameter, uri))));
            }
            keys.forEach(
                    (description, key) -> cases.add(arguments("jwk " + description, headerWithParameter("jwk", key))));
            return cases;
        }

        static List<Arguments> headersWithParameterThatIsRead() {
            val uris = new LinkedHashMap<String, String>();
            uris.put("is a URL", "\"https://example.org/keys\"");
            uris.put("is a URN", "\"urn:example:keys\"");
            uris.put("has a percent sign with two hex digits", "\"https://example.org/%7e\"");
            uris.put("has brackets in the path", "\"https://example.org/[x]\"");
            uris.put("is null", "null");
            val keys = new LinkedHashMap<String, String>();
            keys.put("is a public RSA key", "{" + RSA_KEY + "}");
            keys.put("is a public RSA key of an unknown use", "{" + RSA_KEY + ",\"use\":\"unknown\"}");
            keys.put("is a public EC key", "{" + EC_KEY + "}");
            keys.put("is a public OKP key", "{" + OKP_KEY + "}");
            keys.put("is a public OKP key of an unknown curve", """
                    {"kty":"OKP","crv":"X999","x":"AAAA"}""");
            keys.put("is a public key with a private part that is null", "{" + OKP_KEY + ",\"d\":null}");
            keys.put("is null", "null");
            return casesOf(uris, keys);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("headersWithParameterThatIsRead")
        @DisplayName("when the parameter is an absolute URI or a public key then the token is read")
        void whenParameterIsAbsoluteUriOrPublicKeyThenTokenIsRead(String description, String header) {
            assertThat(toldOfTokenOfTheSigner(es256TokenOf(header, PAYLOAD, KEY)))
                    .containsExactly(told(header, PAYLOAD, ValidityState.VALID));
        }

        static List<Arguments> headersWithParameterThatIsRefused() {
            val uris = new LinkedHashMap<String, String>();
            uris.put("is empty", "\"\"");
            uris.put("has no scheme", "\"keys\"");
            uris.put("is a scheme only", "\"https:\"");
            uris.put("has a scheme that starts with a digit", "\"1https://example.org/keys\"");
            uris.put("has a space", "\"https://example.org/a b\"");
            uris.put("has a letter outside ASCII", "\"https://\u00e4.example/keys\"");
            uris.put("has a percent sign without two hex digits", "\"https://example.org/%zz\"");
            uris.put("ends within a percent encoding", "\"https://example.org/%7\"");
            val keys = new LinkedHashMap<String, String>();
            keys.put("is empty", "{}");
            keys.put("has no kty", """
                    {"crv":"P-256"}""");
            keys.put("has a kty that is a number", """
                    {"kty":1}""");
            keys.put("has an unknown kty", """
                    {"kty":"XYZ"}""");
            keys.put("has its kty in lower case", "{" + RSA_KEY.replace("RSA", "rsa") + "}");
            keys.put("is a symmetric key", """
                    {"kty":"oct","k":"AAAA"}""");
            keys.put("is an RSA key without e", """
                    {"kty":"RSA","n":"AAAA"}""");
            keys.put("is an EC key without coordinates", """
                    {"kty":"EC","crv":"P-256"}""");
            keys.put("is an EC key whose x is a number", """
                    {"kty":"EC","crv":"P-256","x":1,"y":"AAAA"}""");
            keys.put("is an OKP key without x", """
                    {"kty":"OKP","crv":"Ed25519"}""");
            for (val privatePart : List.of("d", "p", "q", "dp", "dq", "qi", "k")) {
                keys.put("is an RSA key with " + privatePart, "{" + RSA_KEY + ",\"" + privatePart + "\":\"AAAA\"}");
            }
            keys.put("is an RSA key with oth", "{" + RSA_KEY + ",\"oth\":[]}");
            keys.put("is an EC key with d", "{" + EC_KEY + ",\"d\":\"AAAA\"}");
            keys.put("is an OKP key with d", "{" + OKP_KEY + ",\"d\":\"AAAA\"}");
            return casesOf(uris, keys);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("headersWithParameterThatIsRefused")
        @DisplayName("when the parameter is no absolute URI or no public key then the token is malformed and nothing of it is exposed")
        void whenParameterIsNoAbsoluteUriOrNoPublicKeyThenTokenIsMalformed(String description, String header) {
            assertThat(toldOfTokenOfTheSigner(es256TokenOf(header, PAYLOAD, KEY)))
                    .containsExactly(toldOfNoToken(ValidityState.MALFORMED));
        }
    }

    @Nested
    @DisplayName("payload declared as not encoded")
    class UnencodedPayload {

        private static final String HEADER_B64_FALSE = """
                {"alg":"ES256","kid":"key-1","b64":false}""";

        static List<Arguments> tokensWithB64False() {
            val header         = base64Url(HEADER_B64_FALSE);
            val overRawPayload = joined(utf8(header + "."), utf8(PAYLOAD));
            return List.of(
                    arguments("signed over the payload as it is",
                            header + "." + base64Url(PAYLOAD) + "." + es256Signature(overRawPayload, KEY)),
                    arguments("signed over the encoded payload", es256TokenOf(HEADER_B64_FALSE, PAYLOAD, KEY)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokensWithB64False")
        @DisplayName("when the header has b64 false then the token is never trusted")
        void whenHeaderHasB64FalseThenTokenIsUntrusted(String description, String token) {
            assertThat(toldOfTokenOfTheSigner(token))
                    .containsExactly(told(HEADER_B64_FALSE, PAYLOAD, ValidityState.UNTRUSTED));
            verifyNoInteractions(keyServer);
        }
    }

}
