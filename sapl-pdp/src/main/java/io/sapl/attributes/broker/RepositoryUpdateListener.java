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

import io.sapl.attributes.broker.repository.RepositoryUpdate;

/**
 * The one listener of an {@link AttributeRepository}: the attribute broker. It is
 * told one update for every transaction that changes a subscribed key.
 *
 * @since 5.0.0
 */
@FunctionalInterface
public interface RepositoryUpdateListener {

    /**
     * One transaction has changed subscribed keys, or the repository cannot tell
     * its bindings any more.
     *
     * @param update what the transaction changed, with its number
     */
    void onRepositoryUpdate(RepositoryUpdate update);
}
