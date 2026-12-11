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

import io.sapl.util.RateLimitedLogger;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Writes each kind of message at most once per interval. Tokens that fail the
 * same way do not flood the log, and another kind of message is still told.
 */
@RequiredArgsConstructor
final class JWTRateLimitedLog {

    private static final Duration INTERVAL = Duration.ofMinutes(1L);

    private final Logger                         log;
    private final Map<String, RateLimitedLogger> limiters = new ConcurrentHashMap<>();

    void warn(String message, Object... arguments) {
        limiterOf(message).warn(message, arguments);
    }

    void error(String message, Object... arguments) {
        limiterOf(message).error(message, arguments);
    }

    private RateLimitedLogger limiterOf(String message) {
        return limiters.computeIfAbsent(message, unused -> new RateLimitedLogger(log, INTERVAL));
    }

}
