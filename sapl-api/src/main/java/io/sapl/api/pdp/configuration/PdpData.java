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
package io.sapl.api.pdp.configuration;

import static io.sapl.api.model.ReservedIdentifiers.RESERVED_IDENTIFIERS;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Secrets;
import lombok.val;

/**
 * The variables and secrets of a PDP configuration. The printed form never
 * shows a secret. A variable never has the empty name or the name of a
 * reserved identifier, because no policy could read it.
 *
 * @param variables the variables of the PDP configuration
 * @param secrets the secrets of the PDP configuration
 */
public record PdpData(ObjectValue variables, Secrets secrets) {

    static final String ERROR_VARIABLE_NAME_EMPTY = "A variable of a PDP configuration cannot have the empty name.";
    static final String ERROR_VARIABLE_NAME_RESERVED = "A variable of a PDP configuration cannot have the reserved name '%s'.";

    /**
     * Creates PDP data whose variables a policy can read by their names.
     *
     * @throws IllegalArgumentException if a variable has the empty name or a name
     * that a policy reads from the authorization subscription or the evaluation
     */
    public PdpData {
        for (val name : variables.keySet()) {
            if (name.isEmpty()) {
                throw new IllegalArgumentException(ERROR_VARIABLE_NAME_EMPTY);
            }
            if (RESERVED_IDENTIFIERS.contains(name)) {
                throw new IllegalArgumentException(ERROR_VARIABLE_NAME_RESERVED.formatted(name));
            }
        }
    }

    /**
     * Creates PDP data from the plain object of named secrets.
     *
     * @param variables the variables of the PDP configuration
     * @param secrets the secrets of the PDP configuration
     * @throws IllegalArgumentException if a variable has the empty name or a
     * reserved name
     */
    public PdpData(ObjectValue variables, ObjectValue secrets) {
        this(variables, new Secrets(secrets));
    }
}
