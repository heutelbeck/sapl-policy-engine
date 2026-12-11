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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.EntryType;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.stream.Stream;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.pdp.SaplBuildInfo;
import lombok.val;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static io.sapl.util.SaplTesting.evaluate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("HttpPolicyInformationPoint (vnext)")
class HttpPolicyInformationPointTests {

    private static final AttributeAccessContext EMPTY_CTX = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private static final TextValue URL = (TextValue) Value.of("https://localhost:1234");

    private static final String SECRET_KEY = "svc";

    @Mock
    private BlockingWebClient mockClient;

    @Nested
    @DisplayName("Environment attributes")
    class EnvironmentAttributes {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("delegates to client with correct HTTP method")
        void whenEnvironmentAttributeCalledThenDelegatesToClient(String name, String expectedMethod,
                EnvironmentAttributeInvoker invoker) {
            stubHttpRequest(mockClient);
            val request = baseRequest("https://localhost:8008");
            val pip     = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> invoker.invoke(pip, EMPTY_CTX, request)).doesNotThrowAnyException();
            verify(mockClient, times(1)).httpRequest(expectedMethod, request);
        }

        static java.util.stream.Stream<Arguments> whenEnvironmentAttributeCalledThenDelegatesToClient() {
            return java.util.stream.Stream.of(
                    arguments("GET", "GET", (EnvironmentAttributeInvoker) HttpPolicyInformationPoint::get),
                    arguments("POST", "POST", (EnvironmentAttributeInvoker) HttpPolicyInformationPoint::post),
                    arguments("PUT", "PUT", (EnvironmentAttributeInvoker) HttpPolicyInformationPoint::put),
                    arguments("PATCH", "PATCH", (EnvironmentAttributeInvoker) HttpPolicyInformationPoint::patch),
                    arguments("DELETE", "DELETE", (EnvironmentAttributeInvoker) HttpPolicyInformationPoint::delete));
        }

