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

import static io.sapl.util.RateLimitedLogger.ERROR_INTERVAL_NOT_POSITIVE;
import static io.sapl.util.RateLimitedLogger.WARN_MESSAGES_SUPPRESSED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("RateLimitedLogger")
class RateLimitedLoggerTests {

    private static final Duration INTERVAL          = Duration.ofMinutes(1);
    private static final String   RENDERED_INTERVAL = "1 minute";
    private static final String   FORMAT            = "Attribute {} failed.";
    private static final String   ARGUMENT          = "time.now";

    @Mock
    private Logger delegate;

    private final AtomicLong now = new AtomicLong(1_000L);

    private RateLimitedLogger limitedLogger() {
        return limitedLogger(INTERVAL);
    }

    private RateLimitedLogger limitedLogger(Duration interval) {
        return new RateLimitedLogger(delegate, interval, now::get);
    }

    private void advanceBy(Duration duration) {
        now.addAndGet(duration.toNanos());
    }

    private static Object[] logArguments(Object... values) {
        return values;
    }

    private static String withNote(String format, long suppressedCount, String renderedInterval) {
        return format + WARN_MESSAGES_SUPPRESSED.formatted(suppressedCount, renderedInterval);
    }

    /**
     * One SLF4J level: how to ask whether it is enabled, how to log through the
     * rate limited logger, and how to log or verify on the delegate.
     */
    private enum Level {

        ERROR(Logger::isErrorEnabled, RateLimitedLogger::error, Logger::error),
        WARN(Logger::isWarnEnabled, RateLimitedLogger::warn, Logger::warn),
        INFO(Logger::isInfoEnabled, RateLimitedLogger::info, Logger::info),
        DEBUG(Logger::isDebugEnabled, RateLimitedLogger::debug, Logger::debug),
        TRACE(Logger::isTraceEnabled, RateLimitedLogger::trace, Logger::trace);

        private final Predicate<Logger>          enabled;
        private final LogCall<RateLimitedLogger> limited;
        private final LogCall<Logger>            direct;

        Level(Predicate<Logger> enabled, LogCall<RateLimitedLogger> limited, LogCall<Logger> direct) {
            this.enabled = enabled;
            this.limited = limited;
            this.direct  = direct;
        }
    }

    @FunctionalInterface
    private interface LogCall<T> {
        void log(T target, String format, Object[] arguments);
    }

    @Nested
    @DisplayName("Limiting")
    class Limiting {

        static Stream<Arguments> intervalsAndClockReadings() {
            return Stream.of(arguments(INTERVAL, 1_000L), arguments(Duration.ofNanos(1), Long.MIN_VALUE),
                    arguments(Duration.ofNanos(Long.MAX_VALUE), 0L),
                    arguments(Duration.ofNanos(Long.MAX_VALUE), Long.MAX_VALUE));
        }

        @ParameterizedTest(name = "interval {0}, clock at {1}")
        @MethodSource("intervalsAndClockReadings")
        @DisplayName("the first call passes unchanged, whatever the interval and the clock")
        void whenFirstCallThenPassesUnchanged(Duration interval, long clockStart) {
            when(delegate.isWarnEnabled()).thenReturn(true);
            now.set(clockStart);
            val logger = limitedLogger(interval);
            advanceBy(Duration.ofNanos(1));

            logger.warn(FORMAT, ARGUMENT);

            verify(delegate).warn(FORMAT, logArguments(ARGUMENT));
        }

        @ParameterizedTest(name = "clock starting at {0}")
        @ValueSource(longs = { Long.MIN_VALUE, -1L, 0L, 1_000L, Long.MAX_VALUE })
        @DisplayName("a second call within the interval is suppressed, whatever the clock reads")
        void whenSecondCallWithinIntervalThenSuppressed(long clockStart) {
            when(delegate.isWarnEnabled()).thenReturn(true);
            now.set(clockStart);
            val logger = limitedLogger();

            logger.warn(FORMAT, ARGUMENT);
            advanceBy(INTERVAL.minusNanos(1));
            logger.warn(FORMAT, ARGUMENT);

            verify(delegate, times(2)).isWarnEnabled();
            verify(delegate).warn(FORMAT, logArguments(ARGUMENT));
            verifyNoMoreInteractions(delegate);
        }

