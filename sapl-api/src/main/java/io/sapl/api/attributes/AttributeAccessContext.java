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
package io.sapl.api.attributes;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Secrets;
import lombok.NonNull;

/**
 * What a policy information point may use besides the arguments of an
 * attribute: the variables of the PDP configuration and the secrets of the PDP
 * and of the authorization subscription. The printed form never shows a
 * secret.
 *
 * @param variables the variables of the PDP configuration
 * @param pdpSecrets the secrets of the PDP configuration
 * @param subscriptionSecrets the secrets of the authorization subscription
 */
public record AttributeAccessContext(
        @NonNull ObjectValue variables,
        @NonNull Secrets pdpSecrets,
        @NonNull Secrets subscriptionSecrets) {

    /**
     * Creates a context from the plain objects of named secrets.
     *
     * @param variables the variables of the PDP configuration
     * @param pdpSecrets the secrets of the PDP configuration
     * @param subscriptionSecrets the secrets of the authorization subscription
     */
    public AttributeAccessContext(@NonNull ObjectValue variables,
            @NonNull ObjectValue pdpSecrets,
            @NonNull ObjectValue subscriptionSecrets) {
        this(variables, new Secrets(pdpSecrets), new Secrets(subscriptionSecrets));
    }
}
