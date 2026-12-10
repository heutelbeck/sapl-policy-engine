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
 * Lets the attribute broker read from attribute repository instances by
 * their name. An attribute repository that has several instances implements
 * this interface as well. A subscription then names the instance it reads
 * from, and a change names the instance it comes from. The same address under
 * the same PDP id in two instances is two attribute values.
 * <p>
 * The instance of a name answers and reports as
 * {@link AttributeRepository#subscribe} and {@link RepositoryListener}
 * promise. Nothing is promised about the order between two instances. A
 * subscription that names no instance of the repository, or one the PDP id
 * must not use, is answered with every address
 * {@link AttributeValue.Unavailable unavailable}.
 *
 * @since 5.0.0
 */
public interface AttributeRepositoryMultiplexer {

    /**
     * @param repository an attribute repository
     * @return the repository itself if it has instances, else a multiplexer
     * that reads every subscription from the repository, whatever instance it
     * names, and reports its changes without the name of an instance
     */
    static AttributeRepositoryMultiplexer of(@NonNull AttributeRepository repository) {
        if (repository instanceof AttributeRepositoryMultiplexer multiplexer) {
            return multiplexer;
        }
        return new SingleAttributeRepository(repository);
    }

    /**
     * Registers the one listener of the instances. It is registered before
     * the first subscription.
     *
     * @param listener receives the changes of every instance
     * @throws IllegalStateException if a listener is already registered
     */
    void registerListener(@NonNull Listener listener);

    /**
     * Subscribes addresses of one PDP id at an instance and tells their
     * attribute values there.
     *
     * @param attributeRepository the name of the attribute repository
     * instance, or {@code null} if the subscription names none
     * @param pdpId the PDP id the addresses hold in
     * @param addresses the addresses
     * @param answer receives the attribute value per given address once
     * (unmodifiable)
     * @throws IllegalStateException if no listener is registered
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    void subscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses, @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer);

    /**
     * Unsubscribes addresses of one PDP id at an instance once.
     *
     * @param attributeRepository the name of the attribute repository
     * instance, or {@code null} if the subscription named none
     * @param pdpId the PDP id the addresses hold in
     * @param addresses the addresses
     * @throws IllegalStateException if no listener is registered
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    void unsubscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses);

    /**
     * Receives the changes of the attribute values at the addresses
     * subscribed at the instances.
     */
    @FunctionalInterface
    interface Listener {

        /**
         * Called with the changes one transaction caused in one instance.
         *
         * @param attributeRepository the name of the attribute repository
         * instance the changes come from, or {@code null} for a repository
         * without instances
         * @param pdpId the PDP id the changed addresses hold in
         * @param changes the new attribute value per changed subscribed
         * address (unmodifiable)
         */
        void onChange(@Nullable String attributeRepository, @NonNull String pdpId,
                @NonNull Map<AttributeAddress, AttributeValue> changes);
    }
}
