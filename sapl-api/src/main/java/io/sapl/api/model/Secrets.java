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

import lombok.EqualsAndHashCode;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * Named secrets for policy information points, such as credentials. Policies
 * never see them.
 * <p>
 * The printed form never shows a secret or its name. It only tells whether
 * there are any. The secrets are read with {@link #expose()}.
 */
@EqualsAndHashCode
@RequiredArgsConstructor
public final class Secrets {

    private static final String NO_SECRETS       = "NO SECRETS";
    private static final String SECRETS_REDACTED = "SECRETS REDACTED";

    /**
     * No secrets.
     */
    public static final Secrets NONE = new Secrets(Value.EMPTY_OBJECT);

    private final @NonNull ObjectValue secretsByName;

    /**
     * Tells whether there is no secret.
     *
     * @return true if there is no secret
     */
    public boolean isEmpty() {
        return secretsByName.isEmpty();
    }

    /**
     * The secrets by name, for the policy information point that needs them.
     *
     * @return the named secrets
     */
    public ObjectValue expose() {
        return secretsByName;
    }

    @Override
    public String toString() {
        return isEmpty() ? NO_SECRETS : SECRETS_REDACTED;
    }
}
