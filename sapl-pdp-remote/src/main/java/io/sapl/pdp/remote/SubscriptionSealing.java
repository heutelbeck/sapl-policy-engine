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

import org.jspecify.annotations.Nullable;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.secrets.SecretSealingException;
import io.sapl.secrets.ValueSealer;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * Decides what a remote client does with the secrets of subscriptions before it
 * sends them. With a key it seals them to the public key of the PDP, so only
 * the PDP can read them. It never looks into the secrets and takes everything
 * in them as clear text. Without a key it refuses a subscription that holds
 * secrets, unless it was told to let them leave as given.
 */
@Slf4j
final class SubscriptionSealing {

    static final String ERROR_KEY_NOT_X25519       = "The key that seals the secrets of subscriptions must be an X25519 key.";
    static final String ERROR_KEY_NULL             = "The key that seals the secrets of subscriptions must not be null.";
    static final String ERROR_KEY_WITHOUT_ID       = "The key that seals the secrets of subscriptions must name a key id, so the PDP finds its private key.";
    static final String ERROR_SECRETS_NOT_SEALABLE = "The secrets of the subscription cannot be sealed, so it is not sent: %s";
    static final String ERROR_SECRETS_WITHOUT_KEY  = "The subscription holds secrets, but the client has no key to seal them, so it is not sent. Set the public key of the PDP with sealSecretsWith, or explicitly accept the risk with allowUnsealedSubscriptionSecrets().";

    static final String WARN_UNSEALED_SECRETS_ON_PROTECTED_CONNECTION   = "The secrets of subscriptions leave this client unsealed because allowUnsealedSubscriptionSecrets() is set and no key seals them. The connection protects them on the way, but every party that ends TLS before the PDP, such as a proxy or a load balancer, and every log on that way can read them. Seal them to the public key of the PDP with sealSecretsWith.";
    static final String WARN_UNSEALED_SECRETS_ON_UNPROTECTED_CONNECTION = "The secrets of subscriptions leave this client unsealed because allowUnsealedSubscriptionSecrets() is set and no key seals them. The connection is not protected by TLS, so everyone on the network path can read them. Seal them to the public key of the PDP with sealSecretsWith.";

    static final SubscriptionSealing REFUSING_SECRETS = new SubscriptionSealing(null, false);

    private static final SubscriptionSealing LEAVING_SECRETS_UNSEALED = new SubscriptionSealing(null, true);

    private final @Nullable OctetKeyPair recipientPublicKey;
    private final boolean                secretsMayLeaveUnsealed;

    private SubscriptionSealing(@Nullable OctetKeyPair recipientPublicKey, boolean secretsMayLeaveUnsealed) {
        this.recipientPublicKey      = recipientPublicKey;
        this.secretsMayLeaveUnsealed = secretsMayLeaveUnsealed;
    }

    /**
     * Seals to the public part of the key.
     *
     * @param recipientKey the X25519 key of the PDP, with a key id
     * @return the sealing
     * @throws IllegalArgumentException if the key is null, not X25519 or names no
     * key id
     */
    static SubscriptionSealing to(@Nullable OctetKeyPair recipientKey) {
        if (recipientKey == null) {
            throw new IllegalArgumentException(ERROR_KEY_NULL);
        }
        if (!Curve.X25519.equals(recipientKey.getCurve())) {
            throw new IllegalArgumentException(ERROR_KEY_NOT_X25519);
        }
        val keyId = recipientKey.getKeyID();
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException(ERROR_KEY_WITHOUT_ID);
        }
        return new SubscriptionSealing(recipientKey.toPublicJWK(), false);
    }

    /**
     * Lets secrets leave as given if no key seals them, and warns about who can
     * read them on the connection of the client. A sealing with a key stays as
     * it is and does not warn.
     *
     * @param connectionProtected whether the connection to the PDP is protected,
     * by TLS or because it never leaves the host
     * @return the sealing of the client
     */
    SubscriptionSealing orLeavingSecretsUnsealed(boolean connectionProtected) {
        if (recipientPublicKey != null) {
            return this;
        }
        if (connectionProtected) {
            log.warn(WARN_UNSEALED_SECRETS_ON_PROTECTED_CONNECTION);
        } else {
            log.warn(WARN_UNSEALED_SECRETS_ON_UNPROTECTED_CONNECTION);
        }
        return LEAVING_SECRETS_UNSEALED;
    }

    /**
     * Seals the secrets of a subscription. Called before the request is sent, so
     * secrets that cannot be sealed or must not leave unsealed fail the call
     * itself and never reach the connection or its retries.
     *
     * @param subscription the subscription
     * @return the subscription as it is sent
     * @throws IllegalArgumentException if the secrets cannot be sealed
     * @throws UnsealedSubscriptionSecretsException if the subscription holds secrets and there is
     * no key to seal them, unless secrets may leave unsealed
     */
    AuthorizationSubscription seal(AuthorizationSubscription subscription) {
        val secrets = subscription.secrets().expose();
        if (secrets.isEmpty()) {
            return subscription;
        }
        if (recipientPublicKey == null) {
            if (secretsMayLeaveUnsealed) {
                return subscription;
            }
            throw new UnsealedSubscriptionSecretsException(ERROR_SECRETS_WITHOUT_KEY);
        }
        try {
            return new AuthorizationSubscription(subscription.subject(), subscription.action(), subscription.resource(),
                    subscription.environment(), ValueSealer.seal(recipientPublicKey, secrets));
        } catch (SecretSealingException e) {
            throw new IllegalArgumentException(ERROR_SECRETS_NOT_SEALABLE.formatted(e.getMessage()), e);
        }
    }

    /**
     * Seals the secrets of every subscription of a multi-subscription.
     *
     * @param subscriptions the multi-subscription
     * @return the multi-subscription as it is sent
     * @throws IllegalArgumentException if the secrets of a subscription cannot be
     * sealed
     * @throws UnsealedSubscriptionSecretsException if a subscription holds secrets and there is
     * no key to seal them, unless secrets may leave unsealed
     */
    MultiAuthorizationSubscription seal(MultiAuthorizationSubscription subscriptions) {
        if (recipientPublicKey == null && secretsMayLeaveUnsealed) {
            return subscriptions;
        }
        val sealed = new MultiAuthorizationSubscription();
        for (val subscription : subscriptions) {
            sealed.addSubscription(subscription.subscriptionId(), seal(subscription.subscription()));
        }
        return sealed;
    }
}
