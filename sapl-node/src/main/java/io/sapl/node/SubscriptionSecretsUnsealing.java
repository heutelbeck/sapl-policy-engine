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

import java.time.Duration;

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.secrets.Keyring;
import io.sapl.secrets.SecretSealingException;
import io.sapl.secrets.ValueSealer;
import io.sapl.util.RateLimitedLogger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * By default every scalar secret must unseal with a key of the node.
 * Plaintext mode passes all values to the PDP unchanged. Refusals are
 * logged at most once per interval without the secrets.
 */
@Slf4j
@RequiredArgsConstructor
public class SubscriptionSecretsUnsealing {

    static final String ERROR_SECRETS_NOT_SEALED     = "The secrets of the subscription are not sealed. Seal them with sapl secrets seal for the key of this node.";
    static final String ERROR_SECRETS_NOT_UNSEALABLE = "The secrets of the subscription cannot be unsealed with the keys of this node.";
    static final String WARN_SECRETS_REFUSED         = "Refused the secrets of a subscription: {}";

    private static final Duration REFUSAL_LOG_INTERVAL = Duration.ofSeconds(10);

    private final Keyring           keyring;
    private final boolean           usePlaintextSubscriptionSecrets;
    private final RateLimitedLogger refusalLog = new RateLimitedLogger(log, REFUSAL_LOG_INTERVAL);

    /**
     * Prepares the subscription for the PDP.
     *
     * @param subscription the subscription as it arrived
     * @return the subscription with its secrets unsealed, or the original
     * subscription in plaintext mode or when it has no secrets
     * @throws SubscriptionSecretsException if any secret fails to unseal in
     * sealed mode
     */
    public AuthorizationSubscription unseal(AuthorizationSubscription subscription)
            throws SubscriptionSecretsException {
        if (usePlaintextSubscriptionSecrets || subscription.secrets().isEmpty()) {
            return subscription;
        }
        try {
            return unsealed(subscription);
        } catch (SubscriptionSecretsException e) {
            refusalLog.warn(WARN_SECRETS_REFUSED, e.getMessage());
            throw e;
        }
    }

    /**
     * Prepares all subscriptions for the PDP. One refused subscription
     * refuses all of them.
     *
     * @param subscriptions the subscriptions as they arrived
     * @return the subscriptions with unsealed secrets, or the originals in plaintext mode
     * @throws SubscriptionSecretsException if the secrets of one subscription are
     * refused
     */
    public MultiAuthorizationSubscription unseal(MultiAuthorizationSubscription subscriptions)
            throws SubscriptionSecretsException {
        if (usePlaintextSubscriptionSecrets) {
            return subscriptions;
        }
        val unsealed = new MultiAuthorizationSubscription();
        for (val subscription : subscriptions) {
            unsealed.addSubscription(subscription.subscriptionId(), unseal(subscription.subscription()));
        }
        return unsealed;
    }

    private AuthorizationSubscription unsealed(AuthorizationSubscription subscription)
            throws SubscriptionSecretsException {
        val secrets = subscription.secrets().expose();
        if (!ValueSealer.hasSealedShape(secrets)) {
            throw new SubscriptionSecretsException(ERROR_SECRETS_NOT_SEALED);
        }
        try {
            return new AuthorizationSubscription(subscription.subject(), subscription.action(), subscription.resource(),
                    subscription.environment(), ValueSealer.unseal(keyring, secrets));
        } catch (SecretSealingException e) {
            throw new SubscriptionSecretsException(ERROR_SECRETS_NOT_UNSEALABLE, e);
        }
    }
}
