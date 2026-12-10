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
import java.util.Set;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import lombok.NonNull;

/**
 * An attribute repository without instances where a multiplexer is asked
 * for. The name of an instance is not looked at.
 *
 * @param repository the repository
 */
record SingleAttributeRepository(@NonNull AttributeRepository repository) implements AttributeRepositoryMultiplexer {

    @Override
    public void registerListener(@NonNull Listener listener) {
        repository.registerListener((pdpId, changes) -> listener.onChange(null, pdpId, changes));
    }

    @Override
    public void subscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses, @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        repository.subscribe(pdpId, addresses, answer);
    }

    @Override
    public void unsubscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses) {
        repository.unsubscribe(pdpId, addresses);
    }
}
