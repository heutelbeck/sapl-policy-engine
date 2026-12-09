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
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.NonNull;
import lombok.val;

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
     * when it is equal. An error is no attribute value: the value of a put is
     * none and holds none in an array or an object. The value is nested no
     * deeper than {@link ValueJsonMarshaller#MAX_DEPTH} levels of arrays and
     * objects.
     *
     * @param address the address that gets the value
     * @param value the value a policy sees, including SAPL null and an explicit
     * UNDEFINED
     * @param timeToLive how long the value lives
     */
    record Put(@NonNull AttributeAddress address, @NonNull Value value, @NonNull TimeToLive timeToLive)
            implements AttributeOperation {

        static final String ERROR_ERROR_VALUE = "An error is no attribute value, so it can be neither the value of a put nor be held in one.";
        static final String ERROR_NESTED_TOO_DEEPLY = "The value of a put must be nested no deeper than %d levels of arrays and objects.";
        static final String ERROR_NUL_IN_ADDRESS = "The address of a put must hold no text with the character U+0000.";
        static final String ERROR_TEXT_TOO_LONG = "A text in the value or the address of a put must have at most %d characters, and the name of a member at most %d.";

        /** The most characters of a text that a repository reads back. */
        static final int MAX_TEXT_LENGTH = ValueJsonMarshaller.STREAM_READ_CONSTRAINTS.getMaxStringLength();

        /** The most characters of the name of a member that a repository reads back. */
        static final int MAX_MEMBER_NAME_LENGTH = ValueJsonMarshaller.STREAM_READ_CONSTRAINTS.getMaxNameLength();

        /**
         * Checks that the value is nested no deeper than the limit and that the
         * put holds no error.
         *
         * @throws IllegalArgumentException if the value is nested deeper than the
         * limit, is an error or holds one, if the value or the address holds a text
         * or the name of a member longer than a repository reads back, or if the
         * address holds the character U+0000
         */
        public Put {
            if (AttributeAddress.isNestedTooDeeply(value)) {
                throw new IllegalArgumentException(ERROR_NESTED_TOO_DEEPLY.formatted(ValueJsonMarshaller.MAX_DEPTH));
            }
            if (AttributeAddress.holdsError(value)) {
                throw new IllegalArgumentException(ERROR_ERROR_VALUE);
            }
            val entity = address.entity();
            if (holdsTextTooLong(value) || entity != null && holdsTextTooLong(entity)
                    || address.arguments().stream().anyMatch(Put::holdsTextTooLong)) {
                throw new IllegalArgumentException(
                        ERROR_TEXT_TOO_LONG.formatted(MAX_TEXT_LENGTH, MAX_MEMBER_NAME_LENGTH));
            }
            if (address.holdsNul()) {
                throw new IllegalArgumentException(ERROR_NUL_IN_ADDRESS);
            }
        }

        /**
         * Whether a value holds a text or the name of a member that is longer than
         * a repository reads back. A repository would store it and could not read
         * it again. The value is nested within the limit, so it is safe to walk.
         */
        private static boolean holdsTextTooLong(Value value) {
            return switch (value) {
            case TextValue(var text) -> text.length() > MAX_TEXT_LENGTH;
            case ArrayValue array    -> array.stream().anyMatch(Put::holdsTextTooLong);
            case ObjectValue object  -> object.entrySet().stream().anyMatch(
                    member -> member.getKey().length() > MAX_MEMBER_NAME_LENGTH || holdsTextTooLong(member.getValue()));
            default                  -> false;
            };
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
