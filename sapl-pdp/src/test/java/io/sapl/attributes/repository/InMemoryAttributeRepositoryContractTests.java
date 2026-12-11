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

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;

/**
 * The repository that keeps its values in memory against the guarantees of
 * the interface. It is the repository of every application of a test, so
 * its one listener tells the listeners of all of them.
 */
@DisplayName("In-memory attribute repository against the contract of the interface")
class InMemoryAttributeRepositoryContractTests
        extends AttributeRepositoryInterfaceContractTests<InMemoryAttributeRepository> {

    private final List<RepositoryListener> listeners = new CopyOnWriteArrayList<>();

    private @Nullable InMemoryAttributeRepository repository;

    @Override
    protected InMemoryAttributeRepository repositoryOfNewApplication(RepositoryListener listener, int capacity,
            int maxValueBytes) {
        listeners.add(listener);
        if (repository == null) {
            repository = new InMemoryAttributeRepository(capacity, maxValueBytes);
            repository.registerListener((pdpId, changes) -> listeners.forEach(each -> each.onChange(pdpId, changes)));
        }
        return repository;
    }

    @Override
    protected void removeWhatTheTestLeft() {
        // The values end with the repository, which the contract closed.
    }
}
