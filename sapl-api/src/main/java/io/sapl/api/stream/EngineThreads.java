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
package io.sapl.api.stream;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

/**
 * Creates the threads of the engine. A failure that no code of the engine
 * caught ends such a thread and is logged through the logging backend, never
 * printed on the standard error stream by the default handler of the JVM.
 */
@Slf4j
@UtilityClass
public class EngineThreads {

    static final String ERROR_UNCAUGHT_FAILURE        = "The engine thread {} ended with an uncaught failure.";
    static final String ERROR_UNCAUGHT_STACK_OVERFLOW = "The engine thread {} ended with an uncaught stack overflow. A value nested too deeply by a PIP or a function is the most likely cause.";

    private final Thread.UncaughtExceptionHandler UNCAUGHT_FAILURE_LOGGER = EngineThreads::logUncaughtFailure;

    /**
     * A builder of virtual threads that log an uncaught failure.
     *
     * @return the builder
     */
    public Thread.Builder.OfVirtual virtual() {
        return Thread.ofVirtual().uncaughtExceptionHandler(UNCAUGHT_FAILURE_LOGGER);
    }

    /**
     * Starts a virtual thread that logs an uncaught failure.
     *
     * @param task the task of the thread
     * @return the started thread
     */
    public Thread startVirtual(Runnable task) {
        return virtual().start(task);
    }

    /**
     * A builder of platform threads that log an uncaught failure, for threads
     * of the engine that must not be virtual.
     *
     * @return the builder
     */
    public Thread.Builder.OfPlatform platform() {
        return Thread.ofPlatform().uncaughtExceptionHandler(UNCAUGHT_FAILURE_LOGGER);
    }

    /**
     * The handler that logs an uncaught failure, for threads of the engine
     * that are not virtual.
     *
     * @return the handler
     */
    public Thread.UncaughtExceptionHandler uncaughtFailureLogger() {
        return UNCAUGHT_FAILURE_LOGGER;
    }

    private void logUncaughtFailure(Thread thread, Throwable failure) {
        if (failure instanceof StackOverflowError) {
            // The stack trace of an overflow holds only the frames of the recursion.
            log.error(ERROR_UNCAUGHT_STACK_OVERFLOW, thread);
        } else {
            log.error(ERROR_UNCAUGHT_FAILURE, thread, failure);
        }
    }
}
