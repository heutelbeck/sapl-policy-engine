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
import lombok.SneakyThrows;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.told;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.toldOf;
import static io.sapl.attributes.libraries.JWTPolicyInformationPoint.MIN_RSA_KEY_SIZE_BITS;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256TokenOf;
import static io.sapl.attributes.libraries.util.JWTTestUtility.rsaTokenOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Which key the signature of a token is verified with. An RSA key is one of
 * 2048 bits or more, as RFC 7518 sections 3.3 and 3.5 require. A key id with
 * an entry in the whitelist is pinned to that entry: the operator named the
 * key of this key id, so no key server is asked for another one.
 */
@ExtendWith(MockitoExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("JWT keys a signature is trusted with")
class JWTKeyTrustTests {

    private static final String KEY_SERVER = "https://keys.example/public-keys/{kid}";
    private static final String PAYLOAD    = """
            {"sub":"user"}""";

    @Mock
    private HttpClient keyServer;

    @Mock
    private HttpResponse<InputStream> keyOfTheKeyServer;

    private static String headerWith(String algorithm) {
        return """
                {"alg":"%s","kid":"key-1"}""".formatted(algorithm);
    }

    private static String asText(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    @SneakyThrows
    private static KeyPair rsaKeyPairOf(int sizeBits) {
        val generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(sizeBits);
        return generator.generateKeyPair();
    }

    private static Map<String, Value> whitelistWith(String entryAsJson) {
        return Map.of("jwt", json("""
                {"whitelist":{"key-1":%s},"publicKeyServer":{"url":"%s"}}""".formatted(entryAsJson, KEY_SERVER)));
    }

    private void keyServerHolds(PublicKey key) throws IOException, InterruptedException {
        lenient().when(keyOfTheKeyServer.statusCode()).thenReturn(200);
        lenient().when(keyOfTheKeyServer.body())
                .thenReturn(new ByteArrayInputStream(asText(key).getBytes(StandardCharsets.UTF_8)));
        lenient().doReturn(keyOfTheKeyServer).when(keyServer).send(any(HttpRequest.class), any());
    }

    @Nested
    @DisplayName("size of an RSA key")
    class SizeOfRsaKey {

        static List<Arguments> rsaKeys() {
            return List.of(arguments("RS256 with a key of 512 bits", "RS256", 512, ValidityState.UNTRUSTED),
                    arguments("RS256 with a key of 1024 bits", "RS256", 1024, ValidityState.UNTRUSTED),
                    arguments("PS256 with a key of 1024 bits", "PS256", 1024, ValidityState.UNTRUSTED),
                    arguments("RS256 with a key one bit below the smallest size", "RS256", MIN_RSA_KEY_SIZE_BITS - 1,
                            ValidityState.UNTRUSTED),
                    arguments("RS256 with a key of the smallest size", "RS256", MIN_RSA_KEY_SIZE_BITS,
                            ValidityState.VALID),
                    arguments("PS256 with a key of the smallest size", "PS256", MIN_RSA_KEY_SIZE_BITS,
                            ValidityState.VALID));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("rsaKeys")
        @DisplayName("when the whitelisted RSA key is below the smallest size then the token is untrusted")
        void whenWhitelistedRsaKeyIsBelowTheSmallestSizeThenTokenIsUntrusted(String description, String algorithm,
                int sizeBits, ValidityState expected) {
            val signer = rsaKeyPairOf(sizeBits);
            val header = headerWith(algorithm);
            val token  = rsaTokenOf(algorithm, header, PAYLOAD, signer.getPrivate());

            val values = toldOf(token, whitelistWith("\"" + asText(signer.getPublic()) + "\""), keyServer);

            assertThat(values).containsExactly(told(header, PAYLOAD, expected));
            verifyNoInteractions(keyServer);
        }

        @Test
        @DisplayName("when the RSA key of the key server is below the smallest size then the token is untrusted")
        void whenRsaKeyOfKeyServerIsBelowTheSmallestSizeThenTokenIsUntrusted()
                throws IOException, InterruptedException {
            val signer = rsaKeyPairOf(1024);
            val header = headerWith("RS256");
            val token  = rsaTokenOf("RS256", header, PAYLOAD, signer.getPrivate());
            keyServerHolds(signer.getPublic());

            val values = toldOf(token, Map.of("jwt", json("""
                    {"publicKeyServer":{"url":"%s"}}""".formatted(KEY_SERVER))), keyServer);

            assertThat(values).containsExactly(told(header, PAYLOAD, ValidityState.UNTRUSTED));
        }
    }

    @Nested
    @DisplayName("key id with an entry in the whitelist")
    class WhitelistedKeyId {

        private static final String HEADER = headerWith("ES256");

        static List<Arguments> entriesThatAreNoUsableKey() {
            return List.of(arguments("text that is no Base64", "\"***\""),
                    arguments("Base64 that is no key", "\"AAAA\""), arguments("number", "5"), arguments("null", "null"),
                    arguments("object", "{}"), arguments("key of another signer",
                            "\"" + asText(Base64DataUtil.generateECKeyPair().getPublic()) + "\""));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("entriesThatAreNoUsableKey")
        @DisplayName("when the entry is no key that signed the token then the token is untrusted and the key server is not asked")
        void whenEntryIsNoKeyOfTheTokenThenTokenIsUntrustedAndKeyServerIsNotAsked(String description,
                String entryAsJson) throws IOException, InterruptedException {
            val signer = Base64DataUtil.generateECKeyPair();
            keyServerHolds(signer.getPublic());

            val values = toldOf(es256TokenOf(HEADER, PAYLOAD, signer.getPrivate()), whitelistWith(entryAsJson),
                    keyServer);

            assertThat(values).containsExactly(told(HEADER, PAYLOAD, ValidityState.UNTRUSTED));
            verifyNoInteractions(keyServer);
        }

        @Test
        @DisplayName("when the whitelist has no entry for the key id then the key server is asked")
        void whenWhitelistHasNoEntryForKeyIdThenKeyServerIsAsked() throws IOException, InterruptedException {
            val signer = Base64DataUtil.generateECKeyPair();
            keyServerHolds(signer.getPublic());
            val variables = Map.of("jwt", json("""
                    {"whitelist":{"key-2":"***"},"publicKeyServer":{"url":"%s"}}""".formatted(KEY_SERVER)));

            val values = toldOf(es256TokenOf(HEADER, PAYLOAD, signer.getPrivate()), variables, keyServer);

            assertThat(values).containsExactly(told(HEADER, PAYLOAD, ValidityState.VALID));
            verify(keyServer).send(any(HttpRequest.class), any());
        }
    }

}
