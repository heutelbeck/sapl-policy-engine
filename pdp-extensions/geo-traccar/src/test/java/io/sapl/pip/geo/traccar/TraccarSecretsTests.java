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
package io.sapl.pip.geo.traccar;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_REQUIRED_FIELD_MISSING;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_TRACCAR_CREDENTIALS_MISSING;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar secrets resolution")
class TraccarSecretsTests {

    private static final ObjectValue BASE_CONFIG = (ObjectValue) json("""
            {
                "baseUrl": "http://localhost:8082",
                "allowInsecureTransport": true
            }
            """);

    @Mock
    private BlockingWebClient mockWebClient;

    private static ObjectValue secretsWithBasicAuth(String username, String password) {
        return ObjectValue.builder().put("traccar",
                ObjectValue.builder().put("username", Value.of(username)).put("password", Value.of(password)).build())
                .build();
    }

    private static ObjectValue secretsWithToken(String token) {
        return ObjectValue.builder().put("traccar", ObjectValue.builder().put("token", Value.of(token)).build())
                .build();
    }

    private static ObjectValue secretsWithTokenAndBasicAuth(String token, String username, String password) {
        return ObjectValue.builder().put("traccar", ObjectValue.builder().put("token", Value.of(token))
                .put("username", Value.of(username)).put("password", Value.of(password)).build()).build();
    }

    private static boolean sendsTheTokenInTheHeaderOnly(ObjectValue settings) {
        return settings.get(BlockingWebClient.HEADERS) instanceof ObjectValue headers
                && Value.of("Bearer my-api-token").equals(headers.get("Authorization"))
                && !settings.containsKey(BlockingWebClient.URL_PARAMS);
    }

    @Test
    @DisplayName("when basic auth in secrets then auth header is set")
    void whenBasicAuthInSecretsThenAuthHeaderSet() {
        when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithBasicAuth("user@example.com", "secret");

        try (val stream = pip.server(context(BASE_CONFIG, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(v -> assertThat(v).isNotInstanceOf(ErrorValue.class));
        }

        verify(mockWebClient).httpRequest(any(), argThat(settings -> {
            val headers = settings.get(BlockingWebClient.HEADERS);
            return headers instanceof ObjectValue headerObj && headerObj.containsKey("Authorization");
        }));
    }

    @Test
    @DisplayName("when token in secrets then it is sent in the Authorization header and never as a URL parameter")
    void whenTokenInSecretsThenItIsSentInAuthorizationHeaderAndNeverAsUrlParameter() {
        when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithToken("my-api-token");

        try (val stream = pip.server(context(BASE_CONFIG, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(v -> assertThat(v).isNotInstanceOf(ErrorValue.class));
        }

        verify(mockWebClient).httpRequest(any(), argThat(TraccarSecretsTests::sendsTheTokenInTheHeaderOnly));
    }

    @Test
    @DisplayName("when token and basic auth present then token takes precedence")
    void whenTokenAndBasicAuthThenTokenTakesPrecedence() {
        when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithTokenAndBasicAuth("my-api-token", "user@example.com", "secret");

        try (val stream = pip.server(context(BASE_CONFIG, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(v -> assertThat(v).isNotInstanceOf(ErrorValue.class));
        }

        verify(mockWebClient).httpRequest(any(), argThat(TraccarSecretsTests::sendsTheTokenInTheHeaderOnly));
    }

    @Test
    @DisplayName("when no secrets then error is returned")
    void whenNoSecretsThenErrorReturned() {
        val pip = new TraccarPolicyInformationPoint(mockWebClient);

        try (val stream = pip.server(context(BASE_CONFIG, Value.EMPTY_OBJECT))) {
            StreamAssertions.assertThat(stream)
                    .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING)))
                    .awaitsCompletion();
        }
    }

    @Test
    @DisplayName("when credentials in config only then not used for auth")
    void whenCredentialsInConfigOnlyThenNotUsedForAuth() {
        val pip             = new TraccarPolicyInformationPoint(mockWebClient);
        val configWithCreds = (ObjectValue) json("""
                {
                    "baseUrl": "http://localhost:8082",
                    "allowInsecureTransport": true,
                    "username": "user@example.com",
                    "password": "secret"
                }
                """);

        try (val stream = pip.server(context(configWithCreds, Value.EMPTY_OBJECT))) {
            StreamAssertions.assertThat(stream)
                    .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING)))
                    .awaitsCompletion();
        }
    }

    @Test
    @DisplayName("createBasicAuthHeader produces valid header")
    void whenValidCredentialsThenBasicAuthHeaderCorrect() {
        val secrets = (ObjectValue) json("""
                {
                    "username": "admin@test.de",
                    "password": "secret123"
                }
                """);
        val result  = TraccarPolicyInformationPoint.createBasicAuthHeader(secrets);
        assertThat(result).isEqualTo(Value.of("Basic YWRtaW5AdGVzdC5kZTpzZWNyZXQxMjM="));
    }

    static List<Arguments> secretsWithAFieldMissing() {
        return List.of(arguments("username", ObjectValue.builder().put("password", Value.of("secret123")).build()),
                arguments("password", ObjectValue.builder().put("username", Value.of("admin@test.de")).build()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("secretsWithAFieldMissing")
    @DisplayName("createBasicAuthHeader returns the error of the missing field")
    void whenFieldIsMissingThenBasicAuthHeaderReturnsErrorOfThatField(String missingField, ObjectValue secrets) {
        val result = TraccarPolicyInformationPoint.createBasicAuthHeader(secrets);
        assertThat(result).isEqualTo(Value.error(ERROR_REQUIRED_FIELD_MISSING, missingField));
    }
}
