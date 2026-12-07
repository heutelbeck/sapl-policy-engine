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
import lombok.val;

/**
 * Seals the secrets of subscriptions to the public key of the PDP before a
 * remote client sends them, so only the PDP can read them. Secrets that already
 * hold a sealed value are sent as given. If only some of their values are
 * sealed, the PDP refuses them.
 */
final class SubscriptionSealing {

    static final String ERROR_KEY_NOT_X25519       = "The key that seals the secrets of subscriptions must be an X25519 key.";
    static final String ERROR_KEY_NULL             = "The key that seals the secrets of subscriptions must not be null.";
    static final String ERROR_KEY_WITHOUT_ID       = "The key that seals the secrets of subscriptions must name a key id, so the PDP finds its private key.";
    static final String ERROR_SECRETS_NOT_SEALABLE = "The secrets of the subscription cannot be sealed, so it is not sent: %s";

    static final SubscriptionSealing NONE = new SubscriptionSealing(null);

    private final @Nullable OctetKeyPair recipientPublicKey;

    private SubscriptionSealing(@Nullable OctetKeyPair recipientPublicKey) {
        this.recipientPublicKey = recipientPublicKey;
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
        return new SubscriptionSealing(recipientKey.toPublicJWK());
    }

    /**
     * Seals the secrets of a subscription. Called before the request is sent, so
     * secrets that cannot be sealed fail the call itself and never reach the
     * connection or its retries.
     *
     * @param subscription the subscription
     * @return the subscription with sealed secrets
     * @throws IllegalArgumentException if the secrets cannot be sealed
     */
    AuthorizationSubscription seal(AuthorizationSubscription subscription) {
        val secrets = subscription.secrets().expose();
        if (recipientPublicKey == null || secrets.isEmpty() || ValueSealer.recipientKeyIdOf(secrets).isPresent()) {
            return subscription;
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
     * @return the multi-subscription with sealed secrets
     * @throws IllegalArgumentException if the secrets of a subscription cannot be
     * sealed
     */
    MultiAuthorizationSubscription seal(MultiAuthorizationSubscription subscriptions) {
        if (recipientPublicKey == null) {
            return subscriptions;
        }
        val sealed = new MultiAuthorizationSubscription();
        for (val subscription : subscriptions) {
            sealed.addSubscription(subscription.subscriptionId(), seal(subscription.subscription()));
        }
        return sealed;
    }
}
