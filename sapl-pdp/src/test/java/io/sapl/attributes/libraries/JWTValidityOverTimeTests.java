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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.Poll;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.TimeScheduler;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.attributes.libraries.JWTPolicyInformationPoint.ValidityState;
import io.sapl.attributes.libraries.util.Base64DataUtil;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.http.HttpClient;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.NOW;
import static io.sapl.attributes.libraries.JWTPolicyInformationPointTests.ctx;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256TokenOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The validity of an authentic token over time, as RFC 7519 defines it: a
 * token must not be accepted before {@code nbf} and must not be accepted on or
 * after {@code exp}. A NumericDate may have a fraction of a second, and it is
 * the number it is, however large. The clock skew moves both claims in favor
 * of the token.
 */
@ExtendWith(MockitoExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("JWT validity over time")
class JWTValidityOverTimeTests {

    private static final KeyPair SIGNER       = Base64DataUtil.generateECKeyPair();
    private static final String  HEADER       = """
            {"alg":"ES256","kid":"key-1"}""";
    private static final long    N            = NOW.getEpochSecond();
    private static final String  LARGEST_LONG = "9223372036854775807";
    private static final String  NO_SETTINGS  = "";

    private record Change(Instant when, ValidityState state) {}

    @Mock
    private HttpClient keyServer;

    private MutableClock      clock;
    private TestTimeScheduler scheduler;

    private Stream<Value> opened(String claims, String settings, Instant openedAt) {
        scheduler = new TestTimeScheduler(openedAt);
        return opened(claims, settings, openedAt, scheduler);
    }

    // The settings are members of the configuration, each followed by a comma.
    private Stream<Value> opened(String claims, String settings, Instant openedAt, TimeScheduler changes) {
        clock = new MutableClock(openedAt);
        val pip       = new JWTPolicyInformationPoint(new JWTKeyProvider(keyServer, clock), clock, changes);
        val key       = Base64.getEncoder().encodeToString(SIGNER.getPublic().getEncoded());
        val variables = Map.of("jwt", json("""
                {%s"whitelist":{"key-1":"%s"}}""".formatted(settings, key)));
        val token     = es256TokenOf(HEADER, claims, SIGNER.getPrivate());
        return pip.token(ctx(variables, Map.of("jwt", Value.of(token))));
    }

    private void timeIs(Instant time) {
        clock.setInstant(time);
        scheduler.advanceTo(time);
    }

    private static void assertTells(Stream<Value> stream, ValidityState state) {
        StreamAssertions.assertThat(stream)
                .awaitsNext(value -> assertThat(value).isInstanceOfSatisfying(ObjectValue.class,
                        told -> assertThat(told).containsEntry("validity", Value.of(state.name()))));
    }

    private static String claims(String template, Object... arguments) {
        return template.formatted(arguments);
    }

    static List<Arguments> tokensAtTheTimeTheyAreOpened() {
        val halfASecondLater = NOW.plusMillis(500);
        val beforeThat       = NOW.plusMillis(200);
        return List.of(
                arguments("exp is one nanosecond ahead", claims("{\"exp\":%d}", N), NO_SETTINGS, NOW.minusNanos(1),
                        ValidityState.VALID),
                arguments("exp with a fraction that is not reached", claims("{\"exp\":%d.5}", N), NO_SETTINGS,
                        beforeThat, ValidityState.VALID),
                arguments("exp with a fraction that is reached", claims("{\"exp\":%d.5}", N), NO_SETTINGS,
                        halfASecondLater, ValidityState.EXPIRED),
                arguments("nbf with a fraction that is not reached", claims("{\"nbf\":%d.5}", N), NO_SETTINGS,
                        beforeThat, ValidityState.IMMATURE),
                arguments("nbf with a fraction that is reached", claims("{\"nbf\":%d.5}", N), NO_SETTINGS,
                        halfASecondLater, ValidityState.VALID),
                arguments("nbf finer than a nanosecond that is not reached", claims("{\"nbf\":%d.0000000001}", N),
                        NO_SETTINGS, NOW, ValidityState.IMMATURE),
                arguments("nbf after exp by a fraction of a second",
                        claims("{\"nbf\":%d.5,\"exp\":%d.2}", N + 10, N + 10), NO_SETTINGS, NOW,
                        ValidityState.NEVER_VALID),
                arguments("exp is 1E16", "{\"exp\":1E16}", NO_SETTINGS, NOW, ValidityState.VALID),
                arguments("exp is the largest long", claims("{\"exp\":%s}", LARGEST_LONG), NO_SETTINGS, NOW,
                        ValidityState.VALID),
                arguments("exp is 1E33", "{\"exp\":1E33}", NO_SETTINGS, NOW, ValidityState.VALID),
                arguments("exp passed by one nanosecond less than the clock skew", claims("{\"exp\":%d}", N - 60),
                        "\"clockSkewSeconds\":60,", NOW.minusNanos(1), ValidityState.VALID),
                arguments("nbf ahead by exactly the clock skew", claims("{\"nbf\":%d}", N + 60),
                        "\"clockSkewSeconds\":60,", NOW, ValidityState.VALID),
                arguments("nbf ahead by one nanosecond more than the clock skew", claims("{\"nbf\":%d}", N + 60),
                        "\"clockSkewSeconds\":60,", NOW.minusNanos(1), ValidityState.IMMATURE),
                arguments("exp passed with the largest long as clock skew", claims("{\"exp\":%d}", N - 10),
                        claims("\"clockSkewSeconds\":%s,", LARGEST_LONG), NOW, ValidityState.VALID),
                arguments("nbf ahead with the largest long as clock skew", claims("{\"nbf\":%d}", N + 10),
                        claims("\"clockSkewSeconds\":%s,", LARGEST_LONG), NOW, ValidityState.VALID),
                arguments("lifetime of exactly the maximum", claims("{\"iat\":%d,\"exp\":%d}", N, N + 10),
                        "\"maxTokenLifetimeSeconds\":10,", NOW, ValidityState.VALID),
                arguments("lifetime longer than the maximum by a fraction of a second",
                        claims("{\"iat\":%d,\"exp\":%d.5}", N, N + 10), "\"maxTokenLifetimeSeconds\":10,", NOW,
                        ValidityState.NEVER_VALID),
                arguments("lifetime with the largest long as maximum", claims("{\"exp\":%d}", N + 10),
                        claims("\"maxTokenLifetimeSeconds\":%s,", LARGEST_LONG), NOW, ValidityState.VALID));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensAtTheTimeTheyAreOpened")
    @DisplayName("when the attribute is opened then the token is what its claims say of that instant")
    void whenAttributeIsOpenedThenTokenIsWhatItsClaimsSayOfThatInstant(String description, String claims,
            String settings, Instant openedAt, ValidityState expected) {
        try (val stream = opened(claims, settings, openedAt)) {
            assertTells(stream, expected);
        }
    }

    static List<Arguments> tokensAtTheInstantTheyExpire() {
        return List.of(arguments("exp is now", claims("{\"exp\":%d}", N), NO_SETTINGS),
                arguments("exp and nbf are now", claims("{\"nbf\":%d,\"exp\":%d}", N, N), NO_SETTINGS),
                arguments("exp passed by exactly the clock skew", claims("{\"exp\":%d}", N - 60),
                        "\"clockSkewSeconds\":60,"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensAtTheInstantTheyExpire")
    @DisplayName("when the attribute is opened at the instant of exp then the token is expired without any scheduled change")
    void whenAttributeIsOpenedAtInstantOfExpThenTokenIsExpiredWithoutScheduledChange(String description, String claims,
            String settings) {
        final TimeScheduler runsNothing = (when, task) -> () -> {};
        try (val stream = opened(claims, settings, NOW, runsNothing)) {
            assertTells(stream, ValidityState.EXPIRED);
            StreamAssertions.assertThat(stream).awaitsCompletion();
        }
    }

    static List<Arguments> tokensThatChange() {
        return List.of(
                arguments("exp of a whole second", claims("{\"exp\":%d}", N + 5), NO_SETTINGS, ValidityState.VALID,
                        List.of(new Change(NOW.plusSeconds(5), ValidityState.EXPIRED))),
                arguments("exp with a fraction", claims("{\"exp\":%d.5}", N), NO_SETTINGS, ValidityState.VALID,
                        List.of(new Change(NOW.plusMillis(500), ValidityState.EXPIRED))),
                arguments("nbf with a fraction", claims("{\"nbf\":%d.5}", N), NO_SETTINGS, ValidityState.IMMATURE,
                        List.of(new Change(NOW.plusMillis(500), ValidityState.VALID))),
                arguments("nbf finer than a nanosecond", claims("{\"nbf\":%d.0000000001}", N), NO_SETTINGS,
                        ValidityState.IMMATURE, List.of(new Change(NOW.plusNanos(1), ValidityState.VALID))),
                arguments("nbf and exp with fractions", claims("{\"nbf\":%d.25,\"exp\":%d.75}", N + 2, N + 4),
                        NO_SETTINGS, ValidityState.IMMATURE,
                        List.of(new Change(NOW.plusMillis(2250), ValidityState.VALID),
                                new Change(NOW.plusMillis(4750), ValidityState.EXPIRED))),
                arguments("nbf that is exp", claims("{\"nbf\":%d,\"exp\":%d}", N + 2, N + 2), NO_SETTINGS,
                        ValidityState.IMMATURE, List.of(new Change(NOW.plusSeconds(2), ValidityState.EXPIRED))),
                arguments("nbf and exp with a clock skew", claims("{\"nbf\":%d,\"exp\":%d}", N + 70, N + 100),
                        "\"clockSkewSeconds\":60,", ValidityState.IMMATURE,
                        List.of(new Change(NOW.plusSeconds(10), ValidityState.VALID),
                                new Change(NOW.plusSeconds(160), ValidityState.EXPIRED))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensThatChange")
    @DisplayName("when the clock reaches the instant of a claim then the token changes, and not one nanosecond earlier")
    void whenClockReachesInstantOfClaimThenTokenChanges(String description, String claims, String settings,
            ValidityState first, List<Change> changes) {
        try (val stream = opened(claims, settings, NOW)) {
            assertTells(stream, first);
            var pending = changes.size();
            for (val change : changes) {
                timeIs(change.when().minusNanos(1));
                assertThat(scheduler.pendingCount()).isEqualTo(pending);
                timeIs(change.when());
                assertTells(stream, change.state());
                pending--;
            }
            StreamAssertions.assertThat(stream).awaitsCompletion();
        }
    }

    @ParameterizedTest(name = "nbf {0}")
    @ValueSource(strings = { "1E16", LARGEST_LONG, "1E33" })
    @DisplayName("when no clock reaches nbf then the token stays immature and the attribute waits")
    void whenNoClockReachesNbfThenTokenStaysImmatureAndAttributeWaits(String notBefore) {
        try (val stream = opened(claims("{\"nbf\":%s}", notBefore), NO_SETTINGS, NOW)) {
            assertTells(stream, ValidityState.IMMATURE);
            assertThat(scheduler.pendingCount()).isZero();
            await().during(Duration.ofMillis(200)).atMost(Duration.ofSeconds(5))
                    .until(() -> stream.tryNext() instanceof Poll.Empty);
        }
    }

    @ParameterizedTest(name = "exp {0}")
    @ValueSource(strings = { "1E16", LARGEST_LONG, "1E33" })
    @DisplayName("when no clock reaches exp then the token is valid for good")
    void whenNoClockReachesExpThenTokenIsValidForGood(String expiresAt) {
        try (val stream = opened(claims("{\"exp\":%s}", expiresAt), NO_SETTINGS, NOW)) {
            assertTells(stream, ValidityState.VALID);
            assertThat(scheduler.pendingCount()).isZero();
            StreamAssertions.assertThat(stream).awaitsCompletion();
        }
    }

}
