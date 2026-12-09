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

import java.util.SequencedMap;

import io.sapl.api.model.Value;
import lombok.NonNull;

/**
 * Reads the attribute values an {@link AttributeRepository} holds, for example
 * to show or administer them. Values are changed only by publishing
 * transactions at the repository.
 * <p>
 * Unlike the repository, a reader blocks until it has read. A read reflects
 * the transactions applied before it.
 *
 * @since 5.0.0
 */
public interface AttributeRepositoryReader {

    /**
     * Reads the attribute value at an address of a PDP id.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @return the value present at the address, {@link AttributeValue#ABSENT}
     * if there is none, or {@link AttributeValue.Unavailable unavailable} if
     * the repository cannot read
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    AttributeValue get(@NonNull String pdpId, @NonNull AttributeAddress address);

    /**
     * Reads one page of the values of a PDP id whose addresses the filter
     * selects. The repository lists the values in an order of its own, which
     * stays the same while the values do not change, so the pages of the same
     * filter list every selected value once.
     *
     * @param pdpId the PDP id
     * @param filter selects the addresses, {@link AttributeFilter#ALL} for all
     * @param offset how many selected values of the order to skip, at least zero
     * @param limit how many values to list at most, at least one
     * @return the values of the page by address, in the order of the
     * repository (unmodifiable)
     * @throws IllegalArgumentException if the offset is negative or the limit
     * less than one
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * read
     */
    SequencedMap<AttributeAddress, Value> list(@NonNull String pdpId, @NonNull AttributeFilter filter, int offset,
            int limit);

    /**
     * Counts the values of a PDP id whose addresses the filter selects.
     *
     * @param pdpId the PDP id
     * @param filter selects the addresses, {@link AttributeFilter#ALL} for all
     * @return the number of selected addresses of the PDP id that hold a value
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * read
     */
    long count(@NonNull String pdpId, @NonNull AttributeFilter filter);
}
