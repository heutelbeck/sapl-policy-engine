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
package io.sapl.pdp.remote;

import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.lang.Math.pow;
import static java.time.Duration.ofMillis;
import static java.util.concurrent.ThreadLocalRandom.current;
import static reactor.core.publisher.Mono.delay;
import static reactor.core.publisher.Mono.error;
import static reactor.util.retry.Retry.from;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.util.retry.Retry;

/**
 * Shared retry and logging utilities for remote PDP clients.
 */
@Slf4j
@UtilityClass
class RemotePdpRetry {

    static final String         ERROR_STREAM_ENDED     = "The PDP decision stream ended.";
    static final String         ERROR_STREAM_RECONNECT = "The PDP streaming connection was lost. The client is reconnecting (attempt {}).";
    static final String         WARN_INSECURE_SSL      = "Do not use an insecure SSL context in production.";
    private static final String WARNING_SEPARATOR      = "------------------------------------------------------------------";

    static final int RETRY_ESCALATION_THRESHOLD = 5;

    // Authentication can recover after credential rotation. Local encoding errors cannot.
    static Retry createRetrySpec(AtomicLong consecutiveFailures, long maxRetries, int firstBackoffMillis,
            int maxBackOffMillis, Predicate<Throwable> retryable) {
        return from(retrySignals -> retrySignals.concatMap(retrySignal -> {
            val failure = retrySignal.failure();
            if (!retryable.test(failure)) {
                return error(failure);
            }
            val attempt = consecutiveFailures.incrementAndGet();
            if (attempt > maxRetries) {
                return error(failure);
            }
            if (attempt >= RETRY_ESCALATION_THRESHOLD) {
                log.error(ERROR_STREAM_RECONNECT, attempt);
            } else {
                log.warn(ERROR_STREAM_RECONNECT, attempt);
            }
            return delay(backoffWithJitter(attempt, firstBackoffMillis, maxBackOffMillis));
        }));
    }

    static void logInsecureSslWarning() {
        log.warn(WARNING_SEPARATOR);
        log.warn(WARN_INSECURE_SSL);
        log.warn(WARNING_SEPARATOR);
    }

    // Exponential backoff capped at maxBackOffMillis, with 50% jitter
    // to avoid synchronized reconnect storms across clients.
    private static Duration backoffWithJitter(long attempt, int firstBackoffMillis, int maxBackOffMillis) {
        val exponential = firstBackoffMillis * pow(2d, attempt - 1d);
        val capped      = (long) min(exponential, maxBackOffMillis);
        val jittered    = capped / 2L + current().nextLong(capped / 2L + 1L);
        return ofMillis(max(1L, jittered));
    }
}
