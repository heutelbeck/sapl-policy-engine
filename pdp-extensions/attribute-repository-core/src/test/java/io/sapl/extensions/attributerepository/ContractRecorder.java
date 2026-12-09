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
package io.sapl.extensions.attributerepository;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.RepositoryListener;
import lombok.SneakyThrows;

/**
 * Records the changes a repository reports and the answers to subscriptions,
 * in one list in the order they arrived. It notes overlapping calls and can
 * hold the worker on a change of one address.
 */
public final class ContractRecorder implements RepositoryListener {

    private static final Duration WAIT = Duration.ofSeconds(20);

    /** Something the repository told. */
    public sealed interface Told {
        /** The attribute value per address. */
        Map<AttributeAddress, AttributeValue> values();
    }

    /** A change reported to the listener for a PDP id. */
    public record Change(String pdpId, Map<AttributeAddress, AttributeValue> values) implements Told {}

    /** The answer to a subscription. */
    public record Answer(Map<AttributeAddress, AttributeValue> values) implements Told {}

    private final List<Told>                 told     = new CopyOnWriteArrayList<>();
    private final AtomicBoolean              busy     = new AtomicBoolean();
    private final AtomicBoolean              overlap  = new AtomicBoolean();
    private final CountDownLatch             entered  = new CountDownLatch(1);
    private final CountDownLatch             released = new CountDownLatch(1);
    private final @Nullable AttributeAddress holdOn;

    private ContractRecorder(@Nullable AttributeAddress holdOn) {
        this.holdOn = holdOn;
    }

    /** A recorder that never holds. */
    public static ContractRecorder recording() {
        return new ContractRecorder(null);
    }

    /** A recorder that holds the worker on the first change of the address until released. */
    public static ContractRecorder holdingOn(AttributeAddress address) {
        return new ContractRecorder(address);
    }

    @Override
    @SneakyThrows
    public void onChange(String pdpId, Map<AttributeAddress, AttributeValue> changes) {
        if (!busy.compareAndSet(false, true)) {
            overlap.set(true);
        }
        try {
            told.add(new Change(pdpId, Map.copyOf(changes)));
            if (holdOn != null && changes.containsKey(holdOn) && entered.getCount() == 1) {
                entered.countDown();
                released.await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            }
        } finally {
            busy.set(false);
        }
    }

    /** Records an answer in the same list as the changes. */
    public Consumer<Map<AttributeAddress, AttributeValue>> answer() {
        return values -> told.add(new Answer(Map.copyOf(values)));
    }

    /** Everything told, in order. */
    public List<Told> told() {
        return List.copyOf(told);
    }

    /** The attribute values reported for one address by changes of any PDP id, in order. */
    public List<AttributeValue> changesOf(AttributeAddress address) {
        return told.stream().filter(Change.class::isInstance).map(Told::values)
                .filter(values -> values.containsKey(address)).map(values -> values.get(address)).toList();
    }

    /** The attribute values reported for one address by changes of one PDP id, in order. */
    public List<AttributeValue> changesOf(String pdpId, AttributeAddress address) {
        return told.stream().filter(Change.class::isInstance).map(Change.class::cast)
                .filter(change -> change.pdpId().equals(pdpId) && change.values().containsKey(address))
                .map(change -> change.values().get(address)).toList();
    }

    /** Whether two calls of the listener overlapped. */
    public boolean overlapped() {
        return overlap.get();
    }

    /** Waits until the worker is held. */
    @SneakyThrows
    public void awaitHeld() {
        if (!entered.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new AssertionError("The repository never reported the held address.");
        }
    }

    /** Lets the held worker go on. */
    public void release() {
        released.countDown();
    }
}