        @Test
        @DisplayName("after the interval a call passes with a note carrying the suppressed count")
        void whenIntervalElapsedAfterSuppressedCallsThenPassesWithNote() {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger = limitedLogger();

            logger.warn(FORMAT, ARGUMENT);
            IntStream.range(0, 3).forEach(i -> logger.warn(FORMAT, ARGUMENT));
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT);

            val order = inOrder(delegate);
            order.verify(delegate).warn(FORMAT, logArguments(ARGUMENT));
            order.verify(delegate).warn(withNote(FORMAT, 3, RENDERED_INTERVAL), logArguments(ARGUMENT));
        }

        @Test
        @DisplayName("the suppressed count starts over after a note")
        void whenNoteWasLoggedThenCounterResets() {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger = limitedLogger();

            logger.warn(FORMAT, ARGUMENT);
            logger.warn(FORMAT, ARGUMENT);
            logger.warn(FORMAT, ARGUMENT);
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT);
            logger.warn(FORMAT, ARGUMENT);
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT);

            val order = inOrder(delegate);
            order.verify(delegate).warn(FORMAT, logArguments(ARGUMENT));
            order.verify(delegate).warn(withNote(FORMAT, 2, RENDERED_INTERVAL), logArguments(ARGUMENT));
            order.verify(delegate).warn(withNote(FORMAT, 1, RENDERED_INTERVAL), logArguments(ARGUMENT));
        }

        @Test
        @DisplayName("no note is appended when nothing was suppressed")
        void whenNothingSuppressedThenNoNote() {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger = limitedLogger();

            logger.warn(FORMAT, ARGUMENT);
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT);

            verify(delegate, times(2)).warn(FORMAT, logArguments(ARGUMENT));
        }

        @Test
        @Timeout(10)
        @DisplayName("a concurrent burst lets exactly one message through and the counts add up")
        void whenConcurrentBurstThenExactlyOnePassesAndCountsAddUp() throws InterruptedException {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger  = limitedLogger();
            val threads = 32;
            val start   = new CountDownLatch(1);

            try (val executor = Executors.newFixedThreadPool(threads)) {
                IntStream.range(0, threads).forEach(i -> executor.execute(() -> {
                    awaitQuietly(start);
                    logger.warn(FORMAT, ARGUMENT);
                }));
                start.countDown();
                executor.shutdown();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT);

            val formats = ArgumentCaptor.forClass(String.class);
            verify(delegate, times(threads + 1)).isWarnEnabled();
            verify(delegate, times(2)).warn(formats.capture(), any(Object[].class));
            verifyNoMoreInteractions(delegate);
            val reportedCounts = formats.getAllValues().stream().map(format -> suppressedCountIn(format, threads))
                    .toList();
            assertThat(reportedCounts).doesNotContainNull().satisfies(
                    counts -> assertThat(counts.stream().mapToLong(Long::longValue).sum()).isEqualTo(threads - 1L));
        }

        /**
         * A message that passes while others are being suppressed concurrently
         * may already report some of them, so the split between the two passing
         * messages varies. Every suppressed call is reported exactly once.
         */
        private static Long suppressedCountIn(String format, int maximum) {
            if (FORMAT.equals(format)) {
                return 0L;
            }
            return LongStream.rangeClosed(1, maximum)
                    .filter(count -> withNote(FORMAT, count, RENDERED_INTERVAL).equals(format)).boxed().findFirst()
                    .orElse(null);
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Nested
    @DisplayName("Arguments")
    class ArgumentsPassing {

        @Test
        @DisplayName("a Throwable as the last argument stays last and is passed through with the note")
        void whenThrowableIsLastArgumentThenItStaysLast() {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger  = limitedLogger();
            val failure = new IllegalStateException("Injected failure.");

            logger.warn(FORMAT, ARGUMENT, failure);
            logger.warn(FORMAT, ARGUMENT, failure);
            advanceBy(INTERVAL);
            logger.warn(FORMAT, ARGUMENT, failure);

            val order = inOrder(delegate);
            order.verify(delegate).warn(FORMAT, logArguments(ARGUMENT, failure));
            order.verify(delegate).warn(withNote(FORMAT, 1, RENDERED_INTERVAL), logArguments(ARGUMENT, failure));
        }

        static Stream<Arguments> intervals() {
            return Stream.of(arguments(Duration.ofNanos(1), "1 nanosecond"),
                    arguments(Duration.ofMillis(500), "500 milliseconds"),
                    arguments(Duration.ofNanos(1_500_000), "1 millisecond 500000 nanoseconds"),
                    arguments(Duration.ofSeconds(1), "1 second"),
                    arguments(Duration.ofSeconds(90), "1 minute 30 seconds"), arguments(Duration.ofHours(2), "2 hours"),
                    arguments(Duration.ofDays(1).plusMillis(1), "1 day 1 millisecond"));
        }

        @ParameterizedTest(name = "{0} is rendered as {1}")
        @MethodSource("intervals")
        @DisplayName("the note renders the interval in a readable form")
        void whenNoteLoggedThenIntervalIsReadable(Duration interval, String rendered) {
            when(delegate.isWarnEnabled()).thenReturn(true);
            val logger = limitedLogger(interval);

            logger.warn(FORMAT, ARGUMENT);
            logger.warn(FORMAT, ARGUMENT);
            advanceBy(interval);
            logger.warn(FORMAT, ARGUMENT);

            verify(delegate).warn(withNote(FORMAT, 1, rendered), logArguments(ARGUMENT));
        }
    }

    @Nested
    @DisplayName("Levels")
    class Levels {

        @ParameterizedTest(name = "{0}")
        @EnumSource(Level.class)
        @DisplayName("each level is limited and delegates to the same level")
        void whenLevelEnabledThenLimitedAndDelegatedToSameLevel(Level level) {
            when(level.enabled.test(delegate)).thenReturn(true);
            val logger    = limitedLogger();
            val arguments = new Object[] { ARGUMENT };

            level.limited.log(logger, FORMAT, arguments);
            level.limited.log(logger, FORMAT, arguments);
            advanceBy(INTERVAL);
            level.limited.log(logger, FORMAT, arguments);

            val order = inOrder(delegate);
            level.direct.log(order.verify(delegate), FORMAT, arguments);
            level.direct.log(order.verify(delegate), withNote(FORMAT, 1, RENDERED_INTERVAL), arguments);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Level.class)
        @DisplayName("a disabled level does nothing, consumes no interval and counts nothing")
        void whenLevelDisabledThenNothingHappens(Level level) {
            when(level.enabled.test(delegate)).thenReturn(false, false, true);
            val logger    = limitedLogger();
            val arguments = new Object[] { ARGUMENT };

            level.limited.log(logger, FORMAT, arguments);
            level.limited.log(logger, FORMAT, arguments);
            level.limited.log(logger, FORMAT, arguments);

            level.enabled.test(verify(delegate, times(3)));
            level.direct.log(verify(delegate), FORMAT, arguments);
            verifyNoMoreInteractions(delegate);
        }
    }

    @Nested
    @DisplayName("Construction")
    class Construction {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "PT0S", "PT-0.000000001S", "PT-5S" })
        @DisplayName("a zero or negative interval is rejected")
        void whenIntervalNotPositiveThenRejected(String text) {
            val interval = Duration.parse(text);

            assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitedLogger(delegate, interval))
                    .withMessage(ERROR_INTERVAL_NOT_POSITIVE.formatted(interval));
        }

        static Stream<Arguments> nullArguments() {
            val logger = LoggerFactory.getLogger(RateLimitedLoggerTests.class);
            return Stream.of(arguments("null delegate", (ThrowingCallable) () -> new RateLimitedLogger(null, INTERVAL)),
                    arguments("null interval", (ThrowingCallable) () -> new RateLimitedLogger(logger, null)),
                    arguments("null clock", (ThrowingCallable) () -> new RateLimitedLogger(logger, INTERVAL, null)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("nullArguments")
        @DisplayName("null arguments are rejected")
        void whenArgumentNullThenRejected(String description, ThrowingCallable construction) {
            assertThatNullPointerException().isThrownBy(construction);
        }
    }
}
