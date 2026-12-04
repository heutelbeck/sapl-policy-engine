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
import lombok.val;

/**
 * Operations on addresses of one PDP id that take effect together. The
 * operations are applied in their order, so a later operation on the same
 * address decides its attribute value. A transaction without operations
 * changes nothing.
 *
 * @param operations the operations in the order they are applied (defensively
 * copied)
 *
 * @since 5.0.0
 */
public record Transaction(@NonNull List<AttributeOperation> operations) {

    static final String ERROR_SEVERAL_PDP_IDS = "All operations of a transaction must belong to one PDP id.";

    /**
     * @param operations the operations in the order they are applied
     * @throws IllegalArgumentException if the operations belong to several PDP
     * ids
     * @throws NullPointerException if an operation is {@code null}
     */
    public Transaction {
        operations = List.copyOf(operations);
        if (!operations.isEmpty()) {
            val pdpId = operations.getFirst().address().pdpId();
            for (val operation : operations) {
                if (!pdpId.equals(operation.address().pdpId())) {
                    throw new IllegalArgumentException(ERROR_SEVERAL_PDP_IDS);
                }
            }
        }
    }

    /**
     * A transaction of the given operations.
     *
     * @param operations the operations in the order they are applied
     * @return the transaction
     * @throws IllegalArgumentException if the operations belong to several PDP
     * ids
     */
    public static Transaction of(@NonNull AttributeOperation... operations) {
        return new Transaction(List.of(operations));
    }
}
