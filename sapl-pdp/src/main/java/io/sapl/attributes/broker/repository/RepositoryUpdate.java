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
package io.sapl.attributes.broker.repository;

import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ErrorValue;
import lombok.NonNull;

/**
 * What one transaction changed for an observation: the subscribed keys it
 * changed, with what they are bound to now. Or the notice that the repository
 * cannot tell its bindings any more.
 *
 * @param sequence the number of the update within its observation, from one on
 * and without gaps
 * @param changed the subscribed keys the transaction changed. Empty when the
 * repository is unavailable.
 * @param unavailable why the repository cannot tell its bindings, or
 * {@code null}. Every subscribed key has this failure as its value until an
 * update tells its binding again.
 */
public record RepositoryUpdate(
        long sequence,
        @NonNull Map<RepositoryKey, BindingStatus> changed,
        @Nullable ErrorValue unavailable) {

    /**
     * Keeps the changes in an immutable map.
     *
     * @param sequence the number of the update
     * @param changed the subscribed keys the transaction changed
     * @param unavailable why the repository is unavailable, or {@code null}
     */
    public RepositoryUpdate {
        changed = Map.copyOf(changed);
    }
}
