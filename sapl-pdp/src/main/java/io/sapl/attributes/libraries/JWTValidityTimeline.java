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
package io.sapl.attributes.libraries;

import io.sapl.attributes.libraries.JWTPolicyInformationPoint.ValidityState;
import io.sapl.attributes.libraries.JWTToken.TimeClaims;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The validity of an authentic token over time, as RFC 7519 defines it: a
 * token must not be accepted before {@code nbf} and must not be accepted on or
 * after {@code exp}. The clock skew moves both in favor of the token.
 * <p>
 * Times are counted in nanoseconds since the epoch in 128 bits, so that no
 * claim and no setting overflows, and a claim with a fraction of a second
 * holds to that fraction.
 *
 * @param now the state at the time the timeline starts
 * @param changes the states the token takes later, in their order
 * @param isSettled whether the last state is final. A token that waits for a
 * time no clock reaches is not
 */
record JWTValidityTimeline(ValidityState now, List<Change> changes, boolean isSettled) {

    private static final int NANOS_PER_SECOND_EXPONENT = 9;
    private static final BigInteger NANOS_PER_SECOND = BigInteger.TEN.pow(NANOS_PER_SECOND_EXPONENT);
    private static final BigInteger MAX_NANOS = BigInteger.ONE.shiftLeft(127).subtract(BigInteger.ONE);
    private static final BigInteger MIN_NANOS = MAX_NANOS.negate().subtract(BigInteger.ONE);

    /**
     * How far ahead a change of the validity is set at most: 36500 days. A change
     * further ahead is treated as never reached: the token stays as it is.
     */
    static final BigInteger MAX_SCHEDULABLE_DELAY_NANOS = BigInteger.valueOf(100L * 365 * 24 * 60 * 60)
            .multiply(NANOS_PER_SECOND);

    /**
     * A state a token takes at a time.
     *
     * @param state the state
     * @param when the time
     */
    record Change(ValidityState state, Instant when) {}

    /**
     * Tells the validity of a token with these claims over time.
     *
     * @param claims the time claims of the token
     * @param clockSkewSeconds how far the clocks of issuer and verifier may differ
     * @param maxTokenLifetimeSeconds how long a token may live at most. Zero or
     * less sets no bound
     * @param time the time the timeline starts at
     * @return the state at that time and the changes after it
     */
    static JWTValidityTimeline of(TimeClaims claims, long clockSkewSeconds, long maxTokenLifetimeSeconds,
            Instant time) {
        val now               = nanosOf(time);
        val expiresAt         = nanosOf(claims.expiresAt());
        val notBefore         = nanosOf(claims.notBefore());
        val issuedAt          = nanosOf(claims.issuedAt());
        val maxLifetime       = nanosOfSeconds(maxTokenLifetimeSeconds);
        val livesTooLong      = maxLifetime.signum() > 0 && null != expiresAt
                && expiresAt.subtract(null == issuedAt ? now : issuedAt).compareTo(maxLifetime) > 0;
        val startsAfterItsEnd = null != notBefore && null != expiresAt && notBefore.compareTo(expiresAt) > 0;
        if (startsAfterItsEnd || livesTooLong) {
            return settled(ValidityState.NEVER_VALID);
        }
        val skew        = nanosOfSeconds(clockSkewSeconds);
        val validFrom   = null == notBefore ? null : saturated(notBefore.subtract(skew));
        val expiredFrom = null == expiresAt ? null : saturated(expiresAt.add(skew));
        if (null != expiredFrom && now.compareTo(expiredFrom) >= 0) {
            return settled(ValidityState.EXPIRED);
        }
        val expiration = changeTo(ValidityState.EXPIRED, expiredFrom, now);
        if (null == validFrom || now.compareTo(validFrom) >= 0) {
            return new JWTValidityTimeline(ValidityState.VALID, expiration.stream().toList(), true);
        }
        val maturity = changeTo(ValidityState.VALID, validFrom, now);
        if (maturity.isEmpty()) {
            return new JWTValidityTimeline(ValidityState.IMMATURE, List.of(), false);
        }
        val changes = new ArrayList<Change>();
        if (null == expiredFrom || validFrom.compareTo(expiredFrom) < 0) {
            changes.add(maturity.get());
        }
        expiration.ifPresent(changes::add);
        return new JWTValidityTimeline(ValidityState.IMMATURE, List.copyOf(changes), true);
    }

    /**
     * Reads a number of the configuration as whole seconds, without its fraction.
     *
     * @param number the number
     * @return the seconds. A number beyond what 64 bits count is the largest or
     * the smallest that they count
     */
    static long wholeSecondsOf(BigDecimal number) {
        val whole = number.setScale(0, RoundingMode.DOWN).toBigInteger();
        if (whole.bitLength() < Long.SIZE) {
            return whole.longValue();
        }
        if (whole.signum() < 0) {
            return Long.MIN_VALUE;
        }
        return Long.MAX_VALUE;
    }

    private static JWTValidityTimeline settled(ValidityState state) {
        return new JWTValidityTimeline(state, List.of(), true);
    }

    // The change to a state at a time, if the time is within the horizon and a
    // clock can tell it.
    private static Optional<Change> changeTo(ValidityState state, @Nullable BigInteger nanos, BigInteger now) {
        if (null == nanos || nanos.subtract(now).compareTo(MAX_SCHEDULABLE_DELAY_NANOS) > 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Change(state, Instant.ofEpochSecond(nanos.divide(NANOS_PER_SECOND).longValueExact(),
                    nanos.remainder(NANOS_PER_SECOND).longValueExact())));
        } catch (ArithmeticException | DateTimeException e) {
            return Optional.empty();
        }
    }

    private static BigInteger nanosOf(Instant time) {
        return BigInteger.valueOf(time.getEpochSecond()).multiply(NANOS_PER_SECOND)
                .add(BigInteger.valueOf(time.getNano()));
    }

    // A number of seconds since the epoch as the first whole nanosecond at or
    // after it.
    private static @Nullable BigInteger nanosOf(@Nullable BigDecimal seconds) {
        if (null == seconds) {
            return null;
        }
        return saturated(
                seconds.movePointRight(NANOS_PER_SECOND_EXPONENT).setScale(0, RoundingMode.CEILING).toBigInteger());
    }

    private static BigInteger nanosOfSeconds(long seconds) {
        return BigInteger.valueOf(seconds).multiply(NANOS_PER_SECOND);
    }

    // A time beyond what 128 bits count is the furthest time on its side of the
    // epoch.
    private static BigInteger saturated(BigInteger nanos) {
        return nanos.max(MIN_NANOS).min(MAX_NANOS);
    }

}
