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

import static io.sapl.api.model.ValueJsonMarshaller.isJsonCompatible;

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
 * Seals all subscription secrets to the public key of the PDP or sends
 * them unchanged in plaintext mode. Without either setting the client
 * refuses requests that contain secrets.
 */
@Slf4j
final class SubscriptionSealing {

    static final String ERROR_KEY_NOT_X25519         = "The key that seals the secrets of subscriptions must be an X25519 key.";
    static final String ERROR_KEY_NULL               = "The key that seals the secrets of subscriptions must not be null.";
    static final String ERROR_KEY_WITHOUT_ID         = "The key that seals the secrets of subscriptions must name a key id, so the PDP finds its private key.";
    static final String ERROR_SEALING_WITH_PLAINTEXT = "The client cannot use sealSecretsWith(key) and usePlaintextSubscriptionSecrets() together. Choose one option.";
    static final String ERROR_SECRETS_INVALID        = "Subscription secrets must be JSON values within the nesting limit.";
    static final String ERROR_SECRETS_NOT_SEALABLE   = "The secrets of the subscription cannot be sealed, so it is not sent: %s";
    static final String ERROR_SECRETS_WITHOUT_KEY    = "The client refused to send subscription secrets. Set the public key of the PDP with sealSecretsWith(key) or send the secrets unchanged with usePlaintextSubscriptionSecrets().";

    static final String WARN_PLAINTEXT_SECRETS_ON_PROTECTED_CONNECTION   = "The client sends subscription secrets unchanged because usePlaintextSubscriptionSecrets() is set. The connection protects them on the way, but every party that ends TLS before the PDP, such as a proxy or a load balancer, and every log on that way can read them. Seal them to the public key of the PDP with sealSecretsWith.";
    static final String WARN_PLAINTEXT_SECRETS_ON_UNPROTECTED_CONNECTION = "The client sends subscription secrets unchanged because usePlaintextSubscriptionSecrets() is set. The connection is not protected by TLS, so everyone on the network path can read them. Seal them to the public key of the PDP with sealSecretsWith.";

    static final SubscriptionSealing REFUSING_SECRETS = new SubscriptionSealing(null, false);

    private static final SubscriptionSealing PLAINTEXT_SECRETS = new SubscriptionSealing(null, true);

    private final @Nullable OctetKeyPair recipientPublicKey;
    private final boolean                usePlaintextSubscriptionSecrets;

    private SubscriptionSealing(@Nullable OctetKeyPair recipientPublicKey, boolean usePlaintextSubscriptionSecrets) {
        this.recipientPublicKey              = recipientPublicKey;
        this.usePlaintextSubscriptionSecrets = usePlaintextSubscriptionSecrets;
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
     * Selects plaintext mode and warns about who can read the secrets.
     *
     * @param connectionProtected whether TLS or a local socket protects the connection
     * @return the plaintext mode
     * @throws IllegalStateException if a sealing key is configured
     */
    SubscriptionSealing withPlaintextSubscriptionSecrets(boolean connectionProtected) {
        if (recipientPublicKey != null) {
            throw new IllegalStateException(ERROR_SEALING_WITH_PLAINTEXT);
        }
        if (connectionProtected) {
            log.warn(WARN_PLAINTEXT_SECRETS_ON_PROTECTED_CONNECTION);
        } else {
            log.warn(WARN_PLAINTEXT_SECRETS_ON_UNPROTECTED_CONNECTION);
        }
        return PLAINTEXT_SECRETS;
    }

    /**
     * Prepares subscription secrets before the request reaches the connection
     * or its retries.
     *
     * @param subscription the subscription
     * @return the subscription as it is sent
     * @throws IllegalArgumentException if the secrets cannot be sealed
     * @throws UnsealedSubscriptionSecretsException if the subscription holds
     * secrets and neither a sealing key nor plaintext mode is configured
     */
    AuthorizationSubscription seal(AuthorizationSubscription subscription) {
        if (usePlaintextSubscriptionSecrets || subscription.secrets().isEmpty()) {
            return subscription;
        }
        if (recipientPublicKey == null) {
            throw new UnsealedSubscriptionSecretsException(ERROR_SECRETS_WITHOUT_KEY);
        }
        if (!isJsonCompatible(subscription.secrets().expose())) {
            throw new IllegalArgumentException(ERROR_SECRETS_INVALID);
        }
        try {
            return new AuthorizationSubscription(subscription.subject(), subscription.action(), subscription.resource(),
                    subscription.environment(), ValueSealer.seal(recipientPublicKey, subscription.secrets().expose()));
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
     * @throws UnsealedSubscriptionSecretsException if a subscription holds
     * secrets and neither a sealing key nor plaintext mode is configured
     */
    MultiAuthorizationSubscription seal(MultiAuthorizationSubscription subscriptions) {
        val sealed = new MultiAuthorizationSubscription();
        for (val subscription : subscriptions) {
            sealed.addSubscription(subscription.subscriptionId(), seal(subscription.subscription()));
        }
        return sealed;
    }
}
