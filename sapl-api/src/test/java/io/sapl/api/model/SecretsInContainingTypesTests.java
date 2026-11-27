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
package io.sapl.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import lombok.val;

@DisplayName("Secrets in the types that carry them")
class SecretsInContainingTypesTests {

    private static final String SECRET_NAME  = "archiveKey";
    private static final String SECRET_VALUE = "miskatonic-restricted-section-7731";

    private static final ObjectValue VARIABLES = ObjectValue.builder().put("region", Value.of("arkham")).build();

    private static ObjectValue namedSecret() {
        return ObjectValue.builder().put(SECRET_NAME, Value.of(SECRET_VALUE)).build();
    }

    private static AttributeAccessContext context(ObjectValue pdpSecrets, ObjectValue subscriptionSecrets) {
        return new AttributeAccessContext(VARIABLES, pdpSecrets, subscriptionSecrets);
    }

    private static AuthorizationSubscription subscription(ObjectValue secrets) {
        return new AuthorizationSubscription(Value.of("librarian"), Value.of("read"), Value.of("necronomicon"),
                Value.UNDEFINED, secrets);
    }

    private static AttributeFinderInvocation invocation(AttributeAccessContext context) {
        return new AttributeFinderInvocation("pdp", "configuration", "archive.catalogue", List.of(),
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), 0, false),
                context);
    }

    @Nested
    @DisplayName("printed form")
    class PrintedForm {

        static Stream<Arguments> printedForms() {
            return Stream.of(arguments("access context without secrets",
                    context(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT),
                    """
                            AttributeAccessContext[variables={"region"="arkham"}, pdpSecrets=NO SECRETS, subscriptionSecrets=NO SECRETS]"""),
                    arguments("access context with PDP secrets", context(namedSecret(), Value.EMPTY_OBJECT),
                            """
                                    AttributeAccessContext[variables={"region"="arkham"}, pdpSecrets=SECRETS REDACTED, subscriptionSecrets=NO SECRETS]"""),
                    arguments("access context with subscription secrets", context(Value.EMPTY_OBJECT, namedSecret()),
                            """
                                    AttributeAccessContext[variables={"region"="arkham"}, pdpSecrets=NO SECRETS, subscriptionSecrets=SECRETS REDACTED]"""),
                    arguments("PDP data without secrets", new PdpData(VARIABLES, Value.EMPTY_OBJECT), """
                            PdpData[variables={"region"="arkham"}, secrets=NO SECRETS]"""),
                    arguments("PDP data with secrets", new PdpData(VARIABLES, namedSecret()), """
                            PdpData[variables={"region"="arkham"}, secrets=SECRETS REDACTED]"""),
                    arguments("subscription without secrets", subscription(Value.EMPTY_OBJECT), """
                            {"subject"="librarian", "action"="read", "resource"="necronomicon"}"""),
                    arguments("subscription with secrets", subscription(namedSecret()),
                            """
                                    {"subject"="librarian", "action"="read", "resource"="necronomicon", "secrets"="SECRETS REDACTED"}"""));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printedForms")
        @DisplayName("tells only whether there are secrets")
        void whenPrintedThenOnlyTellsWhetherThereAreSecrets(String description, Object carrier, String expected) {
            assertThat(carrier).hasToString(expected);
        }

        static Stream<Arguments> carriersWithSecrets() {
            val context      = context(namedSecret(), namedSecret());
            val subscription = subscription(namedSecret());
            val pdpData      = new PdpData(VARIABLES, namedSecret());
            return Stream.of(arguments("access context", context),
                    arguments("attribute finder invocation", invocation(context)),
                    arguments("subscription key", new SubscriptionKey(invocation(context), true)),
                    arguments("PDP data", pdpData),
                    arguments("PDP configuration",
                            new PDPConfiguration(
                                    "pdp", "configuration", CombiningAlgorithm.DEFAULT, List.of(), pdpData)),
                    arguments("authorization subscription", subscription),
                    arguments("identifiable subscription",
                            new IdentifiableAuthorizationSubscription("lookup", subscription)),
                    arguments("multi subscription",
                            new MultiAuthorizationSubscription().addSubscription("lookup", subscription)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("carriersWithSecrets")
        @DisplayName("never shows the name or the value of a secret")
        void whenCarrierWithSecretsIsPrintedThenNoSecretNameOrValueAppears(String description, Object carrier) {
            assertThat(carrier.toString()).contains("SECRETS REDACTED").doesNotContain(SECRET_NAME)
                    .doesNotContain(SECRET_VALUE);
        }
    }

    @Nested
    @DisplayName("equality")
    class Equality {

        static Stream<Arguments> differingCarriers() {
            return Stream.of(
                    arguments("access contexts differing in PDP secrets", context(namedSecret(), Value.EMPTY_OBJECT),
                            context(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT)),
                    arguments("access contexts differing in subscription secrets",
                            context(Value.EMPTY_OBJECT, namedSecret()),
                            context(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT)),
                    arguments("PDP data differing in secrets", new PdpData(VARIABLES, namedSecret()),
                            new PdpData(VARIABLES, Value.EMPTY_OBJECT)),
                    arguments("subscriptions differing in secrets", subscription(namedSecret()),
                            subscription(Value.EMPTY_OBJECT)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("differingCarriers")
        @DisplayName("carriers that differ only in their secrets are not equal")
        void whenOnlySecretsDifferThenCarriersAreNotEqual(String description, Object carrier, Object other) {
            assertThat(carrier).isNotEqualTo(other);
        }

        static Stream<Arguments> equalCarriers() {
            val copy = namedSecret();
            return Stream.of(arguments("access contexts", context(namedSecret(), namedSecret()), context(copy, copy)),
                    arguments("subscription keys",
                            new SubscriptionKey(invocation(context(namedSecret(), namedSecret())), false),
                            new SubscriptionKey(invocation(context(copy, copy)), false)),
                    arguments("PDP data", new PdpData(VARIABLES, namedSecret()), new PdpData(VARIABLES, copy)),
                    arguments("subscriptions", subscription(namedSecret()), subscription(copy)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("equalCarriers")
        @DisplayName("carriers with equal secrets are equal")
        void whenSecretsAreEqualThenCarriersAreEqual(String description, Object carrier, Object other) {
            assertThat(carrier).isEqualTo(other).hasSameHashCodeAs(other);
        }
    }
}
