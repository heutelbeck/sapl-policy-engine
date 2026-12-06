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

import java.io.Serial;
import java.math.BigDecimal;

import org.jetbrains.annotations.NotNull;

import io.sapl.api.SaplVersion;
import lombok.NonNull;
import lombok.val;

/**
 * Numeric value implementation. Uses numerical equality (not BigDecimal
 * scale-sensitive equality). For example,
 * Value.of(1.0) equals Value.of(1.00).
 * <p>
 * Every instance is within {@link NumberValueLimits}. A number held beyond
 * them is stored as the same value within them. A whole number within 64 bits
 * is stored without a scale, however it was written.
 *
 * @param value the number
 */
public record NumberValue(@NonNull BigDecimal value) implements Value {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    /**
     * Creates a number value. Use {@link Value#of(BigDecimal)} where the number
     * may have no representation in the value model.
     *
     * @param value the number
     * @throws IllegalArgumentException if the number has no representation in the
     * value model
     */
    public NumberValue {
        value = NumberValueLimits.fitted(value);
        if (value == null) {
            throw new IllegalArgumentException(NumberValueLimits.ERROR_NUMBER_OUT_OF_BOUNDS);
        }
    }

    /**
     * The number with the opposite sign. Negating changes neither the digits nor
     * the scale of a number, so the result is always a number of the value model.
     *
     * @return the negated number
     */
    public NumberValue negated() {
        return new NumberValue(value.negate());
    }

    /**
     * The exact text of this number. Magnitudes from 10<sup>-6</sup> inclusive to
     * 10<sup>21</sup> exclusive use plain decimal notation. Other nonzero values
     * use scientific notation. Equal numbers have the same text regardless of their
     * scale.
     *
     * @return the text of this number
     */
    @Override
    public @NotNull String toString() {
        if (value.signum() == 0) {
            return "0";
        }
        val shortest = value.stripTrailingZeros();
        val exponent = (long) shortest.precision() - 1 - shortest.scale();
        if (exponent >= -6 && exponent < 21) {
            return shortest.toPlainString();
        }
        val significand = new BigDecimal(shortest.unscaledValue(), shortest.precision() - 1);
        return significand.toPlainString() + (exponent > 0 ? "E+" : "E") + exponent;
    }

    @Override
    public boolean equals(Object that) {
        if (this == that) {
            return true;
        }
        if (!(that instanceof NumberValue(BigDecimal thatValue))) {
            return false;
        }
        // Uses numerical equality, not BigDecimal equality.
        // Makes Value.of(1.0).equals(Value.of(1.00)) return true.
        return value.compareTo(thatValue) == 0;
    }

    @Override
    public int hashCode() {
        if (value.signum() == 0) {
            return BigDecimal.ZERO.hashCode();
        }
        // Normalize for consistent hashing: 1.0 and 1.00 return the same hash.
        return value.stripTrailingZeros().hashCode();
    }
}
