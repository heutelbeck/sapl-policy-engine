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
package io.sapl.attributes.repository;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;

import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.util.RateLimitedLogger;
import lombok.val;

/**
 * The listener and the callbacks of an attribute repository, and the boundary
 * around them: whatever they throw is caught and logged, and an interrupt flag
 * they leave set is cleared, so that nothing they do can stop the worker or
 * reach the caller. Failures are logged at most once a minute per kind, with
 * the logger of the repository.
 *
 * @since 5.0.0
 */
public final class RepositoryCallbacks {

    static final String ERROR_CALLBACK_THREW              = "A callback of the attribute repository threw, which it must never do.";
    static final String ERROR_LISTENER_ALREADY_REGISTERED = "The attribute repository already has a listener.";
    static final String ERROR_LISTENER_THREW              = "The listener of the attribute repository threw, which it must never do.";
    static final String ERROR_NO_LISTENER                 = "The attribute repository has no listener. Register one before subscribing.";
    static final String WARN_TRANSACTION_REJECTED         = "The attribute repository rejected a transaction published without a callback: {}";

    private static final Duration LOG_INTERVAL = Duration.ofMinutes(1);

    private final Logger                              log;
    private final AtomicReference<RepositoryListener> listener = new AtomicReference<>();
    private final RateLimitedLogger                   callbackFailureLog;
    private final RateLimitedLogger                   listenerFailureLog;
    private final RateLimitedLogger                   rejectionLog;

    /**
     * @param log the logger of the repository
     */
    public RepositoryCallbacks(Logger log) {
        this.log                = log;
        this.callbackFailureLog = rateLimited();
        this.listenerFailureLog = rateLimited();
        this.rejectionLog       = rateLimited();
    }

    /**
     * @return a logger of the repository that logs at most once a minute
     */
    public RateLimitedLogger rateLimited() {
        return new RateLimitedLogger(log, LOG_INTERVAL);
    }

    /**
     * @param listener the listener of the repository
     * @throws IllegalStateException if the repository already has a listener
     */
    public void registerListener(RepositoryListener listener) {
        if (!this.listener.compareAndSet(null, listener)) {
            throw new IllegalStateException(ERROR_LISTENER_ALREADY_REGISTERED);
        }
    }

    /**
     * @throws IllegalStateException if the repository has no listener
     */
    public void requireListener() {
        if (listener.get() == null) {
            throw new IllegalStateException(ERROR_NO_LISTENER);
        }
    }

    /**
     * Reports changes of one PDP id to the listener, on the worker. Does
     * nothing for no changes.
     *
     * @param pdpId the PDP id the changed addresses hold in
     * @param changes the new attribute values of the changed addresses
     */
    public void report(String pdpId, Map<AttributeAddress, AttributeValue> changes) {
        if (changes.isEmpty()) {
            return;
        }
        try {
            listener.get().onChange(pdpId, changes);
        } catch (Throwable e) { // foreign code must not stop the worker, an Error included
            logContained(listenerFailureLog, ERROR_LISTENER_THREW, e);
        }
        // The listener may have left the flag set. The next foreign code must not see it.
        Thread.interrupted();
    }

    /**
     * Tells a result on the worker and clears an interrupt flag the callback
     * left set.
     *
     * @param <T> the type of the result
     * @param callback the callback
     * @param result the result
     */
    public <T> void tell(Consumer<T> callback, T result) {
        callContained(callback, result);
        Thread.interrupted();
    }

    /**
     * Tells a result on the caller. The interrupt flag is as the caller had it
     * before, whatever the callback did to it.
     *
     * @param <T> the type of the result
     * @param callback the callback
     * @param result the result
     */
    public <T> void tellOnCaller(Consumer<T> callback, T result) {
        val interruptedBefore = Thread.currentThread().isInterrupted();
        callContained(callback, result);
        if (interruptedBefore) {
            Thread.currentThread().interrupt();
        } else {
            Thread.interrupted();
        }
    }

    /**
     * The callback of a transaction published without one: logs a rejection.
     *
     * @param result the result of the transaction
     */
    public void logRejection(PublishResult result) {
        if (result instanceof Rejected(var reason)) {
            rejectionLog.warn(WARN_TRANSACTION_REJECTED, reason);
        } else if (result instanceof ValueTooLarge tooLarge) {
            rejectionLog.warn(WARN_TRANSACTION_REJECTED, tooLarge);
        }
    }

    /**
     * Logs a failure. A failure that cannot even be logged, for example
     * because reading its message throws, is logged without it. A log backend
     * that fails as well is ignored, since nothing is left to report it to,
     * and it must not stop the worker or escape to the caller.
     *
     * @param failureLog the logger of this kind of failure
     * @param message the message
     * @param failure the failure
     */
    public void logContained(RateLimitedLogger failureLog, String message, Throwable failure) {
        try {
            failureLog.error(message, failure);
        } catch (Throwable unloggable) { // logging a foreign failure must not stop the worker either
            logWithoutFailure(message);
        }
    }

    /**
     * Logs a message and ignores a log backend that fails.
     *
     * @param message the message
     */
    public void logWithoutFailure(String message) {
        try {
            log.error(message);
        } catch (Throwable ignored) { // a failing log backend has nowhere left to be reported
            // Deliberately empty.
        }
    }

    private <T> void callContained(Consumer<T> callback, T result) {
        try {
            callback.accept(result);
        } catch (Throwable e) { // foreign code must not stop the worker or escape to the caller
            logContained(callbackFailureLog, ERROR_CALLBACK_THREW, e);
        }
    }
}
