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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import lombok.experimental.UtilityClass;

/**
 * Decisions that hold a value a PIP or a function library inside the JVM
 * nested more deeply than any wire format takes.
 */
@UtilityClass
public class DeeplyNestedDecisionFixtures {

    /**
     * A PERMIT whose only obligation is nested more deeply than
     * {@link ValueJsonMarshaller#MAX_DEPTH} allows.
     *
     * @return the decision
     */
    public static AuthorizationDecision permitWithObligationDeeperThanTheWireFormats() {
        Value value = Value.of(1);
        for (int level = 0; level <= ValueJsonMarshaller.MAX_DEPTH; level++) {
            value = ObjectValue.builder().put("k", value).build();
        }
        return new AuthorizationDecision(Decision.PERMIT, new ArrayValue(List.of(value)), Value.EMPTY_ARRAY,
                Value.UNDEFINED);
    }
}
