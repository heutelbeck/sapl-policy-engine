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
package io.sapl.pdp;

import io.sapl.api.stream.EngineThreads;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * A high-performance clock that caches UTC ISO timestamps to avoid frequent
 * system time polling at high throughput.
 * <p>
 * Instead of calling {@link System#currentTimeMillis()} and formatting on every
 * request, this clock maintains a cached
 * timestamp string that is updated at a configurable interval (default: 10ms).
 * This trades timestamp precision for
 * throughput. It is suitable for scenarios where millions of timestamps per second
 * are needed and 10ms precision is
 * acceptable.
 * <p>
 * The {@link #now()} method is a simple atomic read with no allocation, making
 * it ideal for hot paths in policy
 * evaluation where timestamps are needed for tracing or logging. The same
 * cached
 * tick is available as an {@link Instant} through {@link #instant()}, so the
 * clock can serve as an {@link InstantSource} on hot paths that need an
 * {@code Instant} rather than a string.
 * <p>
 * Thread-safe for concurrent access. Implements {@link AutoCloseable} for
 * proper resource cleanup.
 *
 * <pre>{@code
 * // Create with default 10ms update interval
 * var clock = new CoarseClock();
 *
 * // Use in hot path, a very cheap operation
 * String timestamp = clock.now();
 *
 * // Clean up when done
 * clock.close();
 * }</pre>
 */
@Slf4j
public final class CoarseClock implements InstantSource, AutoCloseable {

    static final String ERROR_UPDATE_FAILED = "The coarse clock failed to update its time. It keeps the last time until an update succeeds.";

    private static final long DEFAULT_UPDATE_INTERVAL_MS = 10;

    private final AtomicReference<Instant> cachedInstant   = new AtomicReference<>();
    private final AtomicReference<String>  cachedTimestamp = new AtomicReference<>();
    private final LongSupplier             epochMillis;
    private final ScheduledExecutorService scheduler;

    // Only the thread of the scheduler reads and writes it.
    private boolean isFailing;

    /**
     * Creates a clock with the default 10ms update interval.
     */
    public CoarseClock() {
        this(DEFAULT_UPDATE_INTERVAL_MS);
    }

    /**
     * Creates a clock with a custom update interval.
     *
     * @param updateIntervalMilliseconds
     * the interval between timestamp updates in milliseconds. Lower values increase
     * precision but add CPU
     * overhead
     */
    public CoarseClock(long updateIntervalMilliseconds) {
        this(updateIntervalMilliseconds, System::currentTimeMillis);
    }

    /**
     * Creates a clock that reads the time from the given source.
     *
     * @param updateIntervalMilliseconds the interval between timestamp updates
     * in milliseconds
     * @param epochMillis the source of the time in milliseconds since the epoch
     */
    CoarseClock(long updateIntervalMilliseconds, LongSupplier epochMillis) {
        this.epochMillis = epochMillis;
        updateTimestamp();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            val thread = new Thread(runnable, "CoarseClock-updater");
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler(EngineThreads.uncaughtFailureLogger());
            return thread;
        });
        scheduler.scheduleAtFixedRate(this::updateRepeatedly, updateIntervalMilliseconds, updateIntervalMilliseconds,
                TimeUnit.MILLISECONDS);
    }

    /**
     * Returns the current cached UTC ISO timestamp.
     * <p>
     * The timestamp is in ISO-8601 format (e.g., "2025-12-03T14:30:00.123Z").
     * Precision is limited by the configured
     * update interval.
     * <p>
     * This is a very cheap operation. It is just an atomic reference read with no
     * allocation or system calls.
     *
     * @return the cached UTC timestamp string in ISO-8601 format
     */
    public String now() {
        return cachedTimestamp.get();
    }

    /**
     * Returns the current cached tick as an {@link Instant}.
     * <p>
     * Like {@link #now()}, this is a cheap atomic read with no system call.
     * Precision is limited by the configured update interval. The returned
     * instant is the same tick that backs {@link #now()}.
     *
     * @return the cached UTC instant
     */
    @Override
    public Instant instant() {
        return cachedInstant.get();
    }

    /**
     * Updates the time on the thread of the scheduler. A failure that left the
     * task would end all later updates without a trace, so the clock would stand
     * still. It is caught and logged once until an update succeeds again.
     */
    private void updateRepeatedly() {
        try {
            updateTimestamp();
            isFailing = false;
        } catch (RuntimeException | Error failure) {
            if (!isFailing) {
                isFailing = true;
                log.error(ERROR_UPDATE_FAILED, failure);
            }
        }
    }

    void updateTimestamp() {
        val instant = Instant.ofEpochMilli(epochMillis.getAsLong());
        cachedInstant.set(instant);
        cachedTimestamp.set(instant.toString());
    }

    /**
     * Shuts down the background update thread.
     * <p>
     * After calling this method, the cached timestamp will no longer be updated,
     * but {@link #now()} will continue to
     * return the last cached value.
     */
    @Override
    public void close() {
        scheduler.shutdown();
    }

}
