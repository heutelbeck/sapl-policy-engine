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
import lombok.val;

/**
 * Named secrets for policy information points, such as credentials. Policies
 * never see them.
 * <p>
 * The printed form shows the names and the nesting of the secrets and never a
 * value: every value, also a sealed one, is {@value #REDACTED_TEXT}. The secrets
 * are read with {@link #expose()}.
 */
@EqualsAndHashCode
@RequiredArgsConstructor
public final class Secrets {

    /**
     * What stands for every value in the redacted form.
     */
    public static final String REDACTED_TEXT = "REDACTED";

    /**
     * No secrets.
     */
    public static final Secrets NONE = new Secrets(Value.EMPTY_OBJECT);

    private static final Value REDACTED_VALUE = Value.of(REDACTED_TEXT);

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

    /**
     * The secrets for logs and audits: their names and nesting with every value
     * replaced by {@value #REDACTED_TEXT}.
     *
     * @return the redacted secrets
     */
    public ObjectValue redacted() {
        return redactedObject(secretsByName);
    }

    @Override
    public String toString() {
        return redacted().toString();
    }

    private static ObjectValue redactedObject(ObjectValue object) {
        val redacted = ObjectValue.builder();
        object.forEach((name, value) -> redacted.put(name, redactedValue(value)));
        return redacted.build();
    }

    private static Value redactedValue(Value value) {
        return switch (value) {
        case ObjectValue object -> redactedObject(object);
        case ArrayValue array   -> {
            val redacted = ArrayValue.builder();
            array.forEach(element -> redacted.add(redactedValue(element)));
            yield redacted.build();
        }
        default                 -> REDACTED_VALUE;
        };
    }
}
