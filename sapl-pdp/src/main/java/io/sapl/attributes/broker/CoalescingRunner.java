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
package io.sapl.attributes.broker;

import io.sapl.api.stream.EngineThreads;
import lombok.NonNull;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Serializes a runnable's invocations and collapses concurrent
 * triggers.
 * <p>
 * Run the runnable. If anyone asked again while it was
 * running, run it once more, otherwise exit. No queue, just one
 * Boolean for "re-run needed". N triggers arriving during one
 * in-flight run collapse into one follow-up run.
 * <p>
 * Why: many producer threads can trigger the same subscriber without
 * blocking each other, while the subscriber's runnable never runs
 * concurrently with itself.
 * <p>
 * Cost: the first caller while no run is in flight runs the
 * runnable on its thread (plus any follow-up runs triggered while
 * it was running). Other concurrent callers set the re-run bit and
 * return without waiting.
 * <p>
 * This provides serialization, not a source transaction or an event queue. The
 * caller must publish a coherent source change before requesting a run, and the
 * runnable must capture its own current inputs. No particular thread, fairness
 * or one-run-per-trigger guarantee follows. The runnable must handle its own
 * failures: this helper restores its running flag but does not convert thrown
 * exceptions into policy results.
 * <p>
 * First-value collection belongs to broker readiness. This coalescer combines
 * overlapping triggers but does not batch sequential first arrivals. Before
 * invoking the subscriber, the broker must recheck which inputs have changed
 * since its previous capture. Otherwise delayed notifications can repeat a
 * notification whose values were already consumed.
 *
 * @since 4.1.0
 */
public final class CoalescingRunner {

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean pending = new AtomicBoolean(false);
    private final Runnable      action;

    /**
     * Creates an independent serialization boundary for one subscriber.
     *
     * @param action body invoked by whichever caller starts a drain. It must not
     * throw onto a shared producer thread.
     * @throws NullPointerException if action is null
     */
    public CoalescingRunner(@NonNull Runnable action) {
        this.action = action;
    }

    /**
     * Requests a run. If another thread is already running the
     * runnable, sets the re-run bit and returns immediately.
     * Otherwise runs the runnable on the calling thread (plus any
     * follow-up runs triggered during the run) before returning.
     */
    public void requestRun() {
        pending.set(true);
        if (running.compareAndSet(false, true)) {
            drain();
        }
    }

    /**
     * Requests a serialized notification without invoking subscriber code on a source enrollment or release stack.
     * Only the requester that acquires the idle drain starts a worker.
     */
    public void requestRunAsync() {
        pending.set(true);
        if (running.compareAndSet(false, true)) {
            EngineThreads.startVirtual(this::drain);
        }
    }

    private void drain() {
        do {
            try {
                while (pending.compareAndSet(true, false)) {
                    action.run();
                }
            } finally {
                running.set(false);
            }
        } while (pending.get() && running.compareAndSet(false, true));
    }
}
