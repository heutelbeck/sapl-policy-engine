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
package io.sapl.util;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import lombok.NonNull;
import lombok.val;

/**
 * Passes at most one message per interval to an SLF4J logger, so that a
 * failure which recurs with every event does not flood the log. The methods
 * have the SLF4J semantics of the delegate: the format string uses
 * {@code {}} placeholders, and a {@link Throwable} as the last argument is
 * logged with its stack trace.
 * <p>
 * Use one instance per log site, not one per class. All messages of an
 * instance share one interval, so a single instance for a whole class would
 * let one frequent message silence all others. Several instances may share
 * one SLF4J logger.
 * <p>
 * The first call always passes. Further calls within the interval are only
 * counted. The next message that passes carries a note with the number of
 * suppressed messages, appended to its format string. Calls suppressed
 * concurrently with a passing message may already be reported by that
 * message. Every suppressed call is reported at most once. If no message
 * passes after suppressed ones, their count is never reported. The interval
 * is measured between the clock readings of the passing calls, so a caller
 * that is descheduled after reading the clock may deliver close to the next
 * passing message.
 * <p>
 * A call at a level the delegate has disabled does nothing. It neither
 * consumes the interval nor counts as suppressed.
 * <p>
 * Safe for concurrent use without locks.
 *
 * @since 5.0.0
 */
public final class RateLimitedLogger {

    static final String ERROR_INTERVAL_NOT_POSITIVE = "The interval must be positive, got %s.";
    static final String WARN_MESSAGES_SUPPRESSED    = "%s Similar messages suppressed since the last one: %d (interval %s).";

    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    private final Logger                          delegate;
    private final long                            intervalNanos;
    private final String                          renderedInterval;
    private final LongSupplier                    nanoTime;
    private final AtomicReference<@Nullable Long> lastLogNanos = new AtomicReference<>();
    private final AtomicLong                      suppressed   = new AtomicLong();

    /**
     * Creates a rate limited logger for one log site.
     *
     * @param delegate the logger that receives the messages which pass
     * @param interval the minimum time between two messages that pass
     * @throws NullPointerException if the delegate or the interval is null
     * @throws IllegalArgumentException if the interval is zero or negative
     * @throws ArithmeticException if the interval is too long to be expressed
     * in nanoseconds
     */
    public RateLimitedLogger(@NonNull Logger delegate, @NonNull Duration interval) {
        this(delegate, interval, System::nanoTime);
    }

    RateLimitedLogger(@NonNull Logger delegate, @NonNull Duration interval, @NonNull LongSupplier nanoTime) {
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException(ERROR_INTERVAL_NOT_POSITIVE.formatted(interval));
        }
        this.delegate         = delegate;
        this.intervalNanos    = interval.toNanos();
        this.renderedInterval = render(interval);
        this.nanoTime         = nanoTime;
    }

    /**
     * Logs a message at ERROR level unless it is suppressed.
     *
     * @param format the SLF4J format string
     * @param arguments the arguments, optionally ending with a Throwable
     */
    public void error(String format, Object... arguments) {
        if (delegate.isErrorEnabled()) {
            log(delegate::error, format, arguments);
        }
    }

    /**
     * Logs a message at WARN level unless it is suppressed.
     *
     * @param format the SLF4J format string
     * @param arguments the arguments, optionally ending with a Throwable
     */
    public void warn(String format, Object... arguments) {
        if (delegate.isWarnEnabled()) {
            log(delegate::warn, format, arguments);
        }
    }

    /**
     * Logs a message at INFO level unless it is suppressed.
     *
     * @param format the SLF4J format string
     * @param arguments the arguments, optionally ending with a Throwable
     */
    public void info(String format, Object... arguments) {
        if (delegate.isInfoEnabled()) {
            log(delegate::info, format, arguments);
        }
    }

    /**
     * Logs a message at DEBUG level unless it is suppressed.
     *
     * @param format the SLF4J format string
     * @param arguments the arguments, optionally ending with a Throwable
     */
    public void debug(String format, Object... arguments) {
        if (delegate.isDebugEnabled()) {
            log(delegate::debug, format, arguments);
        }
    }

    /**
     * Logs a message at TRACE level unless it is suppressed.
     *
     * @param format the SLF4J format string
     * @param arguments the arguments, optionally ending with a Throwable
     */
    public void trace(String format, Object... arguments) {
        if (delegate.isTraceEnabled()) {
            log(delegate::trace, format, arguments);
        }
    }

    private void log(BiConsumer<String, Object[]> level, String format, Object[] arguments) {
        if (!isDue()) {
            suppressed.incrementAndGet();
            return;
        }
        val suppressedCount = suppressed.getAndSet(0);
        if (suppressedCount > 0) {
            level.accept(
                    String.format(Locale.ROOT, WARN_MESSAGES_SUPPRESSED, format, suppressedCount, renderedInterval),
                    arguments);
        } else {
            level.accept(format, arguments);
        }
    }

    private boolean isDue() {
        val now  = nanoTime.getAsLong();
        val last = lastLogNanos.get();
        return (last == null || now - last >= intervalNanos) && lastLogNanos.compareAndSet(last, now);
    }

    /**
     * Renders the interval in words, for example {@code 1 minute 30 seconds}.
     * The result holds only digits, letters and spaces, so it can never form an
     * SLF4J placeholder.
     */
    private static String render(Duration interval) {
        val parts = new ArrayList<String>();
        addPart(parts, interval.toDaysPart(), "day");
        addPart(parts, interval.toHoursPart(), "hour");
        addPart(parts, interval.toMinutesPart(), "minute");
        addPart(parts, interval.toSecondsPart(), "second");
        addPart(parts, interval.toMillisPart(), "millisecond");
        addPart(parts, interval.toNanosPart() % NANOS_PER_MILLISECOND, "nanosecond");
        return String.join(" ", parts);
    }

    private static void addPart(List<String> parts, long amount, String unit) {
        if (amount == 1) {
            parts.add("1 " + unit);
        } else if (amount > 1) {
            parts.add(amount + " " + unit + "s");
        }
    }
}
