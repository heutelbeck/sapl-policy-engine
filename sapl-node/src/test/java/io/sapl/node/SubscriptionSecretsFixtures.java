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

import java.util.List;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.secrets.Keyring;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.experimental.UtilityClass;

/**
 * A key of the node, secrets of a client in clear text and sealed for that
 * key, and the ways a node treats them.
 */
@UtilityClass
public class SubscriptionSecretsFixtures {

    /** The value of the credential in {@link #SECRETS}. */
    public static final String TOKEN = "Bearer weather-token";

    /** The X25519 key of the node. */
    public static final OctetKeyPair NODE_KEY = SecretSealing.generateRecipientKey();

    /** Secrets of a client in clear text. */
    public static final ObjectValue SECRETS = ObjectValue.builder().put("http",
            ObjectValue.builder().put("weather", ObjectValue.builder()
                    .put("headers", ObjectValue.builder().put("Authorization", Value.of(TOKEN)).build()).build())
                    .build())
            .build();

    /** The node as configured by default: it has no keys and refuses secrets in clear text. */
    public static final SubscriptionSecretsUnsealing NODE_WITHOUT_KEYS = new SubscriptionSecretsUnsealing(
            Keyring.of(List.of()), false);

    /** A node that holds {@link #NODE_KEY} and refuses secrets in clear text. */
    public static final SubscriptionSecretsUnsealing NODE_WITH_KEY = new SubscriptionSecretsUnsealing(
            Keyring.of(NODE_KEY), false);

    /**
     * {@link #SECRETS} sealed for {@link #NODE_KEY}.
     *
     * @return the sealed secrets
     */
    public static ObjectValue sealedSecrets() {
        return ValueSealer.seal(NODE_KEY.toPublicJWK(), SECRETS);
    }

    /**
     * A subscription of alice to read the forecast with the given secrets.
     *
     * @param secrets the secrets of the subscription
     * @return the subscription
     */
    public static AuthorizationSubscription subscriptionWith(ObjectValue secrets) {
        return new AuthorizationSubscription(Value.of("alice"), Value.of("read"), Value.of("forecast"), Value.UNDEFINED,
                secrets);
    }
}
