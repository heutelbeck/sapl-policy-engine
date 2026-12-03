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
package io.sapl.attributes.broker.pip;

import org.jspecify.annotations.Nullable;

/**
 * What feeds an {@link AttributeSubscription}. It has exactly one source at a
 * time, and the broker changes it when PIPs are loaded, swapped or unloaded.
 * <ul>
 * <li>{@link PipSource}: the attribute finder of a PIP serves the invocation.</li>
 * <li>{@link RepositorySource}: no PIP serves it, and the attribute repository
 * does.</li>
 * <li>{@link NoSource}: nothing serves it. The attribute subscription holds a
 * fixed value, UNDEFINED or the error that kept a source from being attached.</li>
 * </ul>
 * A source is started and closed outside the broker lock.
 */
sealed interface Source permits PipSource, RepositorySource, NoSource {

    /**
     * Returns the specification of the attribute finder, or {@code null} when the
     * source is not a PIP.
     */
    @Nullable
    default AttributeFinderSpecification specification() {
        return null;
    }

    /** Begins to deliver. Idempotent. */
    void start();

    /** Stops delivering and releases what the source holds. Idempotent. */
    void close();
}
