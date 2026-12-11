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
package io.sapl.extensions.mqtt;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.extensions.mqtt.FakeMqttBroker.Connect;
import io.sapl.extensions.mqtt.FakeMqttBroker.Disconnect;
import io.sapl.extensions.mqtt.FakeMqttBroker.Subscribe;
import io.sapl.extensions.mqtt.FakeMqttBroker.Unsubscribe;
import lombok.val;
import org.assertj.core.api.ThrowingConsumer;
import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.sapl.extensions.mqtt.ConnectionSettings.LARGEST_PACKET_BYTES;
import static io.sapl.extensions.mqtt.ConnectionSettings.PUBLISH_OVERHEAD_BYTES;
import static io.sapl.extensions.mqtt.MqttTestUtility.tlsMaterial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

@Timeout(value = 90, unit = TimeUnit.SECONDS)
@DisplayName("Connections of the MQTT policy information point")
class SaplMqttClientConnectionTests {

    private static final Duration PATIENCE = Duration.ofSeconds(12);
    private static final Instant  NOON     = Instant.parse("2026-06-01T12:00:00Z");

    private final MutableClock      clock     = new MutableClock(NOON);
    private final TestTimeScheduler scheduler = new TestTimeScheduler(NOON);
    private final SaplMqttClient    client    = new SaplMqttClient(clock, scheduler);
    private final FakeMqttBroker    broker    = new FakeMqttBroker();

    @AfterEach
    void closeClientAndBroker() {
        client.close();
        broker.close();
    }

    private static AttributeAccessContext settings(FakeMqttBroker target, Map<String, Value> furtherSettings,
            ObjectValue pdpSecrets) {
        val config = ObjectValue.builder().put("host", Value.of(target.host())).put("port", Value.of(target.port()))
                .put("defaultResponseTimeoutMillis", Value.of(0))
                .put("servers", ObjectValue.builder().put("name", Value.of("shared")).build()).putAll(furtherSettings)
                .build();
        return new AttributeAccessContext(ObjectValue.builder().put("mqtt", config).build(), pdpSecrets,
                Value.EMPTY_OBJECT);
    }

    private AttributeAccessContext settings(String setting, Value value) {
        return settings(broker, Map.of(setting, value), Value.EMPTY_OBJECT);
    }

    private AttributeAccessContext settings() {
        return settings(broker, Map.of(), Value.EMPTY_OBJECT);
    }

    private Stream<Value> messages(String topic, AttributeAccessContext ctx) {
        return client.buildSaplMqttMessageStream(Value.of(topic), ctx, Value.of(0));
    }

    private Stream<Value> subscribed(String topic, AttributeAccessContext ctx) {
        val stream = messages(topic, ctx);
        eventually(() -> assertThat(broker.subscriptions()).contains(topic));
        return stream;
    }

    private void advance(Duration amount) {
        clock.advance(amount);
        scheduler.advanceTo(clock.instant());
    }

