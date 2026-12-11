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
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_BASE_URL_WITHOUT_HOST;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_BASE_URL_WITH_QUERY_OR_FRAGMENT;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_INSECURE_SCHEME;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The base URL of a server is the URL of that server by itself. The path of
 * a request follows it and changes nothing of where the request goes.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar base URL of a server")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TraccarBaseUrlTests {

    private static final String SECRETS = """
            {"traccar":{"token":"TOKEN"}}""";

    @Mock
    private BlockingWebClient mockWebClient;

    @Captor
    private ArgumentCaptor<ObjectValue> settings;

    private static String serverThatAllowsInsecureTransport(String baseUrl) {
        return """
                {"baseUrl":"%s","allowInsecureTransport":true}""".formatted(baseUrl);
    }

    private static String server(String baseUrl) {
        return """
                {"baseUrl":"%s"}""".formatted(baseUrl);
    }

    // The client would send any request it is asked for and get an answer.
    private TraccarPolicyInformationPoint pipWithClientThatGetsAnAnswer() {
        lenient().when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        return new TraccarPolicyInformationPoint(mockWebClient);
    }

    private List<String> urlsTheClientIsAskedFor() {
        verify(mockWebClient, atMost(1)).httpRequest(eq("GET"), settings.capture());
        return settings.getAllValues().stream().map(BlockingWebClient::requestUrl).flatMap(Optional::stream).toList();
    }

    @ParameterizedTest(name = "{0} asks for {1}")
    @CsvSource({ "http://host:8082/, http://host:8082/api/server",
            "http://host:8082/traccar/, http://host:8082/traccar/api/server",
            "http://host:8082//, http://host:8082//api/server", "http://host:8082, http://host:8082/api/server",
            "http://host:8082/traccar, http://host:8082/traccar/api/server" })
    @DisplayName("when the base URL ends with a slash then exactly one slash is removed before the path of the request follows")
    void whenBaseUrlEndsWithSlashThenExactlyOneSlashIsRemovedBeforeThePathFollows(String baseUrl, String requestUrl) {
        val pip = pipWithClientThatGetsAnAnswer();

        val values = StreamAssertions
                .assertThat(pip.server(context(serverThatAllowsInsecureTransport(baseUrl), SECRETS))).drain();

        assertThat(values).containsExactly(json("{}"));
        assertThat(urlsTheClientIsAskedFor()).containsExactly(requestUrl);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "http:/", "https:/", "HTTPS:/", "http://", "https://" })
    @DisplayName("when the base URL has no host then the path of the request does not become its host")
    void whenBaseUrlHasNoHostThenPathOfRequestDoesNotBecomeItsHost(String baseUrl) {
        val pip = pipWithClientThatGetsAnAnswer();

        StreamAssertions.assertThat(pip.server(context(serverThatAllowsInsecureTransport(baseUrl), SECRETS))).drain();

        assertThat(urlsTheClientIsAskedFor()).noneMatch(url -> URI.create(url).getHost() != null);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "http://", "https://", "HTTPS://" })
    @DisplayName("when the path of the request would give the base URL its host then the attribute is an error and no request is sent")
    void whenPathOfRequestWouldGiveBaseUrlItsHostThenAttributeIsErrorAndNoRequestIsSent(String baseUrl) {
        val pip = pipWithClientThatGetsAnAnswer();

        val values = StreamAssertions
                .assertThat(pip.server(context(serverThatAllowsInsecureTransport(baseUrl), SECRETS))).drain();

        assertThat(values).containsExactly(Value.error(ERROR_BASE_URL_WITHOUT_HOST));
        verifyNoInteractions(mockWebClient);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "?x=1", "/?x=1", "/traccar?x=1", "?", "#f", "/#f", "/#", "?x=1#f" })
    @DisplayName("when the base URL has a query or a fragment then the attribute is an error and no server is asked")
    void whenBaseUrlHasQueryOrFragmentThenAttributeIsErrorAndNoServerIsAsked(String queryOrFragment)
            throws IOException {
        val pip = new TraccarPolicyInformationPoint(BlockingWebClient.withDefaults(JsonMapper.builder().build()));
        try (val server = new TraccarRequestRecorder("{}")) {
            val config = serverThatAllowsInsecureTransport(server.baseUrl() + queryOrFragment);

            val ofServer   = StreamAssertions.assertThat(pip.server(context(config, SECRETS))).drain();
            val ofPosition = StreamAssertions.assertThat(pip.position(Value.of("42"), context(config, SECRETS)))
                    .drain();

            assertThat(List.of(ofServer, ofPosition))
                    .containsOnly(List.of(Value.error(ERROR_BASE_URL_WITH_QUERY_OR_FRAGMENT)));
            assertThat(server.requests()).isEmpty();
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "https://exa mple.com", "https:", "https://" })
    @DisplayName("when a base URL names https and is no URL of a server then the attribute is an error that does not blame an insecure transport")
    void whenBaseUrlNamesHttpsAndIsNoUrlOfServerThenAttributeIsErrorThatDoesNotBlameInsecureTransport(String baseUrl) {
        val pip = new TraccarPolicyInformationPoint(BlockingWebClient.withDefaults(JsonMapper.builder().build()));

        val values = StreamAssertions.assertThat(pip.server(context(server(baseUrl), SECRETS))).drain();

        assertThat(values).singleElement().isInstanceOf(ErrorValue.class)
                .isNotEqualTo(Value.error(ERROR_INSECURE_SCHEME, "default"));
    }

}
