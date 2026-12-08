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
 * Unseals the secrets of authorization subscriptions as they arrive at the
 * node, before they reach the PDP. Sealed secrets must be sealed completely,
 * every value an {@code ENC[...]} token for a key of the node. Secrets in
 * clear text pass only where the node allows them explicitly. Refused secrets
 * are logged for the operator, at most once per interval and without the
 * secrets.
 */
@Slf4j
@RequiredArgsConstructor
public class SubscriptionSecretsUnsealing {

    static final String ERROR_SECRETS_NOT_SEALED     = "The secrets of the subscription are not sealed. Seal them with sapl secrets seal for the key of this node.";
    static final String ERROR_SECRETS_NOT_UNSEALABLE = "The secrets of the subscription cannot be unsealed with the keys of this node.";
    static final String ERROR_SECRETS_PARTLY_SEALED  = "The secrets of the subscription are partly sealed. Seal all of their values.";
    static final String WARN_SECRETS_REFUSED         = "Refused the secrets of a subscription: {}";

    private static final Duration REFUSAL_LOG_INTERVAL = Duration.ofSeconds(10);

    private final Keyring           keyring;
    private final boolean           allowUnsealed;
    private final RateLimitedLogger refusalLog = new RateLimitedLogger(log, REFUSAL_LOG_INTERVAL);

    /**
     * The subscription with its secrets unsealed.
     *
     * @param subscription the subscription as it arrived
     * @return the subscription with unsealed secrets, or the subscription itself
     * if it has no sealed secrets
     * @throws SubscriptionSecretsException if the secrets are partly sealed,
     * cannot be unsealed, or are in clear text where the node does not allow it
     */
    public AuthorizationSubscription unseal(AuthorizationSubscription subscription)
            throws SubscriptionSecretsException {
        try {
            return unsealed(subscription);
        } catch (SubscriptionSecretsException e) {
            refusalLog.warn(WARN_SECRETS_REFUSED, e.getMessage());
            throw e;
        }
    }

    /**
     * The subscriptions with the secrets of each unsealed. One refused
     * subscription refuses all of them.
     *
     * @param subscriptions the subscriptions as they arrived
     * @return the subscriptions with unsealed secrets
     * @throws SubscriptionSecretsException if the secrets of one subscription are
     * refused
     */
    public MultiAuthorizationSubscription unseal(MultiAuthorizationSubscription subscriptions)
            throws SubscriptionSecretsException {
        val unsealed = new MultiAuthorizationSubscription();
        for (val subscription : subscriptions) {
            unsealed.addSubscription(subscription.subscriptionId(), unseal(subscription.subscription()));
        }
        return unsealed;
    }

    private AuthorizationSubscription unsealed(AuthorizationSubscription subscription)
            throws SubscriptionSecretsException {
        val secrets = subscription.secrets().expose();
        if (secrets.isEmpty()) {
            return subscription;
        }
        try {
            if (ValueSealer.hasSealedShape(secrets)) {
                return new AuthorizationSubscription(subscription.subject(), subscription.action(),
                        subscription.resource(), subscription.environment(), ValueSealer.unseal(keyring, secrets));
            }
            if (ValueSealer.recipientKeyIdOf(secrets).isPresent()) {
                throw new SubscriptionSecretsException(ERROR_SECRETS_PARTLY_SEALED);
            }
        } catch (SecretSealingException e) {
            throw new SubscriptionSecretsException(ERROR_SECRETS_NOT_UNSEALABLE, e);
        }
        if (!allowUnsealed) {
            throw new SubscriptionSecretsException(ERROR_SECRETS_NOT_SEALED);
        }
        return subscription;
    }
}
