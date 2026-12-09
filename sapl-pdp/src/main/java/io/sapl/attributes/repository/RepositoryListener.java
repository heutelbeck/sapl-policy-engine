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
package io.sapl.attributes.repository;

import java.util.Map;

import lombok.NonNull;

/**
 * Receives the changes of the attribute values at subscribed addresses.
 * <p>
 * The repository guarantees:
 * <ul>
 * <li>Changes arrive in the order in which their transactions took effect.</li>
 * <li>Calls never overlap.</li>
 * <li>A transaction causes at most one call, and only if it changed the
 * attribute value at a subscribed address.</li>
 * <li>A call contains only subscribed addresses whose attribute value
 * changed.</li>
 * </ul>
 * The listener runs on the thread that applies the transactions. It must not
 * block for long or do large IO, because every later transaction waits for it.
 * An exception it throws is caught and logged, and the repository goes on.
 *
 * @since 5.0.0
 */
@FunctionalInterface
public interface RepositoryListener {

    /**
     * Called with the changes one transaction caused. A transaction changes
     * addresses of one PDP id, so every call belongs to one PDP id.
     *
     * @param pdpId the PDP id the changed addresses hold in
     * @param changes the new attribute value per changed subscribed address
     * (unmodifiable, never empty)
     */
    void onChange(@NonNull String pdpId, @NonNull Map<AttributeAddress, AttributeValue> changes);
}
