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

import lombok.NonNull;

import static io.sapl.pdp.configuration.source.PdpIdValidator.requireValidPdpId;

/**
 * Operations on addresses of one PDP id that take effect together. The
 * operations are applied in their order, so a later operation on the same
 * address decides its attribute value. A transaction without operations
 * changes nothing.
 *
 * @param pdpId the PDP id the addresses of all operations hold in
 * @param operations the operations in the order they are applied (defensively
 * copied)
 *
 * @since 5.0.0
 */
public record Transaction(@NonNull String pdpId, @NonNull List<AttributeOperation> operations) {

    static final String ERROR_TOO_MANY_OPERATIONS = "A transaction must have at most %d operations, but has %d.";

    /**
     * The most operations of one transaction. A repository applies a
     * transaction as one job of its single worker, and a database writes it in
     * one statement, so a transaction without a bound holds up every other
     * caller. The Attribute API of SAPL Node limits a request in bytes with
     * {@code io.sapl.node.attribute-api.max-request-body-bytes}, not in
     * operations, so this bound is what limits the operations of one of its
     * requests.
     */
    public static final int MAX_OPERATIONS = 100_000;

    /**
     * @param pdpId the PDP id the addresses of all operations hold in
     * @param operations the operations in the order they are applied
     * @throws IllegalArgumentException if the PDP id is no valid PDP id or the
     * operations are more than {@link #MAX_OPERATIONS}
     * @throws NullPointerException if an operation is {@code null}
     */
    public Transaction {
        requireValidPdpId(pdpId);
        if (operations.size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException(ERROR_TOO_MANY_OPERATIONS.formatted(MAX_OPERATIONS, operations.size()));
        }
        operations = List.copyOf(operations);
    }

    /**
     * A transaction of the given operations.
     *
     * @param pdpId the PDP id the addresses of all operations hold in
     * @param operations the operations in the order they are applied
     * @return the transaction
     * @throws IllegalArgumentException if the PDP id is no valid PDP id or the
     * operations are more than {@link #MAX_OPERATIONS}
     */
    public static Transaction of(@NonNull String pdpId, @NonNull AttributeOperation... operations) {
        return new Transaction(pdpId, List.of(operations));
    }
}
