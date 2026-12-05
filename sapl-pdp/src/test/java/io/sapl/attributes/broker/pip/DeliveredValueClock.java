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
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import lombok.val;

/**
 * A clock for the broker that sees the timestamps of the values sources
 * deliver. The broker takes such a timestamp after it has read a value from a
 * source and before it hands the value over. So the clock counts the values
 * that reached the broker, and once armed it holds the next one until it is
 * released.
 */
final class DeliveredValueClock implements InstantSource {

    private static final Duration LIMIT  = Duration.ofSeconds(5);
    private static final String   BROKER = PolicyInformationPointAttributeBroker.class.getName();

    /** Completes when a value is held. */
    final CompletableFuture<Void> holding  = new CompletableFuture<>();
    /** Lets a held value go on. */
    final CompletableFuture<Void> released = new CompletableFuture<>();
    /** The thread whose value is held. */
    final AtomicReference<Thread> holder   = new AtomicReference<>();

    private final AtomicInteger delivered = new AtomicInteger();
    private volatile boolean    armed;

    /** Holds the next value a source delivers. */
    void arm() {
        armed = true;
    }

    /** How many values sources have delivered to the broker. */
    int delivered() {
        return delivered.get();
    }

    @Override
    public Instant instant() {
        if (isTheTimestampOfADeliveredValue()) {
            delivered.incrementAndGet();
            if (armed && holder.compareAndSet(null, Thread.currentThread())) {
                holding.complete(null);
                released.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
            }
        }
        return Instant.EPOCH;
    }

    private static boolean isTheTimestampOfADeliveredValue() {
        return StackWalker.getInstance().walk(frames -> frames
                .dropWhile(frame -> !(BROKER.equals(frame.getClassName()) && "now".equals(frame.getMethodName())))
                .skip(1).findFirst()
                .map(caller -> BROKER.equals(caller.getClassName()) && "deliver".equals(caller.getMethodName()))
                .orElse(false));
    }
}
