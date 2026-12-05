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
package io.sapl.extensions.attributerepository;

import java.time.Duration;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * How long a database keeps records and receipts. Every database counts it
 * in whole milliseconds or microseconds, rounded up, so that a positive
 * retention never becomes zero.
 *
 * @since 5.0.0
 */
@UtilityClass
public class Retention {

    static final String ERROR_RETENTION_OUT_OF_RANGE = "A retention must be longer than zero and at most %d days.";

    /** The longest retention. */
    static final Duration MAX = Duration.ofDays(3650);

    /**
     * @param retention a retention
     * @return the retention in milliseconds, rounded up
     * @throws IllegalArgumentException if the retention is not longer than
     * zero or longer than ten years
     */
    public static long millis(Duration retention) {
        val nanos = nanosInRange(retention);
        return nanos / 1_000_000 + (nanos % 1_000_000 == 0 ? 0 : 1);
    }

    /**
     * @param retention a retention
     * @return the retention in microseconds, rounded up
     * @throws IllegalArgumentException if the retention is not longer than
     * zero or longer than ten years
     */
    public static long micros(Duration retention) {
        val nanos = nanosInRange(retention);
        return nanos / 1_000 + (nanos % 1_000 == 0 ? 0 : 1);
    }

    private static long nanosInRange(Duration retention) {
        if (retention.isNegative() || retention.isZero() || retention.compareTo(MAX) > 0) {
            throw new IllegalArgumentException(ERROR_RETENTION_OUT_OF_RANGE.formatted(MAX.toDays()));
        }
        return retention.toNanos();
    }
}
