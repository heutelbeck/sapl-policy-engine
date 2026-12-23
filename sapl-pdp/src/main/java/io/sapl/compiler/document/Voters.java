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
package io.sapl.compiler.document;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.HashMap;
import java.util.Map;

/**
 * Helpers for the trace of a vote.
 */
@UtilityClass
public class Voters {

    /**
     * The attribute bindings an evaluation read: those of the attribute broker
     * for its attribute dependencies. This is what the trace of a decision
     * shows.
     *
     * @param result the result of the evaluation
     * @param attributeBindings the attribute bindings of the attribute broker
     * @return the attribute bindings to show for the evaluation
     */
    public static Map<AttributeFinderInvocation, AttributeBinding> readAttributeBindings(VoteResult result,
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        val attributeDependencies = result.attributeDependencies();
        val read                  = new HashMap<AttributeFinderInvocation, AttributeBinding>(
                attributeDependencies.size());
        for (val invocation : attributeDependencies.invocations()) {
            val binding = attributeBindings.get(invocation);
            if (binding != null) {
                read.put(invocation, binding);
            }
        }
        return read;
    }
}
