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
package io.sapl.api.model;

import java.math.BigDecimal;

import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * The numbers the value model holds: a decimal of at most {@link #MAX_DIGITS}
 * digits whose decimal point is shifted by at most {@link #MAX_SCALE} places.
 * A number from outside the engine, such as an authorization subscription, a
 * wire payload or a configuration file, is admitted only if it has such a
 * representation with exactly its value.
 * <p>
 * The scale bound closes an amplifying denial-of-service vector: a value such
 * as {@code 1E1000000000} is a few characters and cheap to hold, but forces
 * gigabytes of work when written out in plain notation. The digit bound keeps
 * the engines of all languages on one number domain.
 */
@UtilityClass
public class NumberValueLimits {

    /** Maximum number of digits of a number. */
    public static final int MAX_DIGITS = 1000;

    /** Maximum magnitude of the scale of a number. */
    public static final int MAX_SCALE = 1000;

    /**
     * Maximum length of a number written as text: the longest spelling of a
     * number of the value model with a sign, a decimal point and an exponent. A
     * longer text is refused before it is parsed.
     */
    public static final int MAX_NUMBER_LENGTH = MAX_DIGITS + 10;

    static final String ERROR_NUMBER_OUT_OF_BOUNDS = "The number has no representation in the value model.";

    /**
     * Admits an already-parsed number if the value model holds its value.
     *
     * @param value the parsed number
     * @return a NumberValue of exactly that value, otherwise an ErrorValue
     */
    public static Value boundedNumber(BigDecimal value) {
        return Value.of(value);
    }

    /**
     * Parses a number written as text from outside the engine.
     *
     * @param literal the number as text
     * @return a NumberValue when the text is a number of the value model,
     * otherwise an ErrorValue
     */
    public static Value parseBoundedNumber(String literal) {
        if (literal.length() > MAX_NUMBER_LENGTH) {
            return Value.error(ERROR_NUMBER_OUT_OF_BOUNDS);
        }
        final BigDecimal value;
        try {
            value = new BigDecimal(literal);
        } catch (NumberFormatException ignored) {
            return Value.error(ERROR_NUMBER_OUT_OF_BOUNDS);
        }
        return boundedNumber(value);
    }

    /**
     * Fits a computed number to the limits without allocating when it is within
     * them already.
     *
     * @param value the number
     * @return the number itself if it is within the limits, else a number of
     * exactly its value within the limits, or null if the value has no such
     * representation
     */
    public static @Nullable BigDecimal fitted(BigDecimal value) {
        if (isWithinLimits(value)) {
            return value;
        }
        if (value.signum() == 0) {
            return BigDecimal.ZERO;
        }
        if (value.scale() < -(MAX_DIGITS + MAX_SCALE)) {
            // Too large for the limits, and stripping zeros can overflow the scale.
            return null;
        }
        val shortest = value.stripTrailingZeros();
        if (shortest.scale() < -MAX_SCALE) {
            // Raising the scale to the limit appends this many zeros.
            val digits = shortest.precision() - MAX_SCALE - (long) shortest.scale();
            if (digits > MAX_DIGITS) {
                return null;
            }
            return shortest.setScale(-MAX_SCALE);
        }
        if (isWithinLimits(shortest)) {
            return shortest;
        }
        return null;
    }

    private static boolean isWithinLimits(BigDecimal value) {
        return Math.abs((long) value.scale()) <= MAX_SCALE && value.precision() <= MAX_DIGITS;
    }
}