    private static void eventually(ThrowingRunnable assertion) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(10)).untilAsserted(assertion);
    }

    private static StreamAssertions<Value> assertThatStream(Stream<Value> stream) {
        return StreamAssertions.assertThat(stream).withinTimeout(PATIENCE);
    }

    private static ThrowingConsumer<List<? extends Unsubscribe>> onlyFilter(String filter) {
        return unsubscribes -> assertThat(unsubscribes).extracting(Unsubscribe::filter).containsExactly(filter);
    }

    private static ObjectValue secretsOfTheBroker(ObjectValue secrets) {
        return ObjectValue.builder().put("mqtt", ObjectValue.builder().put("shared", secrets).build()).build();
    }

    private static ObjectValue credentials(String username, String password) {
        return secretsOfTheBroker(
                ObjectValue.builder().put("username", Value.of(username)).put("password", Value.of(password)).build());
    }

    private static ObjectValue trusting(Value trustedCertificates) {
        return secretsOfTheBroker(ObjectValue.builder().put("trustedCertificates", trustedCertificates).build());
    }

    private AttributeAccessContext withoutEncryption(ObjectValue pdpSecrets) {
        return settings(broker, Map.of("allowInsecureTransport", Value.TRUE), pdpSecrets);
    }

    private AttributeAccessContext encrypted(ObjectValue pdpSecrets) {
        return settings(broker, Map.of("tls", Value.TRUE), pdpSecrets);
    }

    @Nested
    @DisplayName("names of settings")
    class Names {

        @Test
        @DisplayName("a configuration that names its settings only brokerConfig, defaultBrokerConfigName, brokerAddress, brokerPort, defaultResponseTimeout and maxPayloadSize is read as one that names no setting")
        void whenAConfigurationNamesItsSettingsOnlyByNamesThatAreNotReadThenItIsReadAsOneThatNamesNone() {
            val host          = Value.of(broker.host());
            val port          = Value.of(broker.port());
            val server        = ObjectValue.builder().put("name", Value.of("named")).put("brokerAddress", host)
                    .put("brokerPort", port).build();
            val configuration = ObjectValue.builder().put("brokerConfig", Value.ofArray(server))
                    .put("defaultBrokerConfigName", Value.of("named")).put("brokerAddress", host)
                    .put("brokerPort", port).put("defaultResponseTimeout", Value.of(0))
                    .put("maxPayloadSize", Value.of(1024)).build();
            try (val namingNoSetting = messages("tests/a", context(Value.EMPTY_OBJECT));
                    val stream = messages("tests/a", context(configuration))) {
                assertThat(stream.tryNext()).isInstanceOf(Poll.Value.class).isEqualTo(namingNoSetting.tryNext());
                assertThat(client.cache()).isEmpty();
                assertThat(broker.connections()).isZero();
            }
        }

        private static AttributeAccessContext context(ObjectValue configuration) {
            return new AttributeAccessContext(ObjectValue.builder().put("mqtt", configuration).build(),
                    Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        }
    }

    @Nested
    @DisplayName("client identifier")
    class ClientIdentifier {

        private static final String RANDOM_PART = "-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

        static List<Arguments> settingsAndPrefixes() {
            return List.of(
                    arguments("the configured clientId", Map.of("clientId", Value.of("configured")), "configured"),
                    arguments("mqtt_pip without a configured clientId", Map.of(), "mqtt_pip"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("settingsAndPrefixes")
        @DisplayName("the client identifier of a connection is a prefix and a random part")
        void whenThePdpConnectsThenItsClientIdentifierIsAPrefixAndARandomPart(String description,
                Map<String, Value> furtherSettings, String prefix) {
            try (val stream = messages("tests/a", settings(broker, furtherSettings, Value.EMPTY_OBJECT))) {
                eventually(() -> assertThat(broker.received(Connect.class)).extracting(Connect::clientId)
                        .singleElement().asString().matches(prefix + RANDOM_PART));
            }
        }

        @Test
        @DisplayName("two PDPs with the same configured clientId connect to one MQTT broker with different client identifiers")
        void whenTwoPdpsHaveTheSameConfiguredClientIdThenTheirClientIdentifiersDiffer() {
            val configuration = settings("clientId", Value.of("configured"));
            try (val otherPdp = new SaplMqttClient(clock, scheduler);
                    val first = messages("tests/a", configuration);
                    val second = otherPdp.buildSaplMqttMessageStream(Value.of("tests/a"), configuration, Value.of(0))) {
                eventually(() -> assertThat(broker.received(Connect.class)).extracting(Connect::clientId).hasSize(2)
                        .doesNotHaveDuplicates().allMatch(identifier -> identifier.startsWith("configured-")));
            }
        }

        @Test
        @DisplayName("streams of one PDP with the same configured clientId share one connection")
        void whenStreamsOfOnePdpHaveTheSameConfiguredClientIdThenTheyShareOneConnection() {
            val configuration = settings("clientId", Value.of("configured"));
            try (val first = subscribed("tests/a", configuration); val second = subscribed("tests/b", configuration)) {
                assertThat(broker.received(Connect.class)).hasSize(1);
            }
        }
    }

    @Nested
    @DisplayName("sharing")
    class Sharing {

        @Test
        @DisplayName("streams with equal settings share one connection and each subscribes and gets its messages")
        void whenStreamsHaveEqualSettingsThenTheyShareOneConnectionAndEachSubscribes() {
            try (val first = subscribed("tests/a", settings()); val second = subscribed("tests/b", settings())) {
                broker.publish("tests/a", "for-a");
                broker.publish("tests/b", "for-b");

                assertThatStream(first).awaitsNext(Value.of("for-a"));
                assertThatStream(second).awaitsNext(Value.of("for-b"));
                assertThat(broker).satisfies(
                        b -> assertThat(b.connections()).isEqualTo(1), b -> assertThat(b.received(Subscribe.class))
                                .extracting(Subscribe::filter).containsExactly("tests/a", "tests/b"),
                        b -> assertThat(client.cache()).hasSize(1));
            }
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "#", "+/x", "+/#", "$share/group/#" })
        @DisplayName("a message on a topic that begins with $ reaches the stream of $SYS/# and not the stream on the same connection whose topic filter begins with a wildcard")
        void whenATopicBeginsWithADollarSignThenAStreamWhoseTopicFilterBeginsWithAWildcardDoesNotGetItsMessage(
                String beginningWithAWildcard) {
            try (val wide = subscribed(beginningWithAWildcard, settings());
                    val system = subscribed("$SYS/#", settings())) {
                broker.publish("$SYS/x", "first-of-the-system");
                assertThatStream(system).awaitsNext(Value.of("first-of-the-system"));
                broker.publish("$SYS/x", "second-of-the-system");
                assertThatStream(system).awaitsNext(Value.of("second-of-the-system"));

                assertThat(wide.tryNext()).isInstanceOf(Poll.Empty.class);
                broker.publish("tests/x", "of-the-tests");
                assertThatStream(wide).awaitsNext(Value.of("of-the-tests"));
                assertThat(broker.connections()).isEqualTo(1);
            }
        }

        static List<Arguments> settingsOfThePipLevelThatDiffer() {
            return List.of(arguments("clientId", Value.of("first-client"), Value.of("second-client")),
                    arguments("tls", Value.FALSE, Value.TRUE),
                    arguments("allowInsecureTransport", Value.FALSE, Value.TRUE),
                    arguments("maxPayloadBytes", Value.of(1024), Value.of(2048)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("settingsOfThePipLevelThatDiffer")
        @DisplayName("two configurations with the same broker object that differ in a setting of the PIP level have a connection each")
        void whenConfigurationsDifferInASettingOfThePipLevelThenEachHasItsOwnConnection(String setting, Value first,
                Value second) {
            try (val firstStream = subscribed("tests/a", settings(setting, first));
                    val secondStream = messages("tests/b", settings(setting, second))) {
                eventually(() -> assertThat(broker.connections()).isGreaterThanOrEqualTo(2));
            }
        }

        @Test
        @DisplayName("two configurations with the same broker object that name another MQTT broker on the PIP level each read from their own")
        void whenConfigurationsNameOtherMqttBrokersOnThePipLevelThenAStreamReadsFromItsOwn() {
            try (val otherBroker = new FakeMqttBroker();
                    val first = subscribed("tests/a", settings());
                    val second = messages("tests/a", settings(otherBroker, Map.of(), Value.EMPTY_OBJECT))) {
                eventually(() -> assertThat(otherBroker.subscriptions()).contains("tests/a"));
                otherBroker.publish("tests/a", "from-the-other");
                broker.publish("tests/a", "from-the-first");

                assertThatStream(second).awaitsNext(Value.of("from-the-other"));
                assertThatStream(first).awaitsNext(Value.of("from-the-first"));
            }
        }

        @Test
        @DisplayName("streams of one MQTT broker with other credentials have a connection each")
        void whenStreamsOfOneBrokerHaveOtherCredentialsThenEachHasItsOwnConnection() {
            try (val first = messages("tests/a", withoutEncryption(credentials("alice", "pw-alice")));
                    val second = messages("tests/a", withoutEncryption(credentials("bob", "pw-bob")))) {
                eventually(() -> assertThat(broker.received(Connect.class))
                        .extracting(Connect::username, Connect::password)
                        .containsExactlyInAnyOrder(tuple("alice", "pw-alice"), tuple("bob", "pw-bob")));
            }
        }
    }

    @Nested
    @DisplayName("release")
    class Release {

        @Test
        @DisplayName("a topic filter is unsubscribed once, when the last stream that holds it ends")
        void whenTheLastStreamOfATopicFilterEndsThenTheFilterIsUnsubscribedOnce() {
            try (val keeper = subscribed("tests/keeper", settings())) {
                val first  = subscribed("tests/held-twice", settings());
                val second = messages("tests/held-twice", settings());
                eventually(() -> assertThat(broker.received(Subscribe.class)).hasSize(3));

                first.close();
                first.close();
                try (val afterTheFirst = subscribed("tests/after-the-first", settings())) {
                    assertThat(broker.received(Unsubscribe.class)).isEmpty();
                }
                second.close();

                try (val afterTheSecond = subscribed("tests/after-the-second", settings())) {
                    assertThat(broker.received(Unsubscribe.class)).extracting(Unsubscribe::filter)
                            .containsExactly("tests/after-the-first", "tests/held-twice");
                }
            }
        }

        @Test
        @DisplayName("a topic named twice in one invocation is unsubscribed when its stream ends")
        void whenATopicIsNamedTwiceInOneInvocationThenItsFilterIsUnsubscribedWhenTheStreamEnds() {
            try (val keeper = subscribed("tests/keeper", settings())) {
                val twice = client.buildSaplMqttMessageStream(
                        Value.ofArray(Value.of("tests/twice"), Value.of("tests/twice")), settings(), Value.of(0));
                eventually(() -> assertThat(broker.received(Subscribe.class)).extracting(Subscribe::filter)
                        .containsExactly("tests/keeper", "tests/twice", "tests/twice"));

                twice.close();

                eventually(() -> assertThat(broker.received(Unsubscribe.class)).satisfies(onlyFilter("tests/twice")));
            }
        }

        @Test
        @DisplayName("when the last stream of a connection ends the PDP disconnects, and a later stream connects anew")
        void whenTheLastStreamOfAConnectionEndsThenThePdpDisconnectsAndALaterStreamConnectsAnew() {
            subscribed("tests/a", settings()).close();

            eventually(() -> assertThat(broker.received(Disconnect.class)).containsExactly(new Disconnect(1)));
            assertThat(client).satisfies(c -> assertThat(c.cache()).isEmpty(),
                    c -> assertThat(scheduler.pendingCount()).isZero());

            try (val later = subscribed("tests/a", settings())) {
                broker.publish("tests/a", "for-the-later");

                assertThatStream(later).awaitsNext(Value.of("for-the-later"));
                assertThat(broker.connections()).isEqualTo(2);
            }
        }

        @Test
        @DisplayName("an unsubscription the MQTT broker does not acknowledge in time does not hold the connection")
        void whenAnUnsubscriptionIsNotAcknowledgedInTimeThenThePdpDisconnectsAllTheSame() {
            broker.leaveUnsubscriptionsUnanswered();
            subscribed("tests/a", settings()).close();
            eventually(() -> assertThat(broker.received(Unsubscribe.class)).satisfies(onlyFilter("tests/a")));

            advance(SharedConnection.REQUEST_TIMEOUT);

            eventually(() -> assertThat(broker.received(Disconnect.class)).containsExactly(new Disconnect(1)));
            assertThat(client).satisfies(c -> assertThat(c.cache()).isEmpty(),
                    c -> assertThat(scheduler.pendingCount()).isZero());
        }

        @Test
        @DisplayName("closing the client of the policy information point disconnects its connections")
        void whenTheClientIsClosedThenItsConnectionsAreDisconnected() {
            try (val stream = subscribed("tests/a", settings())) {
                client.close();

                eventually(() -> assertThat(broker.received(Disconnect.class)).containsExactly(new Disconnect(1)));
                assertThat(client).satisfies(c -> assertThat(c.cache()).isEmpty(),
                        c -> assertThat(scheduler.pendingCount()).isZero());
            }
        }

        @Test
        @DisplayName("a stream that ends while the PDP connects does not take the connection from a stream that joined")
        void whenTheFirstStreamEndsWhileThePdpConnectsThenAStreamThatJoinedKeepsTheConnection() {
            broker.holdConnects();
            val first = messages("tests/first", settings());
            eventually(() -> assertThat(broker.received(Connect.class)).hasSize(1));
            try (val joined = messages("tests/joined", settings())) {
                assertThat(client.cache()).hasSize(1);

                first.close();
                broker.releaseConnects();

                eventually(() -> assertThat(broker.subscriptions()).contains("tests/joined"));
                broker.publish("tests/joined", "for-the-joined");
                assertThatStream(joined).awaitsNext(Value.of("for-the-joined"));
                assertThat(broker).satisfies(b -> assertThat(b.received(Disconnect.class)).isEmpty(),
                        b -> assertThat(b.connections()).isEqualTo(1));
            }
        }

        @Test
        @DisplayName("a connection whose only stream ends while the PDP connects is given back once it is accepted")
        void whenTheOnlyStreamEndsWhileThePdpConnectsThenTheConnectionIsGivenBack() {
            broker.holdConnects();
            val only = messages("tests/only", settings());
            eventually(() -> assertThat(broker.received(Connect.class)).hasSize(1));

            only.close();
            broker.releaseConnects();

            eventually(() -> assertThat(broker.received(Disconnect.class)).containsExactly(new Disconnect(1)));
            assertThat(client.cache()).isEmpty();
        }

        @Test
        @DisplayName("streams that come and go at once on one topic filter leave no subscription behind")
        void whenStreamsComeAndGoAtOnceThenNoSubscriptionIsLeftBehind() throws InterruptedException {
            try (val keeper = subscribed("tests/keeper", settings())) {
                val threads = new ArrayList<Thread>();
                for (var i = 0; i < 16; i++) {
                    threads.add(Thread.startVirtualThread(() -> {
                        for (var round = 0; round < 8; round++) {
                            messages("tests/busy", settings()).close();
                        }
                    }));
                }
                for (val thread : threads) {
                    thread.join(PATIENCE);
                }

                try (val barrier = subscribed("tests/barrier", settings())) {
                    eventually(() -> assertThat(broker.subscriptions()).containsExactlyInAnyOrder("tests/keeper",
                            "tests/barrier"));
                    assertThat(broker.connections()).isEqualTo(1);
                }
            }
        }
    }

    @Nested
    @DisplayName("failure")
    class Failure {

        @Test
        @DisplayName("a subscription that is not acknowledged in time ends its stream with an error and is given back")
        void whenASubscriptionIsNotAcknowledgedInTimeThenItsStreamEndsWithAnErrorAndNoSubscriptionIsLeftBehind() {
            broker.leaveSubscriptionsUnansweredTo("tests/unanswered");
            try (val keeper = subscribed("tests/keeper", settings());
                    val unanswered = messages("tests/unanswered", settings())) {
                eventually(() -> assertThat(broker.received(Subscribe.class)).extracting(Subscribe::filter)
                        .contains("tests/unanswered"));

                advance(SharedConnection.REQUEST_TIMEOUT);

                eventually(
                        () -> assertThat(broker.received(Unsubscribe.class)).satisfies(onlyFilter("tests/unanswered")));
                assertThatStream(unanswered).awaitsNext(Value.error(SharedConnection.ERROR_SUBSCRIPTION_TIMED_OUT,
                        "tests/unanswered", SharedConnection.REQUEST_TIMEOUT.toSeconds())).awaitsCompletion();
                broker.publish("tests/keeper", "for-the-keeper");
                assertThatStream(keeper).awaitsNext(Value.of("for-the-keeper"));
                assertThat(broker.received(Disconnect.class)).isEmpty();
                eventually(() -> assertThat(scheduler.pendingCount()).isZero());
            }
        }

        @Test
        @DisplayName("a stream that joins while the connection is lost and cannot be subscribed in time ends with an error, and its subscription is never made")
        void whenAStreamJoinsALostConnectionAndIsNotSubscribedInTimeThenItEndsWithAnErrorAndIsNeverSubscribed() {
            try (val keeper = subscribed("tests/keeper", settings())) {
                broker.holdConnects();
                broker.cutConnections();
                eventually(() -> assertThat(broker.received(Connect.class)).hasSize(2));
                try (val late = messages("tests/late", settings())) {
                    advance(SharedConnection.REQUEST_TIMEOUT);

                    assertThatStream(late).awaitsNext(Value.error(SharedConnection.ERROR_SUBSCRIPTION_TIMED_OUT,
                            "tests/late", SharedConnection.REQUEST_TIMEOUT.toSeconds())).awaitsCompletion();
                }
                broker.releaseConnects();

                try (val barrier = subscribed("tests/barrier", settings())) {
                    assertThat(broker.received(Subscribe.class)).extracting(Subscribe::filter)
                            .doesNotContain("tests/late");
                }
            }
        }

        @Test
        @DisplayName("a refused subscription ends its stream with an error, gives back what the stream alone held and leaves other streams alone")
        void whenTheMqttBrokerRefusesASubscriptionThenItsStreamEndsWithAnErrorAndOthersGoOn() {
            broker.refuseSubscriptionsTo("tests/refused", FakeMqttBroker.NOT_AUTHORIZED);
            try (val keeper = subscribed("tests/keeper", settings());
                    val refused = client.buildSaplMqttMessageStream(
                            Value.ofArray(Value.of("tests/keeper"), Value.of("tests/alone"), Value.of("tests/refused")),
                            settings(), Value.of(0))) {
                assertThatStream(refused).awaitsNext(
                        Value.error(SharedConnection.ERROR_SUBSCRIPTION_REFUSED, "tests/refused", "NOT_AUTHORIZED"))
                        .awaitsCompletion();

                eventually(() -> assertThat(broker.received(Unsubscribe.class)).satisfies(onlyFilter("tests/alone")));
                broker.publish("tests/keeper", "for-the-keeper");
                assertThatStream(keeper).awaitsNext(Value.of("for-the-keeper"));
            }
        }

        @Test
        @DisplayName("a connection the MQTT broker does not accept in time ends its stream with an error")
        void whenTheMqttBrokerDoesNotAcceptTheConnectionInTimeThenTheStreamEndsWithAnError() {
            broker.holdConnects();
            try (val stream = messages("tests/a", settings())) {
                eventually(() -> assertThat(broker.received(Connect.class)).hasSize(1));

                advance(SharedConnection.CONNECT_TIMEOUT);

                assertThatStream(stream).awaitsNext(Value.error(SharedConnection.ERROR_CONNECT_TIMED_OUT,
                        SharedConnection.CONNECT_TIMEOUT.toSeconds())).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("a connection the MQTT broker refuses ends its stream with an error that is not the one of a connection that timed out")
        void whenTheMqttBrokerRefusesTheConnectionThenTheStreamEndsWithAnErrorOfTheRefusal() {
            broker.refuseConnects(FakeMqttBroker.NOT_AUTHORIZED);
            try (val stream = messages("tests/a", settings("emitAtRetry", Value.TRUE))) {
                assertThatStream(stream).awaitsNext(Value.UNDEFINED);

                advance(SharedConnection.CONNECT_TIMEOUT);

                assertThatStream(stream).awaitsNextMatching(ErrorValue.class::isInstance,
                        value -> assertThat(value).isNotEqualTo(Value.error(SharedConnection.ERROR_CONNECT_TIMED_OUT,
                                SharedConnection.CONNECT_TIMEOUT.toSeconds())))
                        .awaitsCompletion();
                assertThat(client.cache()).isEmpty();
            }
        }

        @Test
        @DisplayName("a refusal of the connection whose reason string repeats the credentials gives an error that repeats neither")
        void whenTheRefusalOfTheMqttBrokerRepeatsTheCredentialsThenTheErrorRepeatsNeither() {
            broker.refuseConnects(FakeMqttBroker.NOT_AUTHORIZED, "No access for alice with pw-alice.");
            val furtherSettings = Map.<String, Value>of("allowInsecureTransport", Value.TRUE, "emitAtRetry",
                    Value.TRUE);
            try (val stream = messages("tests/a",
                    settings(broker, furtherSettings, credentials("alice", "pw-alice")))) {
                assertThatStream(stream).awaitsNext(Value.UNDEFINED);

                advance(SharedConnection.CONNECT_TIMEOUT);

                assertThatStream(stream)
                        .awaitsNextMatching(ErrorValue.class::isInstance,
                                value -> assertThat(((ErrorValue) value).message()).doesNotContain("alice", "pw-alice"))
                        .awaitsCompletion();
            }
        }

        @Test
        @DisplayName("a connection that failed is given back, also if the MQTT broker accepts it later, and a later stream connects anew")
        void whenAConnectionFailedThenItIsGivenBackAndALaterStreamConnectsAnew() {
            broker.holdConnects();
            try (val stream = messages("tests/a", settings())) {
                eventually(() -> assertThat(broker.received(Connect.class)).hasSize(1));

                advance(SharedConnection.CONNECT_TIMEOUT);

                assertThatStream(stream).awaitsNext(Value.error(SharedConnection.ERROR_CONNECT_TIMED_OUT,
                        SharedConnection.CONNECT_TIMEOUT.toSeconds())).awaitsCompletion();
                assertThat(client).satisfies(c -> assertThat(c.cache()).isEmpty(),
                        c -> assertThat(scheduler.pendingCount()).isZero());
            }
            broker.releaseConnects();
            eventually(() -> assertThat(broker.received(Disconnect.class)).containsExactly(new Disconnect(1)));

            try (val later = subscribed("tests/a", settings())) {
                broker.publish("tests/a", "for-the-later");

                assertThatStream(later).awaitsNext(Value.of("for-the-later"));
                assertThat(broker.connections()).isEqualTo(2);
            }
        }
    }

    @Nested
    @DisplayName("recovery")
    class Recovery {

        @Test
        @DisplayName("after a lost connection the PDP connects again and subscribes again for every stream")
        void whenTheConnectionIsLostThenThePdpConnectsAgainAndSubscribesAgainForEveryStream() {
            try (val first = subscribed("tests/a", settings("emitAtRetry", Value.TRUE));
                    val second = subscribed("tests/b", settings("emitAtRetry", Value.TRUE))) {
                broker.cutConnections();

                assertThatStream(first).awaitsNext(Value.UNDEFINED);
                assertThatStream(second).awaitsNext(Value.UNDEFINED);
                eventually(() -> assertThat(broker.subscriptions()).containsExactlyInAnyOrder("tests/a", "tests/b"));
                broker.publish("tests/a", "for-a");
                broker.publish("tests/b", "for-b");
                assertThatStream(first).awaitsNext(Value.of("for-a"));
                assertThatStream(second).awaitsNext(Value.of("for-b"));
                assertThat(broker.received(Subscribe.class)).filteredOn(subscribe -> subscribe.connection() == 2)
                        .extracting(Subscribe::filter).containsExactlyInAnyOrder("tests/a", "tests/b");
            }
        }

        @Test
        @DisplayName("a subscription the MQTT broker refuses after a reconnect ends its stream with an error")
        void whenASubscriptionIsRefusedAfterAReconnectThenItsStreamEndsWithAnError() {
            try (val keeper = subscribed("tests/keeper", settings());
                    val revoked = subscribed("tests/revoked", settings())) {
                broker.refuseSubscriptionsTo("tests/revoked", FakeMqttBroker.NOT_AUTHORIZED);
                broker.cutConnections();

                assertThatStream(revoked).awaitsNext(
                        Value.error(SharedConnection.ERROR_SUBSCRIPTION_REFUSED, "tests/revoked", "NOT_AUTHORIZED"))
                        .awaitsCompletion();
                eventually(() -> assertThat(broker.subscriptions()).containsExactly("tests/keeper"));
                broker.publish("tests/keeper", "for-the-keeper");
                assertThatStream(keeper).awaitsNext(Value.of("for-the-keeper"));
            }
        }

        @Test
        @DisplayName("a subscription the MQTT broker does not acknowledge after a reconnect ends its stream with an error")
        void whenASubscriptionIsNotAcknowledgedAfterAReconnectThenItsStreamEndsWithAnError() {
            try (val keeper = subscribed("tests/keeper", settings());
                    val unanswered = subscribed("tests/unanswered", settings())) {
                broker.leaveSubscriptionsUnansweredTo("tests/unanswered");
                broker.cutConnections();
                eventually(() -> assertThat(broker.received(Subscribe.class))
                        .contains(new Subscribe(2, "tests/unanswered", 0)));

                advance(SharedConnection.REQUEST_TIMEOUT);

                assertThatStream(unanswered).awaitsNext(Value.error(SharedConnection.ERROR_SUBSCRIPTION_TIMED_OUT,
                        "tests/unanswered", SharedConnection.REQUEST_TIMEOUT.toSeconds())).awaitsCompletion();
                eventually(
                        () -> assertThat(broker.received(Unsubscribe.class)).satisfies(onlyFilter("tests/unanswered")));
            }
        }
    }

    @Nested
    @DisplayName("limits")
    class Limits {

        static List<Arguments> payloadLimitsAndPacketSizes() {
            return List.of(arguments("the default of one mebibyte", null, 1_048_576L + PUBLISH_OVERHEAD_BYTES),
                    arguments("a small limit", 1024L, 1024L + PUBLISH_OVERHEAD_BYTES),
                    arguments("the largest limit below the largest packet of MQTT",
                            (long) LARGEST_PACKET_BYTES - PUBLISH_OVERHEAD_BYTES - 1, (long) LARGEST_PACKET_BYTES - 1),
                    arguments("a limit that needs the largest packet of MQTT, which is the limit without announcement",
                            (long) LARGEST_PACKET_BYTES - PUBLISH_OVERHEAD_BYTES, null),
                    arguments("a limit beyond the largest packet of MQTT", (long) Integer.MAX_VALUE, null));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("payloadLimitsAndPacketSizes")
        @DisplayName("the PDP announces a Maximum Packet Size of the payload limit and what a PUBLISH needs around its payload, unless that is the largest packet of MQTT")
        void whenThePdpConnectsThenItAnnouncesAMaximumPacketSizeThatFitsThePayloadLimit(String description,
                Long payloadLimit, Long expectedMaximumPacketSize) {
            val settings = payloadLimit == null ? settings() : settings("maxPayloadBytes", Value.of(payloadLimit));
            try (val stream = messages("tests/a", settings)) {
                eventually(() -> assertThat(broker.received(Connect.class)).extracting(Connect::maximumPacketSize)
                        .containsExactly(expectedMaximumPacketSize));
            }
        }

        @Test
        @DisplayName("a packet above the announced size does not reach the stream, also if the MQTT broker sends it")
        void whenTheMqttBrokerSendsAPacketAboveTheAnnouncedSizeThenItsMessageDoesNotReachTheStream() {
            try (val stream = subscribed("tests/a", settings("maxPayloadBytes", Value.of(16)))) {
                broker.publish("tests/a", new byte[16 + PUBLISH_OVERHEAD_BYTES], null, null);
                eventually(() -> assertThat(broker.received(Connect.class)).hasSize(2));
                eventually(() -> assertThat(broker.subscriptions()).containsExactly("tests/a"));
                broker.publish("tests/a", "within-the-limit");

                assertThatStream(stream).awaitsNext(Value.of("within-the-limit"));
            }
        }

        static List<Arguments> credentialsMqttCannotCarry() {
            return List.of(arguments("a user name of 65536 bytes", "u".repeat(65_536), "pw-alice"),
                    arguments("a user name of 65536 bytes in 32768 characters", "\u00e4".repeat(32_768), "pw-alice"),
                    arguments("a user name with a null character", "al\u0000ice", "pw-alice"),
                    arguments("a user name with half a surrogate pair", "al\ud83dice", "pw-alice"),
                    arguments("a password of 65536 bytes", "alice", "p".repeat(65_536)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("credentialsMqttCannotCarry")
        @DisplayName("a user name or password that MQTT cannot carry is refused without repeating it and nothing is opened")
        void whenMqttCannotCarryACredentialThenTheInvocationIsRefusedWithoutRepeatingItAndNothingIsOpened(
                String description, String username, String password) {
            try (val stream = messages("tests/a", withoutEncryption(credentials(username, password)))) {
                assertThatStream(stream).awaitsNext(Value.error(SaplMqttClient.ERROR_CREDENTIALS_INVALID))
                        .awaitsCompletion();
                assertThat(client.cache()).isEmpty();
                assertThat(broker.connections()).isZero();
            }
        }

        @Test
        @DisplayName("a user name and a password of 65535 bytes each reach the MQTT broker")
        void whenTheCredentialsHaveTheLargestSizeOfMqttThenTheyReachTheMqttBroker() {
            val username = "u".repeat(65_535);
            val password = "p".repeat(65_535);
            try (val stream = messages("tests/a", withoutEncryption(credentials(username, password)))) {
                eventually(() -> assertThat(broker.received(Connect.class))
                        .extracting(Connect::username, Connect::password).containsExactly(tuple(username, password)));
            }
        }

        @ValueSource(ints = { 0, -1 })
        @ParameterizedTest(name = "maxPayloadBytes {0}")
        @DisplayName("a payload limit that is not positive is refused and nothing is opened")
        void whenThePayloadLimitIsNotPositiveThenTheInvocationIsRefusedAndNothingIsOpened(int limit) {
            try (val stream = messages("tests/a", settings("maxPayloadBytes", Value.of(limit)))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(Value.error(SaplMqttClient.ERROR_MAX_PAYLOAD_BYTES_NOT_POSITIVE))
                        .awaitsCompletion();
                assertThat(client.cache()).isEmpty();
                assertThat(broker.connections()).isZero();
            }
        }
    }

    @Nested
    @DisplayName("secrets")
    class Secrets {

        private static final ObjectValue CREDENTIALS = ObjectValue.builder().put("username", Value.of("alice"))
                .put("password", Value.of("pw-alice")).build();

        private static ObjectValue server(String name, FakeMqttBroker target) {
            return ObjectValue.builder().put("name", Value.of(name)).put("host", Value.of(target.host()))
                    .put("port", Value.of(target.port())).build();
        }

        private static ObjectValue directlyUnderMqtt(ObjectValue secrets) {
            return ObjectValue.builder().put("mqtt", secrets).build();
        }

        private Stream<Value> messagesOf(Value server, AttributeAccessContext ctx) {
            return client.buildSaplMqttMessageStream(Value.of("tests/a"), ctx, Value.of(0), server);
        }

        static List<Arguments> secretsBesideAPasswordInTheSettings() {
            val onlyAUserName = ObjectValue.builder().put("username", Value.of("alice")).build();
            return List.of(arguments("no secrets", Value.EMPTY_OBJECT, ""),
                    arguments("a secret that holds only a user name", directlyUnderMqtt(onlyAUserName), "alice"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("secretsBesideAPasswordInTheSettings")
        @DisplayName("a password that stands in the settings and not in the secrets is not sent")
        void whenAPasswordStandsInTheSettingsThenItIsNotSent(String description, ObjectValue pdpSecrets,
                String expectedUsername) {
            val notASecret      = Value.of("policy-injected");
            val server          = ObjectValue.builder().put("name", Value.of("shared")).put("password", notASecret)
                    .build();
            val furtherSettings = Map.of("allowInsecureTransport", Value.TRUE, "password", notASecret, "servers",
                    server);
            try (val stream = messages("tests/a", settings(broker, furtherSettings, pdpSecrets))) {
                eventually(() -> assertThat(broker.received(Connect.class))
                        .extracting(Connect::username, Connect::password).containsExactly(tuple(expectedUsername, "")));
            }
        }

        static List<Arguments> selectionsOfTheDefaultServer() {
            return List.of(arguments("no name where one of several servers is named default", null, false, null),
                    arguments("no name where one of several servers has the name of defaultServerName", "main", false,
                            null),
                    arguments("the name of defaultServerName", "main", false, "main"),
                    arguments("no name where servers is a single server", "single", true, null),
                    arguments("the name of the single server", "single", true, "single"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("selectionsOfTheDefaultServer")
        @DisplayName("credentials directly under secrets.mqtt go to the default server")
        void whenTheDefaultServerIsSelectedThenTheCredentialsWithoutAServerNameGoThere(String description,
                String nameOfTheDefaultServer, boolean singleServer, String selected) {
            val furtherSettings = new HashMap<String, Value>();
            furtherSettings.put("allowInsecureTransport", Value.TRUE);
            try (val other = new FakeMqttBroker()) {
                if (singleServer) {
                    furtherSettings.put("servers", server(nameOfTheDefaultServer, broker));
                } else if (nameOfTheDefaultServer == null) {
                    furtherSettings.put("servers", Value.ofArray(server("other", other), server("default", broker)));
                } else {
                    furtherSettings.put("defaultServerName", Value.of(nameOfTheDefaultServer));
                    furtherSettings.put("servers",
                            Value.ofArray(server("other", other), server(nameOfTheDefaultServer, broker)));
                }
                val ctx    = settings(broker, furtherSettings, directlyUnderMqtt(CREDENTIALS));
                val server = selected == null ? Value.UNDEFINED : Value.of(selected);
                try (val stream = messagesOf(server, ctx)) {
                    eventually(() -> assertThat(broker.received(Connect.class))
                            .extracting(Connect::username, Connect::password)
                            .containsExactly(tuple("alice", "pw-alice")));
                }
            }
        }

        @Test
        @DisplayName("credentials directly under secrets.mqtt do not go to a server that a policy selects and that is not the default server")
        void whenAPolicySelectsAServerThatIsNotTheDefaultServerThenTheCredentialsWithoutAServerNameDoNotGoThere() {
            try (val other = new FakeMqttBroker()) {
                val servers = Value.ofArray(server("default", broker), server("other", other));
                val ctx     = settings(broker, Map.of("allowInsecureTransport", Value.TRUE, "servers", servers),
                        directlyUnderMqtt(CREDENTIALS));
                try (val stream = messagesOf(Value.of("other"), ctx)) {
                    eventually(() -> assertThat(other.received(Connect.class))
                            .extracting(Connect::username, Connect::password).containsExactly(tuple("", "")));
                }
            }
        }

        @Test
        @DisplayName("a server that is not the default server gets the credentials of its own name, also beside credentials directly under secrets.mqtt")
        void whenAServerThatIsNotTheDefaultServerHasSecretsOfItsOwnNameThenItGetsThese() {
            val ofTheOther = ObjectValue.builder().put("username", Value.of("bob")).put("password", Value.of("pw-bob"))
                    .build();
            val secrets    = directlyUnderMqtt(
                    ObjectValue.builder().putAll(CREDENTIALS).put("other", ofTheOther).build());
            try (val other = new FakeMqttBroker()) {
                val servers = Value.ofArray(server("default", broker), server("other", other));
                val ctx     = settings(broker, Map.of("allowInsecureTransport", Value.TRUE, "servers", servers),
                        secrets);
                try (val stream = messagesOf(Value.of("other"), ctx)) {
                    eventually(() -> assertThat(other.received(Connect.class))
                            .extracting(Connect::username, Connect::password).containsExactly(tuple("bob", "pw-bob")));
                }
            }
        }

        @Test
        @DisplayName("trusted certificates directly under secrets.mqtt are not read for a server that a policy selects and that is not the default server")
        void whenAPolicySelectsAServerThatIsNotTheDefaultServerThenTheTrustedCertificatesWithoutAServerNameAreNotRead() {
            val noCertificate = ObjectValue.builder().put("trustedCertificates", Value.of("trust me")).build();
            try (val other = new FakeMqttBroker()) {
                val servers = Value.ofArray(server("default", broker), server("other", other));
                val ctx     = settings(broker, Map.of("tls", Value.TRUE, "servers", servers),
                        directlyUnderMqtt(noCertificate));
                try (val stream = messagesOf(Value.of("other"), ctx)) {
                    assertThat(client.cache()).hasSize(1);
                    eventually(() -> assertThat(other.connections()).isPositive());
                }
            }
        }
    }

    @Nested
    @DisplayName("trusted certificates")
    class Trust {

        private static final String AUTHORITY       = tlsMaterial("server.crt");
        private static final String OTHER_AUTHORITY = tlsMaterial("other-authority.crt");
        private static final String NO_CERTIFICATE  = "trust me";

        static List<Arguments> secretsWhoseTrustedCertificatesAreNoTextOfPemCertificates() {
            val flatSecrets = ObjectValue.builder()
                    .put("mqtt", ObjectValue.builder().put("trustedCertificates", Value.of(NO_CERTIFICATE)).build())
                    .build();
            return List.of(arguments("a number in the secrets of the MQTT broker", trusting(Value.of(5))),
                    arguments("a text without a certificate in the secrets of the MQTT broker",
                            trusting(Value.of(NO_CERTIFICATE))),
                    arguments("a text without a certificate in secrets that name no MQTT broker and hold nothing else",
                            flatSecrets));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("secretsWhoseTrustedCertificatesAreNoTextOfPemCertificates")
        @DisplayName("trusted certificates that are no text of PEM certificates are refused and nothing is opened")
        void whenTheTrustedCertificatesAreNoTextOfPemCertificatesThenTheInvocationIsRefusedAndNothingIsOpened(
                String description, ObjectValue pdpSecrets) {
            try (val stream = messages("tests/a", encrypted(pdpSecrets))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(Value.error(TrustedCertificates.ERROR_TRUSTED_CERTIFICATES_NO_PEM))
                        .awaitsCompletion();
                assertThat(client.cache()).isEmpty();
                assertThat(broker.connections()).isZero();
            }
        }

        @Test
        @DisplayName("without encryption the trusted certificates are not used")
        void whenTheConnectionIsNotEncryptedThenTheTrustedCertificatesAreNotUsed() {
            val notEncrypted = settings(broker, Map.of(), trusting(Value.of(NO_CERTIFICATE)));
            try (val stream = subscribed("tests/a", notEncrypted)) {
                broker.publish("tests/a", "in-the-clear");

                assertThatStream(stream).awaitsNext(Value.of("in-the-clear"));
            }
        }

        @Test
        @DisplayName("two configurations that differ only in the trusted certificates have a connection each")
        void whenConfigurationsDifferOnlyInTheTrustedCertificatesThenEachHasItsOwnConnection() {
            try (val first = messages("tests/a", encrypted(trusting(Value.of(AUTHORITY))));
                    val second = messages("tests/b", encrypted(trusting(Value.of(OTHER_AUTHORITY))))) {
                assertThat(client.cache()).hasSize(2);
            }
        }

        @Test
        @DisplayName("the trusted certificates are read once for a connection that is opened and not for a stream that joins it")
        void whenAStreamJoinsAConnectionThenTheTrustedCertificatesAreNotReadAgain() {
            val trustedCertificates = Value.of(AUTHORITY);
            val settings            = encrypted(trusting(trustedCertificates));
            try (val reading = mockStatic(TrustedCertificates.class, CALLS_REAL_METHODS)) {
                try (val first = messages("tests/a", settings); val second = messages("tests/b", settings)) {
                    assertThat(client.cache()).hasSize(1);
                    reading.verify(() -> TrustedCertificates.trustManagerFactory(trustedCertificates), times(1));
                }
                eventually(() -> assertThat(client.cache()).isEmpty());
                try (val later = messages("tests/a", settings)) {
                    reading.verify(() -> TrustedCertificates.trustManagerFactory(trustedCertificates), times(2));
                }
            }
        }

        static List<Arguments> configurationsThatNameTrust() {
            val notASecret          = Value.of(NO_CERTIFICATE);
            val brokerConfiguration = ObjectValue.builder().put("name", Value.of("shared"))
                    .put("trustedCertificates", notASecret).build();
            return List.of(
                    arguments("trusted certificates that stand in the configuration and not in the secrets",
                            Map.<String, Value>of("tls", Value.TRUE, "trustedCertificates", notASecret, "servers",
                                    brokerConfiguration)),
                    arguments("a trust store file that the configuration names",
                            Map.<String, Value>of("tls", Value.TRUE, "tlsTrustStore",
                                    Value.of("/no/such/trust-store.p12"), "tlsTrustStorePassword",
                                    Value.of("changeit"))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("configurationsThatNameTrust")
        @DisplayName("trust that stands in the configuration and not in the secrets is not read, and the connection is opened as if the configuration named none")
        void whenTheConfigurationNamesTrustThenItIsNotRead(String description, Map<String, Value> configuration) {
            try (val stream = messages("tests/a", settings(broker, configuration, Value.EMPTY_OBJECT))) {
                assertThat(client.cache()).hasSize(1);
                eventually(() -> assertThat(broker.connections()).isPositive());
            }
        }
    }
}
