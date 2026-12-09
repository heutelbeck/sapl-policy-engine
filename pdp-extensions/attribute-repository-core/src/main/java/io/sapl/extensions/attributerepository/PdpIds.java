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
package io.sapl.extensions.attributerepository;

import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * The PDP ids that may use an attribute repository instance, compared
 * exactly. Without either list every PDP id may use it.
 *
 * @param allow the only PDP ids that may use the instance, or {@code null}
 * @param deny the PDP ids that may not use the instance, or {@code null}
 * @since 5.0.0
 */
public record PdpIds(@Nullable Set<String> allow, @Nullable Set<String> deny) {

    /** Every PDP id may use the instance. */
    public static final PdpIds ALL = new PdpIds(null, null);

    /**
     * Copies the lists.
     */
    public PdpIds {
        allow = allow == null ? null : Set.copyOf(allow);
        deny  = deny == null ? null : Set.copyOf(deny);
    }

    /**
     * @param pdpId a PDP id
     * @return whether the PDP id may use the instance
     */
    public boolean allows(String pdpId) {
        if (allow != null) {
            return allow.contains(pdpId);
        }
        return deny == null || !deny.contains(pdpId);
    }
}
