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

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.sapl.spring.pdp.embedded.SecretsKeyringConfiguration;
import lombok.extern.slf4j.Slf4j;

/**
 * Unseals the secrets of subscriptions with the keys that unseal the secrets
 * of the PDP configuration.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
class SubscriptionSecretsConfiguration {

    static final String WARN_UNSEALED_SUBSCRIPTION_SECRETS_ALLOWED = "Secrets of subscriptions are accepted in clear text (allow-unsealed-subscription-secrets). Only TLS protects them on the way to the node. Seal them with sapl secrets seal and turn this off.";

    @Bean
    SubscriptionSecretsUnsealing subscriptionSecretsUnsealing(SecretsKeyringConfiguration keys,
            SaplNodeProperties properties) {
        if (properties.isAllowUnsealedSubscriptionSecrets()) {
            log.warn(WARN_UNSEALED_SUBSCRIPTION_SECRETS_ALLOWED);
        }
        return new SubscriptionSecretsUnsealing(keys.keyring(), properties.isAllowUnsealedSubscriptionSecrets());
    }
}
