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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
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
     * entity nor an argument of a put is one or holds one in an array or an
     * object.
     *
     * @param address the address that gets the value
     * @param value the value a policy sees, including SAPL null and an explicit
     * UNDEFINED
     * @param timeToLive how long the value lives
     */
    record Put(@NonNull AttributeAddress address, @NonNull Value value, @NonNull TimeToLive timeToLive)
            implements AttributeOperation {

        static final String ERROR_ERROR_VALUE = "An error is no attribute value, so it can be neither the entity, an argument nor the value of a put, nor be held in one.";

        /**
         * Checks that the put holds no error.
         *
         * @throws IllegalArgumentException if the value, the entity or an argument
         * is an error or holds one
         */
        public Put {
            if (holdsError(value) || (address.entity() != null && holdsError(address.entity()))
                    || address.arguments().stream().anyMatch(Put::holdsError)) {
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

        private static boolean holdsError(Value value) {
            return switch (value) {
            case ErrorValue ignored -> true;
            case ArrayValue array   -> array.stream().anyMatch(Put::holdsError);
            case ObjectValue object -> object.values().stream().anyMatch(Put::holdsError);
            default                 -> false;
            };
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
