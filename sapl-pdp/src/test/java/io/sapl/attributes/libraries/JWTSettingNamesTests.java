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

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.libraries.util.Base64DataUtil;
import io.sapl.attributes.libraries.util.JWTTestUtility;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.toldOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The settings {@code url} and {@code allowInsecureTransport} of the key
 * server had other names once. A configuration that still uses one of those
 * is read as if it did not name the setting.
 */
@ExtendWith(MockitoExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("JWT names of settings")
class JWTSettingNamesTests {

    private static final String KEY_ID     = "key-1";
    private static final String KEY_SERVER = "http://keys.example/public-keys/{kid}";

    @Mock
    private HttpClient httpClient;

    @Mock
    private HttpResponse<InputStream> keyOfTheSigner;

    // Each configuration names the other setting as it is read, so that a case
    // tells the former name of one setting apart from that of the other.
    static List<Arguments> keyServersWithFormerNames() {
        return List.of(arguments("uri", """
                {"uri":"%s","allowInsecureHttp":true,"allowInsecureTransport":true}""".formatted(KEY_SERVER)),
                arguments("allowInsecureHttp", """
                        {"uri":"%s","url":"%s","allowInsecureHttp":true}""".formatted(KEY_SERVER, KEY_SERVER)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keyServersWithFormerNames")
    @DisplayName("when a setting of the key server has its former name then the token is untrusted as without that setting and no key is requested")
    void whenSettingOfKeyServerHasItsFormerNameThenTokenIsUntrustedAndNoKeyIsRequested(String formerName,
            String publicKeyServer) throws JOSEException, IOException, InterruptedException {
        val signer = Base64DataUtil.generateECKeyPair();
        val key    = Base64.getUrlEncoder().encodeToString(signer.getPublic().getEncoded());
        lenient().when(keyOfTheSigner.statusCode()).thenReturn(200);
        lenient().when(keyOfTheSigner.body())
                .thenReturn(new ByteArrayInputStream(key.getBytes(StandardCharsets.UTF_8)));
        lenient().doReturn(keyOfTheSigner).when(httpClient).send(any(HttpRequest.class), any());
        val token     = JWTTestUtility.buildAndSignJwt(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KEY_ID).build(),
                new JWTClaimsSet.Builder().build(), signer);
        val variables = Map.of("jwt", json("""
                {"publicKeyServer":%s}""".formatted(publicKeyServer)));

        val values = toldOf(token.value(), variables, httpClient);

        assertThat(values).singleElement().isInstanceOfSatisfying(ObjectValue.class,
                told -> assertThat(told.get("validity")).isEqualTo(Value.of("UNTRUSTED")));
        verifyNoInteractions(httpClient);
    }

}
