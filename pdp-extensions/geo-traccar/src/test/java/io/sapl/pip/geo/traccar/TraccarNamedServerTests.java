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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.api.stream.Stream;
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
import java.util.function.BiFunction;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar named-server selection")
class TraccarNamedServerTests {

    @Mock
    private BlockingWebClient mockWebClient;

    private static final ObjectValue NAMED_SERVERS_CONFIG = (ObjectValue) json("""
            {
                "defaultServerName": "prod",
                "servers": [
                    { "name": "prod", "baseUrl": "https://prod.traccar.example" },
                    { "name": "lab",  "baseUrl": "http://lab.traccar.example:8082", "allowInsecureTransport": true }
                ]
            }
            """);

    private static ObjectValue secretsForServers() {
        return ObjectValue.builder()
                .put("traccar",
                        ObjectValue.builder()
                                .put("prod", ObjectValue.builder().put("token", Value.of("prod-token")).build())
                                .put("lab", ObjectValue.builder().put("token", Value.of("lab-token")).build()).build())
                .build();
    }

    static List<Arguments> serverSelections() {
        val flatConfig  = (ObjectValue) json("""
                {
                    "baseUrl": "https://single.traccar.example"
                }
                """);
        val flatSecrets = ObjectValue.builder()
                .put("traccar", ObjectValue.builder().put("token", Value.of("flat-token")).build()).build();
        return List.of(
                arguments("when a named server is selected then its operator baseUrl and per-name secrets are used",
                        NAMED_SERVERS_CONFIG, secretsForServers(), serverNamed("prod"), "https://prod.traccar.example",
                        "Bearer prod-token"),
                arguments("when no server name is given then the default server is selected", NAMED_SERVERS_CONFIG,
                        secretsForServers(), defaultServer(), "https://prod.traccar.example", "Bearer prod-token"),
                arguments("when a server baseUrl is http and allowInsecureTransport is set then the request proceeds",
                        NAMED_SERVERS_CONFIG, secretsForServers(), serverNamed("lab"),
                        "http://lab.traccar.example:8082", "Bearer lab-token"),
                arguments("when a single server and flat secrets are configured then they act as the default server",
                        flatConfig, flatSecrets, defaultServer(), "https://single.traccar.example",
                        "Bearer flat-token"));
    }

    private static BiFunction<TraccarPolicyInformationPoint, AttributeAccessContext, Stream<Value>> defaultServer() {
        return TraccarPolicyInformationPoint::server;
    }

    private static BiFunction<TraccarPolicyInformationPoint, AttributeAccessContext, Stream<Value>> serverNamed(
            String serverName) {
        return (pip, ctx) -> pip.server(ctx, (TextValue) Value.of(serverName));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("serverSelections")
    @DisplayName("the selected server is requested at its baseUrl with its own token")
    void whenServerSelectedThenItsBaseUrlAndTokenUsed(String description, ObjectValue config, ObjectValue secrets,
            BiFunction<TraccarPolicyInformationPoint, AttributeAccessContext, Stream<Value>> attribute,
            String expectedBaseUrl, String expectedAuthorization) {
        when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip = new TraccarPolicyInformationPoint(mockWebClient);

        try (val stream = attribute.apply(pip, context(config, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(v -> assertThat(v).isNotInstanceOf(ErrorValue.class));
        }

        verify(mockWebClient).httpRequest(any(), argThat(settings -> {
            val baseUrl = settings.get(BlockingWebClient.BASE_URL);
            val headers = settings.get(BlockingWebClient.HEADERS);
            return baseUrl instanceof TextValue(var url) && expectedBaseUrl.equals(url)
                    && headers instanceof ObjectValue headerObject
                    && Value.of(expectedAuthorization).equals(headerObject.get("Authorization"));
        }));
    }

    static List<Arguments> rejectedServerSelections() {
        val insecureOnly = (ObjectValue) json("""
                {
                    "defaultServerName": "lab",
                    "servers": [
                        { "name": "lab", "baseUrl": "http://lab.traccar.example:8082" }
                    ]
                }
                """);
        val labSecrets   = ObjectValue.builder()
                .put("traccar",
                        ObjectValue.builder()
                                .put("lab", ObjectValue.builder().put("token", Value.of("lab-token")).build()).build())
                .build();
        return List.of(
                arguments("when an unknown server name is selected then an error is returned", NAMED_SERVERS_CONFIG,
                        secretsForServers(), "staging", TraccarPolicyInformationPoint.ERROR_SERVER_NOT_FOUND),
                arguments(
                        "when a server baseUrl is http and allowInsecureTransport is not set then an error is returned",
                        insecureOnly, labSecrets, "lab", TraccarPolicyInformationPoint.ERROR_INSECURE_SCHEME));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedServerSelections")
    @DisplayName("a server that cannot be selected yields an error")
    void whenServerCannotBeSelectedThenErrorReturned(String description, ObjectValue config, ObjectValue secrets,
            String serverName, String errorTemplate) {
        val pip = new TraccarPolicyInformationPoint(mockWebClient);

        try (val stream = pip.server(context(config, secrets), (TextValue) Value.of(serverName))) {
            StreamAssertions.assertThat(stream)
                    .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(errorTemplate, serverName)))
                    .awaitsCompletion();
        }
    }

    @Test
    @DisplayName("a flat single-object config with a custom defaultServerName still serves no-arg calls")
    void whenSingleObjectConfigHasCustomDefaultServerNameThenNoArgStillResolves() {
        when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip         = new TraccarPolicyInformationPoint(mockWebClient);
        val flatConfig  = (ObjectValue) json("""
                {
                    "baseUrl": "https://single.traccar.example",
                    "defaultServerName": "prod"
                }
                """);
        val flatSecrets = ObjectValue.builder()
                .put("traccar", ObjectValue.builder().put("token", Value.of("flat-token")).build()).build();

        try (val stream = pip.server(context(flatConfig, flatSecrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(v -> assertThat(v).isNotInstanceOf(ErrorValue.class));
        }

        verify(mockWebClient).httpRequest(any(), any());
    }
}
