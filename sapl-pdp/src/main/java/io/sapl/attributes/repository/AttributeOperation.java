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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.NonNull;

/**
 * One operation of a {@link Transaction}: it puts a value at an address or
 * removes the value at an address.
 *
 * @since 5.0.0
 */
public sealed interface AttributeOperation {

    /**
     * Returns the address whose attribute value the operation changes.
     *
     * @return the address
     */
    AttributeAddress address();

    /**
     * Puts a value at an address. The value the address had before ends, also
     * when it is equal. An error is no attribute value: neither the value, the
     * entity nor an argument of a put is one.
     *
     * @param address the address that gets the value
     * @param value the value a policy sees, including SAPL null and an explicit
     * UNDEFINED
     * @param timeToLive how long the value lives
     */
    record Put(@NonNull AttributeAddress address, @NonNull Value value, @NonNull TimeToLive timeToLive)
            implements AttributeOperation {

        static final String ERROR_ERROR_VALUE = "An error is no attribute value, so it can be neither the entity, an argument nor the value of a put.";

        /**
         * Checks that the put holds no error.
         *
         * @throws IllegalArgumentException if the value, the entity or an argument
         * is an error
         */
        public Put {
            if (value instanceof ErrorValue || address.entity() instanceof ErrorValue
                    || address.arguments().stream().anyMatch(ErrorValue.class::isInstance)) {
                throw new IllegalArgumentException(ERROR_ERROR_VALUE);
            }
        }

        /**
         * Puts a value without a limit to its time to live.
         *
         * @param address the address that gets the value
         * @param value the value a policy sees
         */
        public Put(@NonNull AttributeAddress address, @NonNull Value value) {
            this(address, value, TimeToLive.UNLIMITED);
        }
    }

    /**
     * Removes the value at an address. An address without a value stays
     * without one.
     *
     * @param address the address whose value is removed
     */
    record Remove(@NonNull AttributeAddress address) implements AttributeOperation {}
}