        @Test
        @DisplayName("websocket delegates to consumeWebSocket")
        void whenEnvironmentWebSocketCalledThenConsumesWebSocket() {
            stubWebSocket(mockClient);
            val request = baseRequest("https://localhost:8008");
            val pip     = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> pip.websocket(EMPTY_CTX, request)).doesNotThrowAnyException();
            verify(mockClient, times(1)).consumeWebSocket(request);
        }
    }

    @Nested
    @DisplayName("Entity attributes with request settings")
    class EntityAttributesWithSettings {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("delegates to client with merged URL")
        void whenEntityAttributeCalledThenDelegatesToClientWithMergedUrl(String name, String expectedMethod,
                EntityAttributeInvoker invoker) {
            stubHttpRequest(mockClient);
            val request         = baseRequest("https://localhost:8008");
            val expectedRequest = baseRequest("https://localhost:1234");
            val pip             = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> invoker.invoke(pip, URL, EMPTY_CTX, request)).doesNotThrowAnyException();
            verify(mockClient, times(1)).httpRequest(expectedMethod, expectedRequest);
        }

        static java.util.stream.Stream<Arguments> whenEntityAttributeCalledThenDelegatesToClientWithMergedUrl() {
            return java.util.stream.Stream.of(
                    arguments("GET", "GET", (EntityAttributeInvoker) HttpPolicyInformationPoint::get),
                    arguments("POST", "POST", (EntityAttributeInvoker) HttpPolicyInformationPoint::post),
                    arguments("PUT", "PUT", (EntityAttributeInvoker) HttpPolicyInformationPoint::put),
                    arguments("PATCH", "PATCH", (EntityAttributeInvoker) HttpPolicyInformationPoint::patch),
                    arguments("DELETE", "DELETE", (EntityAttributeInvoker) HttpPolicyInformationPoint::delete));
        }

        @Test
        @DisplayName("websocket delegates to consumeWebSocket with merged URL")
        void whenWebSocketCalledWithUrlThenConsumesWebSocketWithMergedUrl() {
            stubWebSocket(mockClient);
            val request         = baseRequest("https://localhost:8008");
            val expectedRequest = baseRequest("https://localhost:1234");
            val pip             = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> pip.websocket(URL, EMPTY_CTX, request)).doesNotThrowAnyException();
            verify(mockClient, times(1)).consumeWebSocket(expectedRequest);
        }
    }

    @Nested
    @DisplayName("Entity attributes without request settings")
    class EntityAttributesNoArgs {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("no-args overload delegates with empty settings")
        void whenEntityAttributeCalledWithoutSettingsThenDelegatesWithEmptyObject(String name, String expectedMethod,
                NoArgsEntityAttributeInvoker invoker) {
            stubHttpRequest(mockClient);
            val expectedRequest = baseRequest("https://localhost:1234");
            val pip             = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> invoker.invoke(pip, URL, EMPTY_CTX)).doesNotThrowAnyException();
            verify(mockClient, times(1)).httpRequest(expectedMethod, expectedRequest);
        }

        static java.util.stream.Stream<Arguments> whenEntityAttributeCalledWithoutSettingsThenDelegatesWithEmptyObject() {
            return java.util.stream.Stream.of(
                    arguments("GET", "GET", (NoArgsEntityAttributeInvoker) HttpPolicyInformationPoint::get),
                    arguments("POST", "POST", (NoArgsEntityAttributeInvoker) HttpPolicyInformationPoint::post),
                    arguments("PUT", "PUT", (NoArgsEntityAttributeInvoker) HttpPolicyInformationPoint::put),
                    arguments("PATCH", "PATCH", (NoArgsEntityAttributeInvoker) HttpPolicyInformationPoint::patch),
                    arguments("DELETE", "DELETE", (NoArgsEntityAttributeInvoker) HttpPolicyInformationPoint::delete));
        }

        @Test
        @DisplayName("websocket no-args overload delegates with empty settings")
        void whenWebSocketCalledWithUrlAndNoSettingsThenConsumesWithEmptyObject() {
            stubWebSocket(mockClient);
            val expectedRequest = baseRequest("https://localhost:1234");
            val pip             = new HttpPolicyInformationPoint(mockClient);

            assertThatCode(() -> pip.websocket(URL, EMPTY_CTX)).doesNotThrowAnyException();
            verify(mockClient, times(1)).consumeWebSocket(expectedRequest);
        }
    }

    @Nested
    @DisplayName("Header merging from named secrets")
    class HeaderMerging {

        @Test
        @DisplayName("pdpSecrets named headers appear in merged request")
        void whenPdpSecretsHaveNamedHeadersThenHeadersInRequest() {
            val pdpSecrets = namedHttpSecrets(SECRET_KEY, "X-Api-Key", "secret123");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithSecretsKey("https://example.com", SECRET_KEY);

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers).isNotNull();
            assertThat(((TextValue) headers.get("X-Api-Key")).value()).isEqualTo("secret123");
        }

        @Test
        @DisplayName("subscriptionSecrets named headers appear in merged request")
        void whenSubscriptionSecretsHaveNamedHeadersThenHeadersInRequest() {
            val subSecrets = namedHttpSecrets(SECRET_KEY, "X-Sub-Key", "sub-value");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, subSecrets);
            val request    = requestWithSubscriptionSecretsKey("https://example.com", SECRET_KEY);

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers).isNotNull();
            assertThat(((TextValue) headers.get("X-Sub-Key")).value()).isEqualTo("sub-value");
        }

        @Test
        @DisplayName("pdpSecrets override policy headers on conflict")
        void whenPdpAndPolicyOverlapThenPdpWins() {
            val pdpSecrets = namedHttpSecrets(SECRET_KEY, "X-Trace", "pdp");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithKeyAndHeader("https://example.com", SECRET_KEY, "X-Trace", "policy");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(((TextValue) headers.get("X-Trace")).value()).isEqualTo("pdp");
        }

        @Test
        @DisplayName("policy headers override subscriptionSecrets on conflict")
        void whenSubscriptionAndPolicyOverlapThenPolicyWins() {
            val subSecrets = namedHttpSecrets(SECRET_KEY, "X-Trace", "sub");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, subSecrets);
            val request    = ObjectValue.builder()
                    .putAll(requestWithSubscriptionSecretsKey("https://example.com", SECRET_KEY))
                    .put("headers", ObjectValue.builder().put("X-Trace", Value.of("policy")).build()).build();

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(((TextValue) headers.get("X-Trace")).value()).isEqualTo("policy");
        }

        @Test
        @DisplayName("without any secrets only policy headers are used")
        void whenNoSecretsThenOnlyPolicyHeaders() {
            val request = requestWithHeaders("https://example.com", "Accept-Language", "en");

            val merged = HttpPolicyInformationPoint.mergeHeaders(EMPTY_CTX, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers).isNotNull();
            assertThat(((TextValue) headers.get("Accept-Language")).value()).isEqualTo("en");
        }

        @Test
        @DisplayName("secrets without http key yield only policy headers")
        void whenSecretsHaveNoHttpKeyThenOnlyPolicyHeaders() {
            val pdpSecrets = ObjectValue.builder().put("other", Value.of("irrelevant")).build();
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithKeyAndHeader("https://example.com", SECRET_KEY, "X-Custom", "value");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(((TextValue) headers.get("X-Custom")).value()).isEqualTo("value");
        }

        @Test
        @DisplayName("empty headers in the named secret yield only policy headers")
        void whenEmptyHeadersInSecretThenOnlyPolicyHeaders() {
            val namedObj   = ObjectValue.builder().put("headers", Value.EMPTY_OBJECT).build();
            val httpObj    = ObjectValue.builder().put(SECRET_KEY, namedObj).build();
            val pdpSecrets = ObjectValue.builder().put("http", httpObj).build();
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithKeyAndHeader("https://example.com", SECRET_KEY, "X-Custom", "value");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(((TextValue) headers.get("X-Custom")).value()).isEqualTo("value");
        }

        @Test
        @DisplayName("an operator secret overrides a case-varied policy header so only one value survives")
        void whenPolicyVariesHeaderCaseThenPdpSecretStillOverridesAndOnlyOneSurvives() {
            val pdpSecrets = namedHttpSecrets(SECRET_KEY, "X-Trace", "operator");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithKeyAndHeader("https://example.com", SECRET_KEY, "x-trace", "policy");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers.entrySet()).singleElement()
                    .satisfies(e -> assertThat(e.getKey()).isEqualToIgnoringCase("x-trace"))
                    .satisfies(e -> assertThat(((TextValue) e.getValue()).value()).isEqualTo("operator"));
        }
    }

    @Nested
    @DisplayName("Named credential selection via secretsKey")
    class SecretKeyResolution {

        @Test
        @DisplayName("secretsKey selects named credential set")
        void whenSecretsKeyMatchesNamedEntryThenUsesNamedHeaders() {
            val pdpSecrets = namedHttpSecrets("weather-api", "X-API-Key", "abc123");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithSecretsKey("https://example.com", "weather-api");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers).isNotNull();
            assertThat(((TextValue) headers.get("X-API-Key")).value()).isEqualTo("abc123");
        }

        @Test
        @DisplayName("unmatched secretsKey yields no headers from that source")
        void whenSecretsKeyDoesNotMatchThenNoHeadersFromThatSource() {
            val pdpSecrets = namedHttpSecrets("weather-api", "X-API-Key", "abc123");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithSecretsKey("https://example.com", "unknown-api");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            assertThat(merged.containsKey("headers")).isFalse();
        }

        @Test
        @DisplayName("without secretsKey no secret headers are contributed (there is no flat default)")
        void whenNoSecretsKeyThenNoSecretHeaders() {
            val pdpSecrets = namedHttpSecrets("some-api", "Authorization", "Bearer named-token");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = baseRequest("https://example.com");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            assertThat(merged.containsKey("headers")).isFalse();
        }

        @Test
        @DisplayName("secretsKey is stripped from merged request settings")
        void whenSecretsKeySpecifiedThenStrippedFromRequestSettings() {
            val pdpSecrets = namedHttpSecrets("my-api", "X-Key", "val");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = requestWithSecretsKey("https://example.com", "my-api");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            assertThat(merged.containsKey("secretsKey")).isFalse();
        }

        @Test
        @DisplayName("pdp named headers win over subscription named headers for the same key")
        void whenPdpAndSubscriptionHaveSameNamedKeyThenPdpWins() {
            val pdpSecrets = namedHttpSecrets("my-api", "Authorization", "Bearer pdp-named");
            val subSecrets = namedHttpSecrets("my-api", "Authorization", "Bearer sub-named");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, subSecrets);
            val request    = requestWithSecretsKey("https://example.com", "my-api");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(((TextValue) headers.get("Authorization")).value()).isEqualTo("Bearer pdp-named");
        }

        @Test
        @DisplayName("present but non-text secretsKey fails closed")
        void whenSecretsKeyPresentButNotTextThenNoHeadersFromThatSource() {
            val pdpSecrets = namedHttpSecrets("my-api", "Authorization", "Bearer named");
            val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request    = ObjectValue.builder().put("baseUrl", Value.of("https://example.com"))
                    .put("secretsKey", Value.of(123)).build();

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            assertThat(merged.containsKey("headers")).isFalse();
        }

        @Test
        @DisplayName("correct named service selected when multiple configured")
        void whenMultipleServicesConfiguredThenCorrectOneSelected() {
            val weatherHeaders  = ObjectValue.builder()
                    .put("headers", ObjectValue.builder().put("X-Weather-Key", Value.of("weather-val")).build())
                    .build();
            val internalHeaders = ObjectValue.builder()
                    .put("headers", ObjectValue.builder().put("X-Internal-Key", Value.of("internal-val")).build())
                    .build();
            val httpObj         = ObjectValue.builder().put("weather-api", weatherHeaders)
                    .put("internal-api", internalHeaders).build();
            val pdpSecrets      = ObjectValue.builder().put("http", httpObj).build();
            val ctx             = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
            val request         = requestWithSecretsKey("https://example.com", "internal-api");

            val merged = HttpPolicyInformationPoint.mergeHeaders(ctx, request);

            val headers = (ObjectValue) merged.get("headers");
            assertThat(headers.containsKey("X-Internal-Key")).isTrue();
            assertThat(headers.containsKey("X-Weather-Key")).isFalse();
            assertThat(((TextValue) headers.get("X-Internal-Key")).value()).isEqualTo("internal-val");
        }
    }

    @Nested
    @DisplayName("End-to-end secrets header injection")
    class EndToEndSecretsHeaderInjection {

        @Test
        @DisplayName("secrets headers arrive on the wire via MockWebServer")
        void whenSecretsConfiguredThenHeadersArriveOnWire() throws IOException, InterruptedException {
            val mockBackEnd = new MockWebServer();
            mockBackEnd.start();
            try {
                val mockResponse = new MockResponse().setBody("{\"status\":\"ok\"}").addHeader("Content-Type",
                        "application/json");
                mockBackEnd.enqueue(mockResponse);

                val baseUrl = "http://localhost:" + mockBackEnd.getPort();
                // The named secret pins the plaintext mock as a permitted destination,
                // so no separate insecure opt-in is needed on the request.
                val pdpSecrets = namedHttpSecretsWithDest("weather-api", baseUrl, "X-API-Key", "abc123");
                val ctx        = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
                val request    = ObjectValue.builder().put("baseUrl", Value.of(baseUrl))
                        .put("accept", Value.of("application/json")).put("secretsKey", Value.of("weather-api")).build();
                val realClient = newRealClient();
                val pip        = new HttpPolicyInformationPoint(realClient);

                try (val stream = pip.get(ctx, request)) {
                    StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                            .awaitsNext(v -> assertThat(v).isNotNull());
                }

                val recorded = mockBackEnd.takeRequest(5, TimeUnit.SECONDS);
                assertThat(recorded).isNotNull();
                assertThat(recorded.getHeader("X-API-Key")).isEqualTo("abc123");
                assertThat(recorded.getRequestUrl().toString()).doesNotContain("secretsKey");
            } finally {
                mockBackEnd.shutdown();
            }
        }

        @Test
        @DisplayName("non-credential policy header and secret header both arrive on the wire")
        void whenPolicyAndSecretsHeadersThenBothArrive() throws IOException, InterruptedException {
            val mockBackEnd = new MockWebServer();
            mockBackEnd.start();
            try {
                val mockResponse = new MockResponse().setBody("{\"status\":\"ok\"}").addHeader("Content-Type",
                        "application/json");
                mockBackEnd.enqueue(mockResponse);

                val baseUrl = "http://localhost:" + mockBackEnd.getPort();
                // A policy may carry non-credential headers. The named operator
                // secret supplies the Authorization and pins the destination.
                val pdpSecrets    = namedHttpSecretsWithDest("svc", baseUrl, "Authorization", "Bearer pdp-token");
                val ctx           = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
                val policyHeaders = ObjectValue.builder().put("Accept-Language", Value.of("de")).build();
                val request       = ObjectValue.builder().put("baseUrl", Value.of(baseUrl))
                        .put("accept", Value.of("application/json")).put("headers", policyHeaders)
                        .put("secretsKey", Value.of("svc")).build();
                val realClient    = newRealClient();
                val pip           = new HttpPolicyInformationPoint(realClient);

                try (val stream = pip.get(ctx, request)) {
                    StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                            .awaitsNext(v -> assertThat(v).isNotNull());
                }

                val recorded = mockBackEnd.takeRequest(5, TimeUnit.SECONDS);
                assertThat(recorded).isNotNull();
                assertThat(recorded.getHeader("Accept-Language")).isEqualTo("de");
                assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer pdp-token");
            } finally {
                mockBackEnd.shutdown();
            }
        }
    }

    @Nested
    @DisplayName("broker registration")
    class StoreRegistration {

        @Test
        @DisplayName("loads under the http namespace without errors")
        void whenLoadedIntoStoreThenRegistersUnderHttpNamespace() {
            try (val broker = new PolicyInformationPointAttributeBroker()) {
                val mapper    = JsonMapper.builder().build();
                val webClient = new BlockingWebClient(mapper, HttpClient.newHttpClient());
                val handle    = broker.load(new HttpPolicyInformationPoint(webClient));

                assertThat(handle.pipName()).isEqualTo("http");
                assertThat(handle.isLoaded()).isTrue();
                assertThat(broker.catalog()).containsExactly(handle);
            }
        }

        @Test
        @DisplayName("documents its environment attributes as environment attributes, and every attribute with its documentation")
        void whenLoadedThenEveryAttributeIsDocumentedAsTheKindItIs() {
            try (val broker = new PolicyInformationPointAttributeBroker()) {
                val mapper    = JsonMapper.builder().build();
                val webClient = new BlockingWebClient(mapper, HttpClient.newHttpClient());
                val entries   = broker.load(new HttpPolicyInformationPoint(webClient)).documentation().entries();

                assertThat(entries).noneMatch(entry -> entry.documentation().isBlank())
                        .filteredOn(entry -> entry.type() == EntryType.ENVIRONMENT_ATTRIBUTE)
                        .extracting(EntryDocumentation::name)
                        .containsExactlyInAnyOrder("get", "post", "put", "patch", "delete", "websocket");
            }
        }
    }

    @Test
    @DisplayName("the pollIntervalMs attribute option drives the http.get invocation poll interval end to end")
    void whenPollIntervalOptionOnHttpAttributeThenInvocationCarriesIt() {
        val invocation = evaluate("<http.get({\"baseUrl\": \"https://example.com\"})[{pollIntervalMs: 250}]>")
                .with("http.get", Value.of("ok")).onlyInvocation();

        assertThat(invocation.attributeName().full()).isEqualTo("http.get");
        assertThat(invocation.options().pollInterval()).isEqualTo(Duration.ofMillis(250));
    }

    @Test
    @DisplayName("the broker re-invokes the http attribute at the configured poll interval (repetition end to end)")
    void whenSubscribedWithShortPollIntervalThenBrokerReIssuesRequests() throws IOException {
        val server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest recordedRequest) {
                return new MockResponse().setBody("{\"v\":1}").addHeader("Content-Type", "application/json");
            }
        });
        server.start();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            broker.load(new HttpPolicyInformationPoint(
                    new BlockingWebClient(JsonMapper.builder().build(), HttpClient.newHttpClient())));
            val request    = ObjectValue.builder().put("baseUrl", Value.of("http://localhost:" + server.getPort()))
                    .build();
            val invocation = new AttributeFinderInvocation("test-pdp", "http.get", List.of(request),
                    new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(50), Duration.ofMillis(50),
                            Duration.ZERO, 0L, false),
                    EMPTY_CTX);

            val subscription = broker.open("poll-e2e", Set.of(invocation), snapshot -> Set.of(invocation));
            try {
                // A single-shot HTTP attribute re-issued by the broker poll interval must
                // produce multiple requests, no in-PIP looping.
                Awaitility.await().atMost(Duration.ofSeconds(5))
                        .untilAsserted(() -> assertThat(server.getRequestCount()).isGreaterThanOrEqualTo(2));
            } finally {
                subscription.close();
            }
        } finally {
            server.shutdown();
        }
    }

    @Nested
    @DisplayName("Credential guards")
    class CredentialGuards {

        @ParameterizedTest(name = "{0}")
        @MethodSource("rejectedRequests")
        @DisplayName("a credential-unsafe request errors and never reaches the client")
        void whenCredentialUnsafeRequestThenErrorAndNoCall(String name, AttributeAccessContext ctx,
                ObjectValue request) {
            val pip    = new HttpPolicyInformationPoint(mockClient);
            val stream = pip.get(ctx, request);
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            verify(mockClient, never()).httpRequest(any(), any());
        }

        static java.util.stream.Stream<Arguments> rejectedRequests() {
            val boundCtx  = new AttributeAccessContext(Value.EMPTY_OBJECT,
                    namedHttpSecretsWithDest("svc", "https://api.corp", "Authorization", "Bearer x"),
                    Value.EMPTY_OBJECT);
            val subCtx    = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT,
                    namedHttpSecretsWithDest("svc", "https://api.corp", "Authorization", "Bearer sub"));
            val noDestCtx = new AttributeAccessContext(Value.EMPTY_OBJECT,
                    namedHttpSecrets("svc", "Authorization", "Bearer x"), Value.EMPTY_OBJECT);
            return java.util.stream.Stream.of(
                    arguments("policy Authorization header", EMPTY_CTX,
                            requestWithHeaders("https://api.corp", "Authorization", "Bearer policy")),
                    arguments("policy Proxy-Authorization header", EMPTY_CTX,
                            requestWithHeaders("https://api.corp", "Proxy-Authorization", "Basic policy")),
                    arguments("policy credential header, case-insensitive", EMPTY_CTX,
                            requestWithHeaders("https://api.corp", "authorization", "Bearer policy")),
                    arguments("secret to a host outside its allowlist", boundCtx,
                            requestWithSecretsKey("https://attacker.example.com", "svc")),
                    arguments("secret to a look-alike host suffix", boundCtx,
                            requestWithSecretsKey("https://api.corp.attacker.com", "svc")),
                    arguments("secret over a downgraded scheme", boundCtx,
                            requestWithSecretsKey("http://api.corp", "svc")),
                    arguments("secret to a mismatched port", boundCtx,
                            requestWithSecretsKey("https://api.corp:8443", "svc")),
                    arguments("secret with no allowedBaseUrls declared", noDestCtx,
                            requestWithSecretsKey("https://api.corp", "svc")),
                    arguments("subscription secret to a disallowed host", subCtx,
                            requestWithSubscriptionSecretsKey("https://attacker.example.com", "svc")));
        }

        @Test
        @DisplayName("a secret whose destination is permitted reaches the client with secretsKey stripped")
        void whenDestinationPermittedThenClientCalledWithoutMetadata() {
            stubHttpRequest(mockClient);
            val ctx = new AttributeAccessContext(Value.EMPTY_OBJECT,
                    namedHttpSecretsWithDest("svc", "https://api.corp", "X-Api-Key", "secret"), Value.EMPTY_OBJECT);
            val pip = new HttpPolicyInformationPoint(mockClient);

            pip.get(ctx, requestWithSecretsKey("https://api.corp/v1/data", "svc"));

            val captor = ArgumentCaptor.forClass(ObjectValue.class);
            verify(mockClient, times(1)).httpRequest(eq("GET"), captor.capture());
            assertThat(captor.getValue().containsKey("secretsKey")).isFalse();
        }

        @Test
        @DisplayName("an operator may pin a plaintext destination explicitly")
        void whenAllowlistPinsHttpThenClientCalled() {
            stubHttpRequest(mockClient);
            val ctx = pdpContext(namedHttpSecretsWithDest("svc", "http://legacy.corp", "X-Api-Key", "secret"));
            val pip = new HttpPolicyInformationPoint(mockClient);

            pip.get(ctx, requestWithSecretsKey("http://legacy.corp/x", "svc"));

            verify(mockClient, times(1)).httpRequest(eq("GET"), any());
        }

        @Test
        @DisplayName("a plain http request without any secret is not gated")
        void whenNoSecretThenClientCalled() {
            stubHttpRequest(mockClient);
            val pip = new HttpPolicyInformationPoint(mockClient);

            pip.get(EMPTY_CTX, baseRequest("http://example.com"));

            verify(mockClient, times(1)).httpRequest(eq("GET"), any());
        }

        @Test
        @DisplayName("the websocket route enforces the destination contract")
        void whenWebSocketSecretToDisallowedHostThenErrorAndNoConnect() {
            val ctx    = pdpContext(namedHttpSecretsWithDest("svc", "wss://api.corp", "X-Api-Key", "secret"));
            val pip    = new HttpPolicyInformationPoint(mockClient);
            val stream = pip.websocket(ctx, requestWithSecretsKey("wss://attacker.example.com", "svc"));
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            verify(mockClient, never()).consumeWebSocket(any());
        }

        @Test
        @DisplayName("the entity form applies the destination contract to the resolved resource URL")
        void whenEntityFormSecretToDisallowedHostThenError() {
            val ctx    = pdpContext(namedHttpSecretsWithDest("svc", "https://api.corp", "X-Api-Key", "secret"));
            val pip    = new HttpPolicyInformationPoint(mockClient);
            val stream = pip.get((TextValue) Value.of("https://attacker.example.com"), ctx,
                    requestWithSecretsKey("https://attacker.example.com", "svc"));
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            verify(mockClient, never()).httpRequest(any(), any());
        }
    }

    @Nested
    @DisplayName("Secrets of the PDP and of the subscription")
    class SecretsOfThePdpAndOfTheSubscription {

        private static final String API       = "https://api.corp";
        private static final String OF_PDP    = "operator-api";
        private static final String OF_CALLER = "caller-api";

        @MethodSource("sentHeaders")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a key reads only the secrets it names, and the request carries neither key")
        void whenAKeyNamesAnEntryThenOnlyTheSecretsOfThatKeyAreRead(String name, ObjectValue pdpSecrets,
                ObjectValue subscriptionSecrets, ObjectValue request, ObjectValue expectedHeaders) {
            stubHttpRequest(mockClient);
            val ctx = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, subscriptionSecrets);
            val pip = new HttpPolicyInformationPoint(mockClient);

            pip.get(ctx, request);

            val captor = ArgumentCaptor.forClass(ObjectValue.class);
            verify(mockClient, times(1)).httpRequest(eq("GET"), captor.capture());
            val expected = ObjectValue.builder().put("baseUrl", Value.of(API));
            if (!expectedHeaders.isEmpty()) {
                expected.put("headers", expectedHeaders);
            }
            assertThat(captor.getValue()).isEqualTo(expected.build());
        }

        static java.util.stream.Stream<Arguments> sentHeaders() {
            val none          = Value.EMPTY_OBJECT;
            val ofPdp         = namedHttpSecretsWithDest(OF_PDP, API, "X-Operator", "operator");
            val ofCaller      = namedHttpSecretsWithDest(OF_CALLER, API, "X-Caller", "caller");
            val sameNameAtPdp = namedHttpSecretsWithDest("shared", API, "X-Trace", "operator");
            val sameNameAtSub = namedHttpSecretsWithDest("shared", API, "X-Trace", "caller");
            return java.util.stream.Stream.of(
                    arguments("secretsKey names an entry of the PDP", ofPdp, none, requestWithSecretsKey(API, OF_PDP),
                            headers("X-Operator", "operator")),
                    arguments("subscriptionSecretsKey names an entry of the subscription", none, ofCaller,
                            requestWithSubscriptionSecretsKey(API, OF_CALLER), headers("X-Caller", "caller")),
                    arguments("both keys name entries with different headers", ofPdp, ofCaller,
                            requestWithBothSecretsKeys(API, OF_PDP, OF_CALLER),
                            ObjectValue.builder().put("X-Caller", Value.of("caller"))
                                    .put("X-Operator", Value.of("operator")).build()),
                    arguments("secretsKey names an entry that only the subscription has", none, ofCaller,
                            requestWithSecretsKey(API, OF_CALLER), none),
                    arguments("subscriptionSecretsKey names an entry that only the PDP has", ofPdp, none,
                            requestWithSubscriptionSecretsKey(API, OF_PDP), none),
                    arguments("both have an entry of the name and only secretsKey names it", sameNameAtPdp,
                            sameNameAtSub, requestWithSecretsKey(API, "shared"), headers("X-Trace", "operator")),
                    arguments("both have an entry of the name and only subscriptionSecretsKey names it", sameNameAtPdp,
                            sameNameAtSub, requestWithSubscriptionSecretsKey(API, "shared"),
                            headers("X-Trace", "caller")),
                    arguments("neither key is given", ofPdp, ofCaller, baseRequest(API), none),
                    arguments(
                            "subscriptionSecretsKey is no text", none, ofCaller, ObjectValue.builder()
                                    .put("baseUrl", Value.of(API)).put("subscriptionSecretsKey", Value.of(123)).build(),
                            none));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("refusedRequests")
        @DisplayName("a request that the secrets do not allow is an error and never reaches the client")
        void whenTheSecretsDoNotAllowTheRequestThenErrorAndNoCall(String name, ObjectValue pdpSecrets,
                ObjectValue subscriptionSecrets, ObjectValue request, Value expectedError) {
            val ctx    = new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, subscriptionSecrets);
            val pip    = new HttpPolicyInformationPoint(mockClient);
            val stream = pip.get(ctx, request);
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(v -> assertThat(v).isEqualTo(expectedError));
            verify(mockClient, never()).httpRequest(any(), any());
        }

        static java.util.stream.Stream<Arguments> refusedRequests() {
            val bothKeys  = requestWithBothSecretsKeys(API, OF_PDP, OF_CALLER);
            val elsewhere = "https://elsewhere.corp";
            return java.util.stream.Stream.of(
                    arguments("both entries set the same header",
                            namedHttpSecretsWithDest(OF_PDP, API, "X-Trace", "operator"),
                            namedHttpSecretsWithDest(OF_CALLER, API, "X-Trace", "caller"), bothKeys,
                            Value.error(HttpPolicyInformationPoint.ERROR_SECRET_HEADER_COLLISION, OF_PDP, OF_CALLER,
                                    "X-Trace")),
                    arguments("both entries set the same header in another case",
                            namedHttpSecretsWithDest(OF_PDP, API, "X-Trace", "operator"),
                            namedHttpSecretsWithDest(OF_CALLER, API, "x-trace", "caller"), bothKeys,
                            Value.error(HttpPolicyInformationPoint.ERROR_SECRET_HEADER_COLLISION, OF_PDP, OF_CALLER,
                                    "X-Trace")),
                    arguments("the entry of the subscription does not permit the destination",
                            namedHttpSecretsWithDest(OF_PDP, API, "X-Operator", "operator"),
                            namedHttpSecretsWithDest(OF_CALLER, elsewhere, "X-Caller", "caller"), bothKeys,
                            Value.error(HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED, OF_CALLER,
                                    API)),
                    arguments("the entry of the PDP does not permit the destination",
                            namedHttpSecretsWithDest(OF_PDP, elsewhere, "X-Operator", "operator"),
                            namedHttpSecretsWithDest(OF_CALLER, API, "X-Caller", "caller"), bothKeys, Value.error(
                                    HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED, OF_PDP, API)));
        }

        private static ObjectValue headers(String name, String value) {
            return ObjectValue.builder().put(name, Value.of(value)).build();
        }
    }

    @Nested
    @DisplayName("Destination of a secret")
    class SecretDestinations {

        private static final String BOUND_TO_PUBLIC = "https://api.corp/public";

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a secret is refused to a URL of baseUrl and path that lies outside its allowedBaseUrls or has a dot segment")
        void whenUrlOfBaseUrlAndPathIsNotPermittedThenErrorAndNoCall(String name, String allowedBaseUrl, String baseUrl,
                String path) {
            val ctx     = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, allowedBaseUrl, "X-Api-Key", "secret"));
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = requestWithPathAndSecretsKey(baseUrl, Value.of(path));

            val stream = pip.get(ctx, request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(Value.error(
                    HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED, SECRET_KEY, baseUrl + path));
        }

        static java.util.stream.Stream<Arguments> whenUrlOfBaseUrlAndPathIsNotPermittedThenErrorAndNoCall() {
            return java.util.stream.Stream.of(
                    arguments("path that turns the host into userinfo", "http://allowed.example",
                            "http://allowed.example", "@attacker.example/steal"),
                    arguments("path that adds a port", "http://allowed.example", "http://allowed.example",
                            ":8443/steal"),
                    arguments("path that extends the host", "https://api.corp", "https://api.corp",
                            ".attacker.example/x"),
                    arguments("path that extends the last segment of the prefix", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC,
                            "ations"),
                    arguments("segment .. that leaves the prefix", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/../private"),
                    arguments("segment .. at the end", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/x/.."),
                    arguments("segment .", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/./x"),
                    arguments("segment .. with both dots percent-encoded", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC,
                            "/%2e%2e/private"),
                    arguments("segment .. with the first dot percent-encoded in upper case", BOUND_TO_PUBLIC,
                            BOUND_TO_PUBLIC, "/%2E./private"),
                    arguments("segment .. with the second dot percent-encoded", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC,
                            "/.%2e/private"),
                    arguments("segment . percent-encoded", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/%2e/private"),
                    arguments("segment .. with a path parameter", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/..;x=1/private"),
                    arguments("segment .. before a percent-encoded slash", BOUND_TO_PUBLIC, BOUND_TO_PUBLIC,
                            "/..%2Fprivate"),
                    arguments("segment .. between a percent-encoded slash and a percent-encoded backslash",
                            BOUND_TO_PUBLIC, BOUND_TO_PUBLIC, "/x%2f%2e%2e%5Cprivate"),
                    arguments("segment .. in the baseUrl", BOUND_TO_PUBLIC, "https://api.corp/public/../private", ""));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a secret travels to a URL of baseUrl and path within its allowedBaseUrls, and the client gets baseUrl and path as the policy wrote them")
        void whenUrlOfBaseUrlAndPathIsPermittedThenClientGetsTheSettings(String name, String baseUrl, Value path) {
            stubHttpRequest(mockClient);
            val ctx      = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, BOUND_TO_PUBLIC, "X-Api-Key", "secret"));
            val pip      = new HttpPolicyInformationPoint(mockClient);
            val expected = ObjectValue.builder().put("baseUrl", Value.of(baseUrl)).put("path", path)
                    .put("headers", ObjectValue.builder().put("X-Api-Key", Value.of("secret")).build()).build();

            pip.get(ctx, requestWithPathAndSecretsKey(baseUrl, path));

            verify(mockClient, times(1)).httpRequest("GET", expected);
        }

        static java.util.stream.Stream<Arguments> whenUrlOfBaseUrlAndPathIsPermittedThenClientGetsTheSettings() {
            return java.util.stream.Stream.of(
                    arguments("prefix in the baseUrl and the rest in the path", BOUND_TO_PUBLIC, Value.of("/v1/items")),
                    arguments("host in the baseUrl and the prefix in the path", "https://api.corp",
                            Value.of("/public/x")),
                    arguments("dots in the query only", BOUND_TO_PUBLIC, Value.of("/v1/items?x=..")),
                    arguments("dots within segments", BOUND_TO_PUBLIC, Value.of("/a..b/.hidden/c.../%2ex")),
                    arguments("path that is a number counts as no path", BOUND_TO_PUBLIC, Value.of(5)),
                    arguments("path that is null counts as no path", BOUND_TO_PUBLIC, Value.NULL));
        }

        @Test
        @DisplayName("a request without a secret is not judged, so its dot segments reach the client as written")
        void whenNoSecretIsSelectedThenDotSegmentsReachTheClient() {
            stubHttpRequest(mockClient);
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of("http://api.corp/public"))
                    .put("path", Value.of("/../private")).build();

            pip.get(EMPTY_CTX, request);

            verify(mockClient, times(1)).httpRequest("GET", request);
        }

        @Test
        @DisplayName("a secret is refused when the request has no baseUrl")
        void whenSecretIsSelectedWithoutBaseUrlThenErrorAndNoCall() {
            val ctx     = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, BOUND_TO_PUBLIC, "X-Api-Key", "secret"));
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("path", Value.of("/public/x"))
                    .put("secretsKey", Value.of(SECRET_KEY)).build();

            val stream = pip.get(ctx, request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                    Value.error(HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED, SECRET_KEY, "null"));
        }

        @Test
        @DisplayName("the websocket route judges the URL of baseUrl and path")
        void whenWebSocketPathLeavesThePrefixThenErrorAndNoConnect() {
            val allowed = "wss://api.corp/public";
            val ctx     = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, allowed, "X-Api-Key", "secret"));
            val pip     = new HttpPolicyInformationPoint(mockClient);

            val stream = pip.websocket(ctx, requestWithPathAndSecretsKey(allowed, Value.of("/../private")));

            verify(mockClient, never()).consumeWebSocket(any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED,
                            SECRET_KEY, allowed + "/../private"));
        }

        @Test
        @DisplayName("the entity form judges the URL of the resource URL and the path")
        void whenEntityFormPathLeavesThePrefixThenErrorAndNoCall() {
            val ctx = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, BOUND_TO_PUBLIC, "X-Api-Key", "secret"));
            val pip = new HttpPolicyInformationPoint(mockClient);

            val stream = pip.get((TextValue) Value.of(BOUND_TO_PUBLIC), ctx,
                    requestWithPathAndSecretsKey("https://ignored.example", Value.of("/../private")));

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED,
                            SECRET_KEY, BOUND_TO_PUBLIC + "/../private"));
        }
    }

    @Nested
    @DisplayName("Destinations the operator allows in the variable http")
    class AllowedDestinations {

        private static final String API = "https://api.example.com/v1";

        static List<Arguments> destinationsOutsideTheList() {
            return List.of(arguments("loopback address", "http://127.0.0.1:8080", "/admin"),
                    arguments("host that extends an allowed host", "https://api.example.com.evil.org", "/v1/users"),
                    arguments("other scheme", "http://api.example.com", "/v1/users"),
                    arguments("other port", "https://api.example.com:8443", "/v1/users"),
                    arguments("path beside the prefix", "https://api.example.com", "/v2/users"),
                    arguments("path that extends the last segment of the prefix", API, "beta/users"),
                    arguments("path that turns the host into userinfo", "https://api.example.com",
                            "@attacker.example/v1"),
                    arguments("segment .. that leaves the prefix", API, "/../admin"),
                    arguments("segment .. with both dots percent-encoded", API, "/%2e%2e/admin"),
                    arguments("URL that cannot be read", "https://api.example.com/v1/ users", ""));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("destinationsOutsideTheList")
        @DisplayName("a request to a destination outside the list is an error and nothing is sent")
        void whenDestinationIsOutsideTheListThenErrorAndNoCall(String name, String baseUrl, String path) {
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of(baseUrl)).put("path", Value.of(path)).build();

            val stream = pip.get(allowing(Value.of(API)), request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, baseUrl + path));
        }

        static List<Arguments> destinationsWithinTheList() {
            return List.of(arguments("the prefix itself", API, ""), arguments("path below the prefix", API, "/users/7"),
                    arguments("host in the baseUrl and the prefix in the path", "https://api.example.com", "/v1/users"),
                    arguments("host in another case", "https://API.Example.com/v1", "/users"),
                    arguments("default port written out", "https://api.example.com:443/v1", "/users"),
                    arguments("second prefix of the list", "http://localhost:8080", "/health"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("destinationsWithinTheList")
        @DisplayName("a request to a destination within the list reaches the client as the policy wrote it")
        void whenDestinationIsWithinTheListThenClientGetsTheSettings(String name, String baseUrl, String path) {
            stubHttpRequest(mockClient);
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of(baseUrl)).put("path", Value.of(path)).build();

            pip.get(allowing(Value.of(API), Value.of("http://localhost:8080")), request);

            verify(mockClient, times(1)).httpRequest("GET", request);
        }

        static List<Arguments> listsThatAllowNothing() {
            return List.of(arguments("empty list", Value.EMPTY_ARRAY), arguments("list that is a text", Value.of(API)),
                    arguments("list that is null", Value.NULL),
                    arguments("list without a text", Value.ofArray(Value.of(5), Value.TRUE)),
                    arguments("prefix without a scheme", Value.ofArray(Value.of("api.example.com/v1"))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("listsThatAllowNothing")
        @DisplayName("a list that names no usable prefix allows no destination")
        void whenTheListNamesNoUsablePrefixThenErrorAndNoCall(String name, Value allowedBaseUrls) {
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of(API)).build();

            val stream = pip.get(variablesContext(httpVariable(allowedBaseUrls)), request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, API));
        }

        static List<Arguments> variablesWithoutAList() {
            return List.of(arguments("no variable http", Value.EMPTY_OBJECT),
                    arguments("variable http without allowedBaseUrls",
                            ObjectValue.builder().put("http", Value.EMPTY_OBJECT).build()),
                    arguments("variable http that is no object",
                            ObjectValue.builder().put("http", Value.of("text")).build()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("variablesWithoutAList")
        @DisplayName("without a list every destination reaches the client")
        void whenNoListIsSetThenEveryDestinationReachesTheClient(String name, ObjectValue variables) {
            stubHttpRequest(mockClient);
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of("http://127.0.0.1:8080/admin")).build();

            pip.get(variablesContext(variables), request);

            verify(mockClient, times(1)).httpRequest("GET", request);
        }

        @Test
        @DisplayName("a request without a baseUrl is outside every list")
        void whenRequestHasNoBaseUrlThenErrorAndNoCall() {
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("path", Value.of("/v1/users")).build();

            val stream = pip.get(allowing(Value.of(API)), request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, "null"));
        }

        @Test
        @DisplayName("a WebSocket is judged by the same list and connects within it")
        void whenWebSocketIsWithinTheListThenItConnectsAndOutsideItIsAnError() {
            stubWebSocket(mockClient);
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val ctx     = allowing(Value.of("wss://events.example.com"));
            val within  = ObjectValue.builder().put("baseUrl", Value.of("wss://events.example.com/feed")).build();
            val outside = ObjectValue.builder().put("baseUrl", Value.of("ws://127.0.0.1:9000/feed")).build();

            pip.websocket(ctx, within);
            val refused = pip.websocket(ctx, outside);

            verify(mockClient, times(1)).consumeWebSocket(any());
            verify(mockClient, times(1)).consumeWebSocket(within);
            StreamAssertions.assertThat(refused).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                    Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, "ws://127.0.0.1:9000/feed"));
        }

        @Test
        @DisplayName("the entity form judges the resource URL, not a baseUrl of the settings")
        void whenEntityFormNamesADestinationOutsideTheListThenErrorAndNoCall() {
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val request = ObjectValue.builder().put("baseUrl", Value.of(API)).build();

            val stream = pip.get((TextValue) Value.of("http://127.0.0.1:8080"), allowing(Value.of(API)), request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                    Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, "http://127.0.0.1:8080"));
        }

        @Test
        @DisplayName("a secret that permits a destination does not open it when the list does not hold it")
        void whenASecretPermitsADestinationOutsideTheListThenErrorAndNoCall() {
            val internal = "https://internal.example.com";
            val ctx      = new AttributeAccessContext(httpVariable(Value.ofArray(Value.of(API))),
                    namedHttpSecretsWithDest(SECRET_KEY, internal, "X-Api-Key", "secret"), Value.EMPTY_OBJECT);
            val pip      = new HttpPolicyInformationPoint(mockClient);

            val stream = pip.get(ctx, requestWithPathAndSecretsKey(internal, Value.of("/x")));

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                    .awaitsNext(Value.error(HttpPolicyInformationPoint.ERROR_DESTINATION_NOT_ALLOWED, internal + "/x"));
        }

        @Test
        @DisplayName("the list does not open a destination to a secret that is not bound to it")
        void whenTheListHoldsADestinationASecretIsNotBoundToThenErrorAndNoCall() {
            val ctx = new AttributeAccessContext(httpVariable(Value.ofArray(Value.of(API))),
                    namedHttpSecretsWithDest(SECRET_KEY, "https://other.example.com", "X-Api-Key", "secret"),
                    Value.EMPTY_OBJECT);
            val pip = new HttpPolicyInformationPoint(mockClient);

            val stream = pip.get(ctx, requestWithPathAndSecretsKey(API, Value.of("/users")));

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(Value.error(
                    HttpPolicyInformationPoint.ERROR_SECRET_DESTINATION_NOT_PERMITTED, SECRET_KEY, API + "/users"));
        }

        @Test
        @DisplayName("a policy that carries a credential is told so first, whatever its destination")
        void whenAPolicyCarriesACredentialToADestinationOutsideTheListThenTheCredentialIsTheError() {
            val pip     = new HttpPolicyInformationPoint(mockClient);
            val headers = ObjectValue.builder().put("Authorization", Value.of("Bearer leaked")).build();
            val request = ObjectValue.builder().put("baseUrl", Value.of("http://127.0.0.1:8080"))
                    .put("headers", headers).build();

            val stream = pip.get(allowing(Value.of(API)), request);

            verify(mockClient, never()).httpRequest(any(), any());
            StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                    Value.error(HttpPolicyInformationPoint.ERROR_POLICY_CREDENTIAL_HEADER, "Authorization"));
        }

        private static AttributeAccessContext allowing(Value... allowedBaseUrls) {
            return variablesContext(httpVariable(Value.ofArray(allowedBaseUrls)));
        }

        private static ObjectValue httpVariable(Value allowedBaseUrls) {
            return ObjectValue.builder()
                    .put("http", ObjectValue.builder().put("allowedBaseUrls", allowedBaseUrls).build()).build();
        }

        private static AttributeAccessContext variablesContext(ObjectValue variables) {
            return new AttributeAccessContext(variables, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        }
    }

    @Nested
    @DisplayName("Requests of a secret on the wire")
    class SecretsOnTheWire {

        private static final String SECRET = "TOPSECRET";

        private MockWebServer server;

        @BeforeEach
        void startServer() throws IOException {
            server = new MockWebServer();
            server.enqueue(new MockResponse().setBody("{\"status\":\"ok\"}"));
            server.start();
        }

        @AfterEach
        void stopServer() throws IOException {
            server.shutdown();
        }

        private String serverUrl() {
            return "http://localhost:" + server.getPort();
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a path that would carry the secret out of its allowedBaseUrls is an error value, and no request is sent")
        void whenPathLeavesAllowedBaseUrlsThenNothingIsSent(String name, String allowedBaseUrl, String baseUrl,
                String path) {
            val allowed = allowedBaseUrl.replace("SERVER", serverUrl());
            val ctx     = pdpContext(namedHttpSecretsWithDest(SECRET_KEY, allowed, "X-Api-Key", SECRET));
            val pip     = new HttpPolicyInformationPoint(newRealClient());
            val request = requestWithPathAndSecretsKey(baseUrl.replace("SERVER", serverUrl()),
                    Value.of(path.replace("PORT", String.valueOf(server.getPort()))));

            try (val stream = pip.get(ctx, request)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class)).awaitsCompletion();
            }
            assertThat(server.getRequestCount()).isZero();
        }

        static java.util.stream.Stream<Arguments> whenPathLeavesAllowedBaseUrlsThenNothingIsSent() {
            return java.util.stream.Stream.of(
                    arguments("path that turns the allowed host into userinfo of another host",
                            "http://allowed.example", "http://allowed.example", "@localhost:PORT/steal"),
                    arguments("segment .. that leaves the prefix", "SERVER/public", "SERVER/public", "/../private"),
                    arguments("percent-encoded segment .. that leaves the prefix", "SERVER/public", "SERVER/public",
                            "/%2e%2e/private"));
        }

        @Test
        @DisplayName("a secret bound to a path prefix arrives when the baseUrl is the host and the path holds the prefix")
        void whenPrefixIsInThePathThenSecretArrives() throws InterruptedException {
            val ctx     = pdpContext(
                    namedHttpSecretsWithDest(SECRET_KEY, serverUrl() + "/public", "X-Api-Key", SECRET));
            val pip     = new HttpPolicyInformationPoint(newRealClient());
            val request = requestWithPathAndSecretsKey(serverUrl(), Value.of("/public/x"));

            try (val stream = pip.get(ctx, request)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ObjectValue.class));
            }

            assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull().satisfies(
                    recorded -> assertThat(recorded.getPath()).isEqualTo("/public/x"),
                    recorded -> assertThat(recorded.getHeader("X-Api-Key")).isEqualTo(SECRET));
        }

        @Test
        @DisplayName("a secret with a line feed is an error value that does not show the secret, and no request is sent")
        void whenSecretHoldsLineFeedThenErrorDoesNotShowIt() {
            val ctx = pdpContext(
                    namedHttpSecretsWithDest(SECRET_KEY, serverUrl(), "X-Api-Key", SECRET + "\nInjected: 1"));
            val pip = new HttpPolicyInformationPoint(newRealClient());

            try (val stream = pip.get(ctx, requestWithSecretsKey(serverUrl(), SECRET_KEY))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOfSatisfying(ErrorValue.class,
                                error -> assertThat(error.message()).doesNotContain(SECRET)))
                        .awaitsCompletion();
            }
            assertThat(server.getRequestCount()).isZero();
        }

        @Test
        @DisplayName("a request names the engine and its version as the user agent")
        void whenRequestIsSentThenUserAgentNamesTheEngineVersion() throws InterruptedException {
            val pip = new HttpPolicyInformationPoint(newRealClient());

            try (val stream = pip.get(EMPTY_CTX, baseRequest(serverUrl()))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ObjectValue.class));
            }

            assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull()
                    .satisfies(recorded -> assertThat(recorded.getHeaders().values("User-Agent"))
                            .containsExactly("SAPL/" + SaplBuildInfo.version()));
        }
    }

    @Nested
    @DisplayName("Documentation")
    class Documentation {

        @Test
        @DisplayName("the examples of the websocket attributes connect to URLs of the schemes ws and wss only")
        void whenWebSocketIsDocumentedThenItsExamplesUseWebSocketSchemes() {
            assertThat(documentationOf("websocket")).isNotEmpty()
                    .allSatisfy(documentation -> assertThat(documentation).doesNotContain("http://", "https://"));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "get", "post", "put", "patch", "delete" })
        @DisplayName("the documentation of an attribute does not tell that the request settings set the polling")
        void whenAttributeIsDocumentedThenPollingIsNoSetting(String attribute) {
            assertThat(documentationOf(attribute)).isNotEmpty()
                    .allSatisfy(documentation -> assertThat(documentation).doesNotContain("polls it according"));
        }

        private static List<String> documentationOf(String attribute) {
            try (val broker = new PolicyInformationPointAttributeBroker()) {
                return broker.load(new HttpPolicyInformationPoint(newRealClient())).documentation().entries().stream()
                        .filter(entry -> attribute.equals(entry.name())).map(EntryDocumentation::documentation)
                        .toList();
            }
        }
    }

    private static void stubHttpRequest(BlockingWebClient client) {
        when(client.httpRequest(any(), any())).thenAnswer(invocation -> emittingStream());
    }

    private static void stubWebSocket(BlockingWebClient client) {
        when(client.consumeWebSocket(any())).thenAnswer(invocation -> emittingStream());
    }

    private static Stream<Value> emittingStream() {
        val s = new LatestSlotStream<Value>();
        s.put(Value.of(1));
        s.complete();
        return s;
    }

    private static BlockingWebClient newRealClient() {
        return new BlockingWebClient(JsonMapper.builder().build(), HttpClient.newHttpClient());
    }

    private static ObjectValue baseRequest(String url) {
        return ObjectValue.builder().put("baseUrl", Value.of(url)).build();
    }

    private static ObjectValue requestWithHeaders(String url, String headerName, String headerValue) {
        val headers = ObjectValue.builder().put(headerName, Value.of(headerValue)).build();
        return ObjectValue.builder().put("baseUrl", Value.of(url)).put("headers", headers).build();
    }

    private static ObjectValue requestWithSecretsKey(String url, String secretsKey) {
        return ObjectValue.builder().put("baseUrl", Value.of(url)).put("secretsKey", Value.of(secretsKey)).build();
    }

    private static ObjectValue requestWithSubscriptionSecretsKey(String url, String subscriptionSecretsKey) {
        return ObjectValue.builder().put("baseUrl", Value.of(url))
                .put("subscriptionSecretsKey", Value.of(subscriptionSecretsKey)).build();
    }

    private static ObjectValue requestWithBothSecretsKeys(String url, String secretsKey,
            String subscriptionSecretsKey) {
        return ObjectValue.builder().put("baseUrl", Value.of(url)).put("secretsKey", Value.of(secretsKey))
                .put("subscriptionSecretsKey", Value.of(subscriptionSecretsKey)).build();
    }

    private static ObjectValue requestWithPathAndSecretsKey(String url, Value path) {
        return ObjectValue.builder().put("baseUrl", Value.of(url)).put("path", path)
                .put("secretsKey", Value.of(SECRET_KEY)).build();
    }

    private static ObjectValue requestWithKeyAndHeader(String url, String secretsKey, String headerName,
            String headerValue) {
        val headers = ObjectValue.builder().put(headerName, Value.of(headerValue)).build();
        return ObjectValue.builder().put("baseUrl", Value.of(url)).put("secretsKey", Value.of(secretsKey))
                .put("headers", headers).build();
    }

    private static ObjectValue namedHttpSecrets(String name, String headerName, String headerValue) {
        val headers  = ObjectValue.builder().put(headerName, Value.of(headerValue)).build();
        val namedObj = ObjectValue.builder().put("headers", headers).build();
        val httpObj  = ObjectValue.builder().put(name, namedObj).build();
        return ObjectValue.builder().put("http", httpObj).build();
    }

    private static ObjectValue namedHttpSecretsWithDest(String name, String allowedBaseUrl, String headerName,
            String headerValue) {
        val headers  = ObjectValue.builder().put(headerName, Value.of(headerValue)).build();
        val allowed  = Value.ofArray(Value.of(allowedBaseUrl));
        val namedObj = ObjectValue.builder().put("allowedBaseUrls", allowed).put("headers", headers).build();
        val httpObj  = ObjectValue.builder().put(name, namedObj).build();
        return ObjectValue.builder().put("http", httpObj).build();
    }

    private static AttributeAccessContext pdpContext(ObjectValue pdpSecrets) {
        return new AttributeAccessContext(Value.EMPTY_OBJECT, pdpSecrets, Value.EMPTY_OBJECT);
    }

    @FunctionalInterface
    interface EnvironmentAttributeInvoker {
        Stream<Value> invoke(HttpPolicyInformationPoint pip, AttributeAccessContext ctx, ObjectValue requestSettings);
    }

    @FunctionalInterface
    interface EntityAttributeInvoker {
        Stream<Value> invoke(HttpPolicyInformationPoint pip, TextValue url, AttributeAccessContext ctx,
                ObjectValue requestSettings);
    }

    @FunctionalInterface
    interface NoArgsEntityAttributeInvoker {
        Stream<Value> invoke(HttpPolicyInformationPoint pip, TextValue url, AttributeAccessContext ctx);
    }

}
