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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.val;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

@Isolated
@DisplayName("HTTP decision diagnostics")
class RemoteHttpReactivePolicyDecisionPointLogTests {

    private static final String SUBJECT      = "subject";
    private static final String ACTION       = "action";
    private static final String RESOURCE     = "resource";
    private static final String SECRET_VALUE = "TOP_SECRET_CREDENTIAL_12345";
    private static final String AUTH_SECRET  = "my-secret-api-key-67890";

    private MockWebServer                         server;
    private ListAppender<ILoggingEvent>           logAppender;
    private Logger                                pdpLogger;
    private Logger                                retryLogger;
    private Level                                 previousPdpLevel;
    private Level                                 previousRetryLevel;
    private RemoteHttpReactivePolicyDecisionPoint client;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        logAppender = new ListAppender<>();
        logAppender.start();
        pdpLogger        = (Logger) LoggerFactory.getLogger(RemoteHttpReactivePolicyDecisionPoint.class);
        previousPdpLevel = pdpLogger.getLevel();
        pdpLogger.addAppender(logAppender);
        pdpLogger.setLevel(Level.WARN);
        retryLogger        = (Logger) LoggerFactory.getLogger(RemotePdpRetry.class);
        previousRetryLevel = retryLogger.getLevel();
        retryLogger.addAppender(logAppender);
        retryLogger.setLevel(Level.WARN);
    }

    @AfterEach
    void tearDown() throws IOException {
        if (client != null) {
            client.close();
        }
        pdpLogger.detachAppender(logAppender);
        pdpLogger.setLevel(previousPdpLevel);
        retryLogger.detachAppender(logAppender);
        retryLogger.setLevel(previousRetryLevel);
        logAppender.stop();
        server.shutdown();
    }

    private RemoteHttpReactivePolicyDecisionPoint createClient(boolean useApiKey) {
        val builder = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                .withHttpClient(HttpClient.create()).allowInsecureTransport();
        if (useApiKey) {
            builder.apiKey(AUTH_SECRET);
        } else {
            builder.basicAuth("user", "pass");
        }
        client = builder.build();
        client.setFirstBackoffMillis(50);
        client.setMaxBackOffMillis(100);
        client.setTimeoutMillis(2000);
        return client;
    }

    private List<String> allLogMessages() {
        return logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Nested
    @DisplayName("Secret exclusion from logs")
    class SecretExclusion {

        @Test
        @Timeout(10)
        @DisplayName("An invalid secret cannot disclose its error text through request logs")
        void whenSecretCannotBeEncodedThenErrorLogOmitsItsContents() {
            client = RemotePolicyDecisionPoint.builder().http().baseUrl(server.url("/").toString())
                    .withHttpClient(HttpClient.create()).allowInsecureTransport().usePlaintextSubscriptionSecrets()
                    .build();
            val secrets = ObjectValue.builder().put("key", Value.error(SECRET_VALUE)).build();
            val request = new AuthorizationSubscription(Value.of(SUBJECT), Value.of(ACTION), Value.of(RESOURCE),
                    Value.UNDEFINED, secrets);

            val decision = client.decideOnce(request);
            StepVerifier.create(decision).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertThat(logAppender.list).filteredOn(event -> event.getLevel() == Level.ERROR).singleElement().satisfies(
                    event -> assertThat(event.getFormattedMessage()).doesNotContain(SECRET_VALUE),
                    event -> assertThat(event.getThrowableProxy()).isNull());
        }

        private static Stream<Arguments> sensitiveInputs() {
            return Stream.of(arguments("subscription", false, SECRET_VALUE, "", SECRET_VALUE),
                    arguments("API key", true, SUBJECT, "", AUTH_SECRET),
                    arguments("response body", false, SUBJECT, "E".repeat(1000), "E".repeat(1000)));
        }

        @Timeout(10)
        @MethodSource("sensitiveInputs")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Request failures keep credentials, subscription data and response bodies out of logs")
        void whenRequestFailsThenLogsOmitSensitiveText(String source, boolean useApiKey, String subject, String body,
                String sensitiveText) {
            val pdp = createClient(useApiKey);
            server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()).setBody(body));
            val subscription = AuthorizationSubscription.of(subject, ACTION, RESOURCE);
            val decision     = pdp.decideOnce(subscription);

            StepVerifier.create(decision).expectNext(AuthorizationDecision.INDETERMINATE).verifyComplete();

            assertThat(allLogMessages()).isNotEmpty().noneMatch(message -> message.contains(sensitiveText));
        }
    }

    @Nested
    @DisplayName("Log level escalation")
    class LogLevelEscalation {

        @Test
        @Timeout(30)
        @DisplayName("Repeated stream failures escalate log level from WARN to ERROR")
        void whenRepeatedStreamFailuresThenLogEscalatesWarnToError() {
            val pdp = createClient(false);
            pdp.setMaxRetries(6);

            for (var i = 0; i < 7; i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.INTERNAL_SERVER_ERROR.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);

            val decisions = pdp.decide(subscription);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                val reconnectLogs = logAppender.list.stream()
                        .filter(e -> e.getFormattedMessage().contains("reconnecting")).toList();
                assertThat(reconnectLogs).extracting(ILoggingEvent::getLevel).contains(Level.WARN, Level.ERROR);
            });
        }

        @Test
        @Timeout(10)
        @DisplayName("a 401 auth error keeps the decision stream alive and is retried, logged loudly each attempt")
        void whenAuthErrorThenRetriedAndStreamStaysAlive() {
            val pdp = createClient(false);
            pdp.setMaxRetries(3);

            for (var i = 0; i < 4; i++) {
                server.enqueue(new MockResponse().setResponseCode(HttpStatus.UNAUTHORIZED.value()));
            }

            val subscription = AuthorizationSubscription.of(SUBJECT, ACTION, RESOURCE);
            // The explicit retry limit ends a stream that would otherwise keep retrying.
            val decisions = pdp.decide(subscription);
            StepVerifier.create(decisions).expectNext(AuthorizationDecision.INDETERMINATE).verifyError();

            val authErrorLogs = logAppender.list.stream().filter(e -> e.getLevel() == Level.ERROR)
                    .filter(e -> e.getFormattedMessage().contains("PDP authentication failed")).toList();
            assertThat(authErrorLogs).as("a permanent auth error keeps retrying and is logged loudly each attempt")
                    .hasSizeGreaterThan(1);
        }
    }

}
