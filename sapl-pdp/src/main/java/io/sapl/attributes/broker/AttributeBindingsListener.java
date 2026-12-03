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
package io.sapl.attributes.broker;

import io.sapl.api.attributes.AttributeFinderInvocation;

import io.sapl.api.model.AttributeBinding;

import java.util.Map;
import java.util.Set;

/**
 * The listener of one subscriber of an {@link AttributeBroker}. The broker
 * calls it for every notification with the attribute bindings it captured for
 * that notification.
 *
 * @since 5.0.0
 */
@FunctionalInterface
public interface AttributeBindingsListener {

    /**
     * Evaluates with the attribute bindings of one notification.
     *
     * @param attributeBindings the immutable attribute bindings captured for
     * this notification, by invocation. An unbound attribute dependency is
     * absent
     * @return the complete, non-empty set of attribute dependencies from now on
     */
    Set<AttributeFinderInvocation> onAttributeBindings(
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings);
}
