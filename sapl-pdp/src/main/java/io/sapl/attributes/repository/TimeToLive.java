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

import java.time.Duration;
import java.time.temporal.ChronoUnit;

import lombok.NonNull;

/**
 * How long the attribute value at an address lives. A value with a limited
 * time to live ends once its time to live has passed since the transaction
 * that put it took effect. Putting a value at the address again, also an equal
 * one, starts the time to live of the new value and ends that of the value
 * before.
 *
 * @since 5.0.0
 */
public sealed interface TimeToLive {

    /** A time to live that never ends. */
    TimeToLive UNLIMITED = new Unlimited();

    /**
     * The value lives until the address gets another value or its value is
     * removed.
     */
    record Unlimited() implements TimeToLive {}

    /**
     * The value ends once its duration has passed.
     *
     * @param duration longer than zero and at most {@link #MAX}
     */
    record Limited(@NonNull Duration duration) implements TimeToLive {

        static final String ERROR_LONGER_THAN_MAX = "A time to live longer than %d years cannot be managed by the repository. Please use Unlimited and let your application logic take care of the removal.";
        static final String ERROR_NOT_POSITIVE = "A limited time to live must be longer than zero.";

        static final long MAX_YEARS = 100;

        /**
         * The longest limited time to live: 100 years, a year counted as the
         * mean year of the Gregorian calendar. A value that is to live longer
         * has an {@linkplain Unlimited unlimited} time to live.
         */
        public static final Duration MAX = ChronoUnit.YEARS.getDuration().multipliedBy(MAX_YEARS);

        /**
         * @param duration longer than zero and at most {@link #MAX}
         * @throws IllegalArgumentException if the duration is zero, negative or
         * longer than {@link #MAX}
         */
        public Limited {
            if (duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException(ERROR_NOT_POSITIVE);
            }
            if (duration.compareTo(MAX) > 0) {
                throw new IllegalArgumentException(ERROR_LONGER_THAN_MAX.formatted(MAX_YEARS));
            }
        }
    }
}
