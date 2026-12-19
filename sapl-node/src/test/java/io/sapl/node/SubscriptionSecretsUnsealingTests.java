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
package io.sapl.node;

import static io.sapl.node.SubscriptionSecretsUnsealing.ERROR_SECRETS_NOT_SEALED;
import static io.sapl.node.SubscriptionSecretsUnsealing.ERROR_SECRETS_NOT_UNSEALABLE;
import static java.util.Objects.requireNonNull;
import static java.util.function.Function.identity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.jwk.OctetKeyPair;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.secrets.Keyring;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.val;

@DisplayName("Secrets of subscriptions arriving at the node")
class SubscriptionSecretsUnsealingTests {

    private static final String TOKEN = "Bearer weather-token";

    private static final OctetKeyPair NODE_KEY  = SecretSealing.generateRecipientKey();
    private static final OctetKeyPair OTHER_KEY = SecretSealing.generateRecipientKey();

    private static final ObjectValue SECRETS = ObjectValue.builder().put("http", ObjectValue.builder().put("weather",
            ObjectValue.builder().put("headers", ObjectValue.builder().put("Authorization", Value.of(TOKEN)).build())
                    .put("allowedBaseUrls", ArrayValue.builder().add(Value.of("https://api.weather.example")).build())
                    .build())
            .build()).put("retries", Value.of(3)).build();

    private static SubscriptionSecretsUnsealing node(boolean usePlaintextSubscriptionSecrets) {
        return new SubscriptionSecretsUnsealing(Keyring.of(NODE_KEY), usePlaintextSubscriptionSecrets);
    }

    private static AuthorizationSubscription subscription(ObjectValue secrets) {
        return new AuthorizationSubscription(Value.of("alice"), Value.of("read"), Value.of("forecast"), Value.UNDEFINED,
                secrets);
    }

    private static ObjectValue sealedFor(OctetKeyPair key) {
        return ValueSealer.seal(key.toPublicJWK(), SECRETS);
    }

    @Nested
    @DisplayName("sealed secrets")
    class Sealed {

        @Test
        @DisplayName("are unsealed for the policy information points by default")
        void whenAllValuesAreSealedForTheNodeThenTheyAreUnsealed() throws Exception {
            val arriving = subscription(sealedFor(NODE_KEY));

            assertThat(node(false).unseal(arriving)).isEqualTo(subscription(SECRETS));
        }

