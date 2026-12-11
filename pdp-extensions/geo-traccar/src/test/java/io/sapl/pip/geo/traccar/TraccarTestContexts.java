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
package io.sapl.pip.geo.traccar;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

import static io.sapl.api.model.ValueJsonMarshaller.json;

/**
 * The context an attribute of the policy information point is read in: the
 * variable {@code traccar} of the PDP configuration and the secrets of
 * the PDP.
 */
@UtilityClass
class TraccarTestContexts {

    static AttributeAccessContext context(ObjectValue traccarConfig, ObjectValue pdpSecrets) {
        val variables = ObjectValue.builder().put(TraccarPolicyInformationPoint.VARIABLE_TRACCAR, traccarConfig)
                .build();
        return new AttributeAccessContext(variables, pdpSecrets, Value.EMPTY_OBJECT);
    }

    static AttributeAccessContext context(String traccarConfig, String pdpSecrets) {
        return context((ObjectValue) json(traccarConfig), (ObjectValue) json(pdpSecrets));
    }

    static AttributeAccessContext contextWithoutTraccarConfig(String pdpSecrets) {
        return new AttributeAccessContext(Value.EMPTY_OBJECT, (ObjectValue) json(pdpSecrets), Value.EMPTY_OBJECT);
    }

}
