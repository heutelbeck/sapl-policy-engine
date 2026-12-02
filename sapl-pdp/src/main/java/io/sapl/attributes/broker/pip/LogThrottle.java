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
package io.sapl.attributes.broker.pip;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import lombok.val;

/**
 * Limits one repeated log message to one entry per minute, so that a failure
 * that recurs with every value does not flood the log. Safe for concurrent use.
 */
final class LogThrottle {

    private static final long INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();
    private static final long NEVER          = Long.MIN_VALUE;

    private final AtomicLong lastLogNanos = new AtomicLong(NEVER);

    /**
     * @return true if the message is to be logged now. At most one caller per
     * interval gets true
     */
    boolean isDue() {
        val now  = System.nanoTime();
        val last = lastLogNanos.get();
        return (last == NEVER || now - last >= INTERVAL_NANOS) && lastLogNanos.compareAndSet(last, now);
    }
}
