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
 * Configures how the node handles subscription secrets.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
class SubscriptionSecretsConfiguration {

    static final String WARN_PLAINTEXT_SUBSCRIPTION_SECRETS = "The node passes subscription secrets to policy information points unchanged because io.sapl.node.usePlaintextSubscriptionSecrets is enabled. Only TLS protects them in transit. Seal the secrets with sapl secrets seal and disable this option.";

    @Bean
    SubscriptionSecretsUnsealing subscriptionSecretsUnsealing(SecretsKeyringConfiguration keys,
            SaplNodeProperties properties) {
        if (properties.isUsePlaintextSubscriptionSecrets()) {
            log.warn(WARN_PLAINTEXT_SUBSCRIPTION_SECRETS);
        }
        return new SubscriptionSecretsUnsealing(keys.keyring(), properties.isUsePlaintextSubscriptionSecrets());
    }
}
