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

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import lombok.val;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multi-attribute stress PIP base. Each invocation registers a
 * single-slot stream into a per-attribute bucket so the test driver
 * can push values to every live invocation at once. Subclasses carry
 * the {@code @PolicyInformationPoint} annotation with a distinct
 * namespace so the broker treats them as separate PIPs.
 */
public abstract class StressPip {

    public static final List<String> ATTRIBUTES = List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j");

    private final String                                                     instanceTag;
    private final Map<String, CopyOnWriteArrayList<LatestSlotStream<Value>>> openStreams = new ConcurrentHashMap<>();
    private final AtomicLong                                                 opens       = new AtomicLong();
    private final AtomicLong                                                 closes      = new AtomicLong();
    // The last value each open stream was given.
    private final Map<LatestSlotStream<Value>, Value> lastPut = new ConcurrentHashMap<>();

    protected StressPip() {
        this("default");
    }

    protected StressPip(String instanceTag) {
        this.instanceTag = instanceTag;
    }

    public String instanceTag() {
        return instanceTag;
    }

    public long opens() {
        return opens.get();
    }

    public long closes() {
        return closes.get();
    }

    public int liveStreams(String attribute) {
        val bucket = openStreams.get(attribute);
        return bucket == null ? 0 : bucket.size();
    }

    public int liveStreamsTotal() {
        return openStreams.values().stream().mapToInt(List::size).sum();
    }

    /**
     * Pushes {@code value} into every attribute subscription for
     * {@code attribute}. No-op if no invocations are registered. A stream that
     * was given the same value last gets it no second time, so that repeating
     * an emission reaches only the streams that opened since.
     */
    public void emit(String attribute, Value value) {
        val bucket = openStreams.get(attribute);
        if (bucket == null) {
            return;
        }
        for (val slot : bucket) {
            put(slot, value);
        }
    }

    /** Pushes {@code value} into every attribute subscription across all attributes, as {@link #emit} does. */
    public void emitAll(Value value) {
        for (val bucket : openStreams.values()) {
            for (val slot : bucket) {
                put(slot, value);
            }
        }
    }

    private void put(LatestSlotStream<Value> slot, Value value) {
        if (!value.equals(lastPut.put(slot, value))) {
            slot.put(value);
        }
    }

    @EnvironmentAttribute
    public Stream<Value> a() {
        return register("a");
    }

    @EnvironmentAttribute
    public Stream<Value> b() {
        return register("b");
    }

    @EnvironmentAttribute
    public Stream<Value> c() {
        return register("c");
    }

    @EnvironmentAttribute
    public Stream<Value> d() {
        return register("d");
    }

    @EnvironmentAttribute
    public Stream<Value> e() {
        return register("e");
    }

    @EnvironmentAttribute
    public Stream<Value> f() {
        return register("f");
    }

    @EnvironmentAttribute
    public Stream<Value> g() {
        return register("g");
    }

    @EnvironmentAttribute
    public Stream<Value> h() {
        return register("h");
    }

    @EnvironmentAttribute
    public Stream<Value> i() {
        return register("i");
    }

    @EnvironmentAttribute
    public Stream<Value> j() {
        return register("j");
    }

    private Stream<Value> register(String attribute) {
        opens.incrementAndGet();
        val slot   = new LatestSlotStream<Value>();
        val bucket = openStreams.computeIfAbsent(attribute, k -> new CopyOnWriteArrayList<>());
        bucket.add(slot);
        slot.onClose(() -> {
            closes.incrementAndGet();
            bucket.remove(slot);
            lastPut.remove(slot);
        });
        return slot;
    }
}