        static Stream<Arguments> secretsTheNodeCannotUnseal() {
            val sealed   = sealedFor(NODE_KEY);
            val tampered = ObjectValue.builder().putAll(sealed).put("retries", Value.of(tamperedToken(sealed))).build();
            return Stream.of(arguments("sealed for another PDP", sealedFor(OTHER_KEY)),
                    arguments("a token that was changed on the way", tampered),
                    arguments("a value shaped like a token that is none",
                            ObjectValue.builder().put("token", Value.of("ENC[not-a-token]")).build()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("secretsTheNodeCannotUnseal")
        @DisplayName("that the node cannot unseal are refused by default")
        void whenTheNodeCannotUnsealTheSecretsThenTheSubscriptionIsRefused(String description, ObjectValue secrets) {
            val arriving = subscription(secrets);

            val node = node(false);
            assertThatThrownBy(() -> node.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class)
                    .hasMessage(ERROR_SECRETS_NOT_UNSEALABLE);
        }

        @Test
        @DisplayName("are refused by a node without keys")
        void whenTheNodeHasNoKeysThenSealedSecretsAreRefused() {
            val withoutKeys = new SubscriptionSecretsUnsealing(Keyring.of(List.of()), false);
            val arriving    = subscription(sealedFor(NODE_KEY));

            assertThatThrownBy(() -> withoutKeys.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class)
                    .hasMessage(ERROR_SECRETS_NOT_UNSEALABLE);
        }

        /** Changes the first character of the ciphertext, the fourth part of the compact JWE. */
        private static String tamperedToken(ObjectValue sealed) {
            val token      = ((TextValue) requireNonNull(sealed.get("retries"))).value();
            val ciphertext = token.indexOf('.', token.indexOf('.', token.indexOf('.') + 1) + 1) + 1;
            val flip       = token.charAt(ciphertext) == 'A' ? 'B' : 'A';
            return token.substring(0, ciphertext) + flip + token.substring(ciphertext + 1);
        }
    }

    static Stream<Arguments> secretsWithClearLeaves() {
        val unreadable = ObjectValue.builder().put("clear", Value.of(TOKEN)).put("token", Value.of("ENC[not-a-jwe]"))
                .build();
        val mixed      = ObjectValue.builder().putAll(sealedFor(NODE_KEY)).put("retries", Value.of(3)).build();
        return Stream.of(arguments("clear text", SECRETS), arguments("clear text and an unreadable token", unreadable),
                arguments("clear text and valid tokens", mixed));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("secretsWithClearLeaves")
    @DisplayName("the node refuses a subscription with any clear leaf by default")
    void whenAnyLeafIsClearThenTheSubscriptionIsRefused(String description, ObjectValue secrets) {
        val arriving = subscription(secrets);
        val node     = node(false);

        assertThatThrownBy(() -> node.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class)
                .hasMessage(ERROR_SECRETS_NOT_SEALED);
    }

    static Stream<Arguments> plaintextSecrets() {
        return Stream.of(secretsWithClearLeaves(), Sealed.secretsTheNodeCannotUnseal(),
                Stream.of(arguments("sealed for the node", sealedFor(NODE_KEY)))).flatMap(identity());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("plaintextSecrets")
    @DisplayName("plaintext mode passes every value to the policy information points unchanged")
    void whenUsingPlaintextSubscriptionSecretsThenTheyPassUnchanged(String description, ObjectValue secrets)
            throws Exception {
        val arriving = subscription(secrets);

        assertThat(node(true).unseal(arriving)).isSameAs(arriving);
    }

    @ValueSource(booleans = { false, true })
    @DisplayName("a subscription without secrets passes unchanged")
    @ParameterizedTest(name = "usePlaintextSubscriptionSecrets = {0}")
    void whenTheSubscriptionHasNoSecretsThenItPassesUnchanged(boolean usePlaintextSubscriptionSecrets)
            throws Exception {
        val arriving = subscription(Value.EMPTY_OBJECT);

        assertThat(node(usePlaintextSubscriptionSecrets).unseal(arriving)).isSameAs(arriving);
    }

    @Nested
    @DisplayName("multi subscriptions")
    class Multi {

        @Test
        @DisplayName("have the secrets of every subscription unsealed")
        void whenEverySubscriptionIsSealedThenAllAreUnsealed() throws Exception {
            val arriving = new MultiAuthorizationSubscription()
                    .addSubscription("sealed", subscription(sealedFor(NODE_KEY)))
                    .addSubscription("none", subscription(Value.EMPTY_OBJECT));

            val unsealed = node(false).unseal(arriving);

            assertThat(unsealed)
                    .isEqualTo(new MultiAuthorizationSubscription().addSubscription("sealed", subscription(SECRETS))
                            .addSubscription("none", subscription(Value.EMPTY_OBJECT)));
        }

        @Test
        @DisplayName("pass every subscription through unchanged in plaintext mode")
        void whenUsingPlaintextSubscriptionSecretsThenAllPassUnchanged() throws Exception {
            val arriving = new MultiAuthorizationSubscription()
                    .addSubscription("sealed", subscription(sealedFor(NODE_KEY)))
                    .addSubscription("clear", subscription(SECRETS));

            assertThat(node(true).unseal(arriving)).isSameAs(arriving);
        }

        @Test
        @DisplayName("are refused as a whole when the secrets of one subscription are refused")
        void whenOneSubscriptionIsRefusedThenTheWholeMultiSubscriptionIsRefused() {
            val arriving = new MultiAuthorizationSubscription()
                    .addSubscription("sealed", subscription(sealedFor(NODE_KEY)))
                    .addSubscription("clear", subscription(SECRETS));

            val node = node(false);
            assertThatThrownBy(() -> node.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class)
                    .hasMessage(ERROR_SECRETS_NOT_SEALED);
        }
    }

    @Nested
    @DisplayName("a refusal is reported to the operator")
    class RefusalLog {

        private ListAppender<ILoggingEvent> appender;
        private Logger                      logger;
        private Level                       originalLevel;

        @BeforeEach
        void captureLog() {
            logger        = (Logger) LoggerFactory.getLogger(SubscriptionSecretsUnsealing.class);
            originalLevel = logger.getLevel();
            logger.setLevel(Level.WARN);
            appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
        }

        @AfterEach
        void releaseLog() {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
        }

        @Test
        @DisplayName("with a warning that names the reason and holds no secret")
        void whenSecretsAreRefusedThenAWarningNamesTheReason() {
            val node     = node(false);
            val arriving = subscription(SECRETS);

            assertThatThrownBy(() -> node.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class);

            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).contains(ERROR_SECRETS_NOT_SEALED).doesNotContain(TOKEN);
            });
        }

        @Test
        @DisplayName("once, however many subscriptions are refused in quick succession")
        void whenManySubscriptionsAreRefusedAtOnceThenOneWarningIsLogged() {
            val node     = node(false);
            val arriving = subscription(SECRETS);

            for (var attempt = 0; attempt < 100; attempt++) {
                assertThatThrownBy(() -> node.unseal(arriving)).isInstanceOf(SubscriptionSecretsException.class);
            }

            assertThat(appender.list).hasSize(1);
        }

        @Test
        @DisplayName("and not at all for secrets that pass")
        void whenSecretsPassThenNothingIsLogged() throws Exception {
            node(false).unseal(subscription(sealedFor(NODE_KEY)));
            node(true).unseal(subscription(SECRETS));

            assertThat(appender.list).isEmpty();
        }
    }
}
