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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.rsocket.RSocket;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.awaitility.Awaitility;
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
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class RemoteHttpReactivePolicyDecisionPointLogTests {

    private static final String SUBJECT      = "subject";
    private static final String ACTION       = "action";
    private static final String RESOURCE     = "resource";
    private static final String SECRET_VALUE = "TOP_SECRET_CREDENTIAL_12345";
    private static final String AUTH_SECRET  = "my-secret-api-key-67890";

    private MockWebServer               server;
    private ListAppender<ILoggingEvent> logAppender;
    private final List<Logger>          loggers = List.of(
            (Logger) LoggerFactory.getLogger(RemoteHttpReactivePolicyDecisionPoint.class),
            (Logger) LoggerFactory.getLogger(RemotePdpRetry.class),
            (Logger) LoggerFactory.getLogger(ProtobufRemoteReactivePolicyDecisionPoint.class),
            (Logger) LoggerFactory.getLogger(DelegatingBlockingPolicyDecisionPoint.class));

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        logAppender = new ListAppender<>();
        logAppender.start();
        loggers.forEach(logger -> logger.addAppender(logAppender));
    }

    @AfterEach
    void tearDown() throws IOException {
        loggers.forEach(logger -> logger.detachAppender(logAppender));
        logAppender.stop();
        server.shutdown();
    }

    private RemoteHttpReactivePolicyDecisionPoint createPdpWithBasicAuth(String key, String secret) {
        val p = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                .withHttpClient(HttpClient.create()).basicAuth(key, secret).allowInsecureTransport().build();
        p.setFirstBackoffMillis(50);
        p.setMaxBackOffMillis(100);
        p.setTimeoutMillis(2000);
        return p;
    }

    private RemoteHttpReactivePolicyDecisionPoint createPdpWithApiKey(String apiKey) {
        val p = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                .withHttpClient(HttpClient.create()).apiKey(apiKey).allowInsecureTransport().build();
        p.setFirstBackoffMillis(50);
        p.setMaxBackOffMillis(100);
        p.setTimeoutMillis(2000);
        return p;
    }

    private List<String> allLogMessages() {
        return logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Nested
    @DisplayName("Secret exclusion from logs")
    class SecretExclusion {

        @Timeout(10)
        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "error in secrets = {0}")
        @DisplayName("HTTP encoding errors keep nested subscription values out of logs")
        void whenSubscriptionCannotBeEncodedThenLogsExcludeItsContents(boolean inSecrets) {
            val pdp          = createPdpWithBasicAuth("user", "pass");
            val nested       = Value.ofObject(Map.of("field", Value.error(SECRET_VALUE)));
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
            val pdp = createPdpWithBasicAuth("user", "pass");
            pdp.setMaxRetries(0);
            val blocking     = new DelegatingBlockingPolicyDecisionPoint(pdp);
            val subscription = AuthorizationSubscription.of(Value.error(SECRET_VALUE), ACTION, RESOURCE);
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

        private void assertSafeLogs(Level level) {
            assertThat(logAppender.list).anyMatch(event -> event.getLevel() == level).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(SECRET_VALUE);
                assertThat(event.getThrowableProxy()).isNull();
            });
        }

        @Test
        @Timeout(10)
        @DisplayName("Subscription containing secrets does not appear in log output (REQ-LOG-1/SECRETS-2)")
        void whenSubscriptionHasSecretsThenSecretsNotInLogs() {
            val pdp = createPdpWithBasicAuth("user", "pass");
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));

            val subscription = AuthorizationSubscription.of(SECRET_VALUE, ACTION, RESOURCE);

            StepVerifier.create(pdp.decideOnce(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                    .verifyComplete();

            assertThat(allLogMessages()).noneMatch(msg -> msg.contains(SECRET_VALUE));
        }

        @Test
        @Timeout(5)
        @DisplayName("Auth credentials are not present in log output (REQ-LOG-2/AUTH-3)")
        void whenAuthConfiguredThenCredentialsNotInLogs() {
            val pdp = createPdpWithApiKey(AUTH_SECRET);
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decideOnce(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                    .verifyComplete();

            assertThat(allLogMessages()).noneMatch(msg -> msg.contains(AUTH_SECRET));
        }
    }

    @Nested
    @DisplayName("Error body truncation")
    class ErrorBodyTruncation {

        @Test
        @Timeout(5)
        @DisplayName("Long error response body does not appear in full in log output (REQ-LOG-3)")
        void whenPdpReturnsErrorThenResponseBodyTruncatedInLog() {
            val pdp      = createPdpWithBasicAuth("user", "pass");
            val longBody = "E".repeat(1000);
            server.enqueue(
                    new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()).setBody(longBody));

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decideOnce(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                    .verifyComplete();

            assertThat(allLogMessages()).as("Full error body should not appear in log output")
                    .noneMatch(msg -> msg.contains(longBody));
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

        StepVerifier.withVirtualTime(() -> pdp.decide(subscription)).expectNext(AuthorizationDecision.INDETERMINATE)
                .then(logAppender.list::clear).then(pdp::dispose).thenAwait(Duration.ofMillis(10))
                .then(() -> assertThat(attempts).hasValue(1)).expectComplete().verify(Duration.ofSeconds(2));

        assertThat(logAppender.list).isEmpty();
    }

    private static Stream<Arguments> invalidStreams() {
        val nested       = Value.ofObject(Map.of("field", Value.error(SECRET_VALUE)));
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

    @Timeout(10)
    @MethodSource("invalidStreams")
    @ParameterizedTest(name = "{0} stream")
    @DisplayName("An unencodable subscription fails closed once without reconnecting")
    <T> void whenEncodingFailsThenStreamDoesNotRetry(String name,
            Function<RemoteHttpReactivePolicyDecisionPoint, Flux<T>> decide, T indeterminate) {
        val pdp = createPdpWithBasicAuth("user", "pass");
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
        @DisplayName("Repeated stream failures escalate log level from WARN to ERROR (REQ-STREAM-4)")
        void whenRepeatedStreamFailuresThenLogEscalatesWarnToError() {
            val pdp = createPdpWithBasicAuth("user", "pass");
            pdp.setMaxRetries(6);

            for (var i = 0; i < 7; i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            StepVerifier.create(pdp.decide(subscription)).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                val reconnectLogs = logAppender.list.stream()
                        .filter(e -> e.getFormattedMessage().contains("reconnecting")).toList();
                val warnCount     = reconnectLogs.stream().filter(e -> e.getLevel() == Level.WARN).count();
                val errorCount    = reconnectLogs.stream().filter(e -> e.getLevel() == Level.ERROR).count();
                assertThat(warnCount).as("First retries should be WARN").isGreaterThan(0);
                assertThat(errorCount).as("Later retries should escalate to ERROR").isGreaterThan(0);
            });
        }

        @Test
        @Timeout(10)
        @DisplayName("a 401 auth error keeps the decision stream alive and is retried, logged loudly each attempt")
        void whenAuthErrorThenRetriedAndStreamStaysAlive() {
            val pdp = createPdpWithBasicAuth("user", "pass");
            pdp.setMaxRetries(3);

            for (var i = 0; i < 4; i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.UNAUTHORIZED.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);
            // The stream ends only because the explicit maxRetries bound is reached, not
            // because a
            // permanent auth error is treated as terminal. In production maxRetries is
            // unbounded.
            StepVerifier.create(pdp.decide(subscription)).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            val authErrorLogs = logAppender.list.stream().filter(e -> e.getLevel() == Level.ERROR)
                    .filter(e -> e.getFormattedMessage().contains("PDP authentication failed")).toList();
            assertThat(authErrorLogs).as("a permanent auth error keeps retrying and is logged loudly each attempt")
                    .hasSizeGreaterThan(1);
        }
    }

}
