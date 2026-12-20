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
package io.sapl.pdp.remote;

import static io.sapl.api.model.Value.error;
import static io.sapl.api.model.Value.ofObject;
import static io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.ERROR_AUTH_FAILED;
import static io.sapl.pdp.remote.RemotePdpRetry.ERROR_STREAM_RECONNECT;
import static io.sapl.pdp.remote.RemotePdpRetry.RETRY_ESCALATION_THRESHOLD;
import static java.time.Duration.ofMillis;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.slf4j.LoggerFactory.getLogger;
import static reactor.test.StepVerifier.withVirtualTime;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.rsocket.RSocket;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

@DisplayName("Remote PDP logging and retry safety")
class RemoteHttpReactivePolicyDecisionPointLogTests {

    private static final String SUBJECT      = "subject";
    private static final String ACTION       = "action";
    private static final String RESOURCE     = "resource";
    private static final String SECRET_VALUE = "TOP_SECRET_CREDENTIAL_12345";
    private static final String AUTH_SECRET  = "my-secret-api-key-67890";

    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private final List<Logger>                loggers     = List.of(
            (Logger) getLogger(RemoteHttpReactivePolicyDecisionPoint.class), (Logger) getLogger(RemotePdpRetry.class),
            (Logger) getLogger(ProtobufRemoteReactivePolicyDecisionPoint.class),
            (Logger) getLogger(DelegatingBlockingPolicyDecisionPoint.class));

    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        logAppender.start();
        loggers.forEach(logger -> logger.addAppender(logAppender));
    }

    @AfterEach
    void tearDown() throws IOException {
        loggers.forEach(logger -> logger.detachAppender(logAppender));
        logAppender.stop();
        server.shutdown();
    }

    @Nested
    @DisplayName("Secret exclusion from logs")
    class SecretExclusion {

        @Timeout(10)
        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "error in secrets = {0}")
        @DisplayName("HTTP encoding errors keep nested subscription values out of logs")
        void whenSubscriptionCannotBeEncodedThenLogsExcludeItsContents(boolean inSecrets) {
            val pdp          = createPdpWithBasicAuth();
            val nested       = nestedError();
            val subscription = new AuthorizationSubscription(inSecrets ? Value.of(SUBJECT) : nested, Value.of(ACTION),
                    Value.of(RESOURCE), Value.UNDEFINED, inSecrets ? nested : Value.EMPTY_OBJECT);
            val result       = pdp.decideOnce(subscription);

            StepVerifier.create(result).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertSafeLogs(Level.ERROR);
        }

        @Test
        @Timeout(10)
        @DisplayName("The blocking adapter keeps terminal errors out of logs")
        void whenBlockingStreamFailsThenLogsExcludeExceptionDetails() throws InterruptedException {
            val pdp = createPdpWithBasicAuth();
            pdp.setMaxRetries(0);
            val blocking     = new DelegatingBlockingPolicyDecisionPoint(pdp);
            val subscription = AuthorizationSubscription.of(error(SECRET_VALUE), ACTION, RESOURCE);
            logAppender.list.clear();

            try (val stream = blocking.decide(subscription)) {
                assertThat(stream.awaitNext()).isEqualTo(AuthorizationDecision.INDETERMINATE);
                assertThat(stream.awaitNext()).isNull();
            }

            assertSafeLogs(Level.WARN);
        }

        @Test
        @Timeout(10)
        @DisplayName("RSocket connection errors keep credential details out of debug logs")
        void whenRSocketConnectFailsThenLogsExcludeExceptionDetails() {
            val failure      = new IllegalStateException(SECRET_VALUE);
            val pdp          = new ProtobufRemoteReactivePolicyDecisionPoint(Mono.error(failure), 1, 2);
            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);
            val result       = pdp.decideOnce(subscription);

            StepVerifier.create(result).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertSafeLogs(Level.DEBUG);
        }

        @Timeout(10)
        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "Secret in API key = {0}")
        @DisplayName("An HTTP failure keeps credentials and subscription data out of logs")
        void whenRequestFailsThenLogsExcludeSecrets(boolean apiKey) {
            val pdp = createPdp(apiKey);
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));
            val subscription = AuthorizationSubscription.of(apiKey ? SUBJECT : SECRET_VALUE, ACTION, RESOURCE);
            val result       = pdp.decideOnce(subscription);

            StepVerifier.create(result).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertSafeLogs(Level.ERROR);
        }

        private void assertSafeLogs(Level level) {
            assertThat(logAppender.list).anyMatch(event -> event.getLevel() == level)
                    .allSatisfy(event -> assertThat(event).returns(null, ILoggingEvent::getThrowableProxy)
                            .satisfies(entry -> assertThat(entry.getFormattedMessage()).doesNotContain(SECRET_VALUE,
                                    AUTH_SECRET)));
        }
    }

    @Nested
    @DisplayName("Error body truncation")
    class ErrorBodyTruncation {

        @Test
        @Timeout(5)
        @DisplayName("Long error response body does not appear in full in log output")
        void whenPdpReturnsErrorThenResponseBodyTruncatedInLog() {
            val pdp      = createPdpWithBasicAuth();
            val longBody = "E".repeat(1000);
            server.enqueue(
                    new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()).setBody(longBody));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val result = pdp.decideOnce(subscription);
            StepVerifier.create(result).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertThat(logAppender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .as("Full error body should not appear in log output").noneMatch(msg -> msg.contains(longBody));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("Disposing during RSocket backoff completes the stream without further attempts or logs")
    void whenDisposedDuringBackoffThenRetriesAndLogsStop() {
        val attempts     = new AtomicInteger();
        val connect      = Mono.<RSocket>error(new IOException()).doOnSubscribe(ignored -> attempts.incrementAndGet());
        val pdp          = new ProtobufRemoteReactivePolicyDecisionPoint(connect, 1, 1);
        val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

        Supplier<Flux<AuthorizationDecision>> decisions = () -> pdp.decide(subscription);
        withVirtualTime(decisions).expectNext(AuthorizationDecision.INDETERMINATE).then(logAppender.list::clear)
                .then(pdp::dispose).thenAwait(ofMillis(10)).then(() -> assertThat(attempts).hasValue(1))
                .expectComplete().verify(ofSeconds(2));

        assertThat(logAppender.list).isEmpty();
    }

    @Timeout(10)
    @MethodSource("invalidStreams")
    @ParameterizedTest(name = "{0} stream")
    @DisplayName("An unencodable subscription fails closed once without reconnecting")
    <T> void whenEncodingFailsThenStreamDoesNotRetry(String name,
            Function<RemoteHttpReactivePolicyDecisionPoint, Flux<T>> decide, T indeterminate) {
        val pdp = createPdpWithBasicAuth();
        pdp.setMaxRetries(2);
        val stream = decide.apply(pdp);
        logAppender.list.clear();

        StepVerifier.create(stream).expectNext(indeterminate)
                .expectErrorSatisfies(error -> assertThat(error).hasRootCauseInstanceOf(IllegalArgumentException.class))
                .verify();

        assertThat(server.getRequestCount()).isZero();
        assertThat(logAppender.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR);
    }

    @Nested
    @DisplayName("Log level escalation")
    class LogLevelEscalation {

        @Test
        @Timeout(30)
        @DisplayName("Repeated stream failures escalate log level from WARN to ERROR")
        void whenRepeatedStreamFailuresThenLogEscalatesWarnToError() {
            val pdp = createPdpWithBasicAuth();
            pdp.setMaxRetries(RETRY_ESCALATION_THRESHOLD + 1);

            for (var i = 0; i <= pdp.getMaxRetries(); i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val decisions = pdp.decide(subscription);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            await().atMost(ofSeconds(5)).untilAsserted(() -> {
                val reconnectLogs = logAppender.list.stream().filter(e -> ERROR_STREAM_RECONNECT.equals(e.getMessage()))
                        .toList();
                assertThat(reconnectLogs).extracting(ILoggingEvent::getLevel).containsSubsequence(Level.WARN,
                        Level.ERROR);
            });
        }

        @Test
        @Timeout(10)
        @DisplayName("a 401 auth error keeps the decision stream alive and is retried, logged loudly each attempt")
        void whenAuthErrorThenRetriedAndStreamStaysAlive() {
            val pdp = createPdpWithBasicAuth();
            pdp.setMaxRetries(3);

            for (var i = 0; i <= pdp.getMaxRetries(); i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.UNAUTHORIZED.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);
            val decisions    = pdp.decide(subscription);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            val authErrorLogs = logAppender.list.stream().filter(e -> e.getLevel() == Level.ERROR)
                    .filter(e -> ERROR_AUTH_FAILED.equals(e.getMessage())).toList();
            assertThat(authErrorLogs).as("a permanent auth error keeps retrying and is logged loudly each attempt")
                    .hasSizeGreaterThan(1);
        }
    }

    private RemoteHttpReactivePolicyDecisionPoint createPdpWithBasicAuth() {
        return createPdp(false);
    }

    private RemoteHttpReactivePolicyDecisionPoint createPdp(boolean useApiKey) {
        val builder = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                .withHttpClient(HttpClient.create()).allowInsecureTransport();
        if (useApiKey) {
            builder.apiKey(AUTH_SECRET);
        } else {
            builder.basicAuth("user", "pass");
        }
        val pdp = builder.build();
        pdp.setFirstBackoffMillis(50);
        pdp.setMaxBackOffMillis(100);
        pdp.setTimeoutMillis(2000);
        return pdp;
    }

    private static ObjectValue nestedError() {
        return ofObject(Map.of("field", error(SECRET_VALUE)));
    }

    private static Stream<Arguments> invalidStreams() {
        val nested       = nestedError();
        val subscription = new AuthorizationSubscription(Value.of(SUBJECT), Value.of(ACTION), Value.of(RESOURCE),
                Value.UNDEFINED, nested);
        val multi        = new MultiAuthorizationSubscription().addSubscription("id", subscription);
        return Stream.of(streamCase("single", pdp -> pdp.decide(subscription), AuthorizationDecision.INDETERMINATE),
                streamCase("identified", pdp -> pdp.decide(multi), IdentifiableAuthorizationDecision.INDETERMINATE),
                streamCase("bundled", pdp -> pdp.decideAll(multi), MultiAuthorizationDecision.indeterminate()));
    }

    private static <T> Arguments streamCase(String name,
            Function<RemoteHttpReactivePolicyDecisionPoint, Flux<T>> decide, T indeterminate) {
        return arguments(name, decide, indeterminate);
    }
}
