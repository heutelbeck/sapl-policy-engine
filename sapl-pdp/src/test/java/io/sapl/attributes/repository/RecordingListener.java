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

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import lombok.SneakyThrows;
import lombok.val;
import org.jspecify.annotations.Nullable;

import static io.sapl.attributes.repository.RepositoryTestSupport.PDP_ID;
import static io.sapl.attributes.repository.RepositoryTestSupport.WAIT;

/**
 * Records every change the repository reports, with the time it arrived. It
 * notes overlapping calls, can hold the thread that applies transactions on a
 * given address, and can throw after recording a given address.
 */
final class RecordingListener implements RepositoryListener {

    /** A change as it arrived, with {@link System#nanoTime()} at arrival and the PDP id it was told for. */
    record Received(long nanoTime, String pdpId, Map<AttributeAddress, AttributeValue> changes) {}

    private final List<Received>             received = new CopyOnWriteArrayList<>();
    private final AtomicBoolean              busy     = new AtomicBoolean();
    private final AtomicBoolean              overlap  = new AtomicBoolean();
    private final CountDownLatch             entered  = new CountDownLatch(1);
    private final CountDownLatch             released = new CountDownLatch(1);
    private final @Nullable AttributeAddress holdOn;
    private final @Nullable AttributeAddress failOn;
    private final Runnable                   failure;

    private RecordingListener(@Nullable AttributeAddress holdOn, @Nullable AttributeAddress failOn, Runnable failure) {
        this.holdOn  = holdOn;
        this.failOn  = failOn;
        this.failure = failure;
    }

    static RecordingListener recording() {
        return new RecordingListener(null, null, () -> {});
    }

    /** Holds the calling thread on a change of the address until released. */
    static RecordingListener holdingOn(AttributeAddress address) {
        return new RecordingListener(address, null, () -> {});
    }

    /** Runs the failure after recording a change of the address. */
    static RecordingListener failingOn(AttributeAddress address, Runnable failure) {
        return new RecordingListener(null, address, failure);
    }

    @Override
    @SneakyThrows
    public void onChange(String pdpId, Map<AttributeAddress, AttributeValue> changes) {
        if (!busy.compareAndSet(false, true)) {
            overlap.set(true);
        }
        try {
            received.add(new Received(System.nanoTime(), pdpId, Map.copyOf(changes)));
            if (holdOn != null && changes.containsKey(holdOn)) {
                entered.countDown();
                released.await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            }
            if (failOn != null && changes.containsKey(failOn)) {
                failure.run();
            }
        } finally {
            busy.set(false);
        }
    }

    List<Received> received() {
        return List.copyOf(received);
    }

    /** The attribute values reported for one address of {@link RepositoryTestSupport#PDP_ID}, in order of arrival. */
    List<AttributeValue> valuesOf(AttributeAddress address) {
        return valuesOf(PDP_ID, address);
    }

    /** The attribute values reported for one address of a PDP id, in order of arrival. */
    List<AttributeValue> valuesOf(String pdpId, AttributeAddress address) {
        return received.stream().filter(change -> change.pdpId().equals(pdpId)).map(Received::changes)
                .filter(c -> c.containsKey(address)).map(c -> c.get(address)).toList();
    }

    /** The changes told for a PDP id, in order of arrival. */
    List<Map<AttributeAddress, AttributeValue>> changesOf(String pdpId) {
        return received.stream().filter(change -> change.pdpId().equals(pdpId)).map(Received::changes).toList();
    }

    /** The arrival time of the first change that makes the address absent. */
    long absentSince(AttributeAddress address) {
        for (val change : received) {
            if (change.changes().get(address) instanceof AttributeValue.Absent) {
                return change.nanoTime();
            }
        }
        throw new AssertionError("The address never became absent.");
    }

    boolean overlapped() {
        return overlap.get();
    }

    @SneakyThrows
    void awaitHeld() {
        if (!entered.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new AssertionError("The repository never reported the held address.");
        }
    }

    /** Whether the worker is held right now. */
    boolean isHeld() {
        return entered.getCount() == 0 && released.getCount() == 1;
    }

    void release() {
        released.countDown();
    }
}
