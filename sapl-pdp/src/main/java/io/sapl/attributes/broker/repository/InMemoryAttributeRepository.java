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
package io.sapl.attributes.broker.repository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.RepositoryUpdateListener;
import io.sapl.attributes.broker.repository.AttributeAssignment.BoundValue;
import io.sapl.attributes.broker.repository.AttributeAssignment.UnboundValue;
import io.sapl.attributes.broker.repository.BindingStatus.Bound;
import io.sapl.attributes.broker.repository.BindingStatus.Unavailable;
import io.sapl.attributes.broker.repository.BindingStatus.Unbound;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * An attribute repository that keeps its bindings in memory. The assignments
 * that are published together are one transaction. They take effect together
 * under the lock of the repository, and the listener is told one update for
 * them, with the subscribed keys they changed. Updates are told outside the lock,
 * so they can overtake each other. Their numbers give their order.
 * <p>
 * A binding with a time to live ends by itself. The bindings of one transaction
 * that have the same time to live end together, as one transaction. A key that
 * is bound anew or removed before leaves that group. The update for it is told on a thread of its own, so that a
 * listener that is slow cannot hold up the end of another binding. Closing tells
 * the listener that the bindings are unavailable.
 */
@Slf4j
public final class InMemoryAttributeRepository implements AttributeRepository {

    static final String ERROR_CLOSED                      = "Repository is closed.";
    static final String ERROR_MIXED_PDP_IDS               = "All attribute assignments must belong to one PDP id.";
    static final String ERROR_LISTENER                    = "The listener of the attribute repository threw.";
    static final String ERROR_LISTENER_ALREADY_REGISTERED = "The attribute repository already has a listener.";

    private static final BindingStatus UNBOUND = new Unbound();

    private final Object                                             lock     = new Object();
    private final Map<String, Map<RepositoryKey, RepositoryBinding>> bindings = new HashMap<>();
    // How often each key is subscribed.
    private final Map<RepositoryKey, Integer>  subscribed = new HashMap<>();
    private @Nullable RepositoryUpdateListener listener;
    // The number of the last update the listener was told.
    private long sequence;
    // The group of bindings each key with a time to live ends with.
    private final Map<RepositoryKey, ExpiryGroup> groupOf = new HashMap<>();
    private final ScheduledExecutorService        scheduler;
    private long                                  generations;
    private boolean                               closed;

    public InMemoryAttributeRepository() {
        val timeToLiveScheduler = new ScheduledThreadPoolExecutor(1,
                Thread.ofVirtual().name("InMemoryAttributeRepository-time-to-live").factory());
        timeToLiveScheduler.setRemoveOnCancelPolicy(true);
        scheduler = timeToLiveScheduler;
    }

    @Override
    public void publish(@NonNull List<AttributeAssignment> assignments) {
        val transaction = List.copyOf(assignments);
        if (transaction.isEmpty()) {
            return;
        }
        val pdpId            = transaction.getFirst().key().pdpId();
        val finalAssignments = new LinkedHashMap<RepositoryKey, AttributeAssignment>();
        for (val assignment : transaction) {
            if (!pdpId.equals(assignment.key().pdpId())) {
                throw new IllegalArgumentException(ERROR_MIXED_PDP_IDS);
            }
            finalAssignments.put(assignment.key(), assignment);
        }
        List<Runnable> told;
        synchronized (lock) {
            if (closed) {
                return;
            }
            val held        = bindings.computeIfAbsent(pdpId, absent -> new HashMap<>());
            val changed     = new LinkedHashMap<RepositoryKey, BindingStatus>();
            val publishedAt = System.nanoTime();
            val timed       = new LinkedHashMap<Duration, ExpiryGroup>();
            for (val assignment : finalAssignments.values()) {
                val key = assignment.key();
                // A binding that is replaced or removed does not end with the group it was in.
                leaveGroup(key);
                switch (assignment) {
                case BoundValue(var ignored, var value, var timeToLive) -> {
                    generations++;
                    val binding = new RepositoryBinding(generations, value);
                    held.put(key, binding);
                    if (timeToLive != null) {
                        val group = timed.computeIfAbsent(timeToLive, absent -> new ExpiryGroup());
                        group.bound.put(key, binding);
                        groupOf.put(key, group);
                    }
                    changed.put(key, new Bound(binding));
                }
                case UnboundValue(var ignored)                          -> {
                    if (held.remove(key) != null) {
                        changed.put(key, UNBOUND);
                    }
                }
                }
            }
            timed.forEach((timeToLive, group) -> scheduleExpiry(group, publishedAt, timeToLive));
            told = updatesOf(changed);
            forgetIfUnused(pdpId);
        }
        told.forEach(Runnable::run);
    }

    @Override
    public void registerListener(@NonNull RepositoryUpdateListener registered) {
        synchronized (lock) {
            if (listener != null) {
                throw new IllegalStateException(ERROR_LISTENER_ALREADY_REGISTERED);
            }
            listener = registered;
        }
    }

    /**
     * A binding whose time to live has passed is never told, also when its end
     * has not been carried out yet. Every group of bindings whose time to live
     * has passed ends then, in the order of their ends, each group as one
     * transaction. Each update is told on a thread of its own, so that a broker
     * that holds its lock while it subscribes is not called back.
     */
    @Override
    public SubscribedBinding subscribe(@NonNull RepositoryKey key) {
        SubscribedBinding answer;
        List<Runnable>    told = List.of();
        synchronized (lock) {
            if (closed) {
                return new SubscribedBinding(sequence, new Unavailable(Value.error(ERROR_CLOSED)));
            }
            val group = groupOf.get(key);
            if (group != null && group.hasEnded()) {
                told = endAllThatHaveEnded();
            }
            subscribed.merge(key, 1, Integer::sum);
            val binding = bindings.getOrDefault(key.pdpId(), Map.of()).get(key);
            answer = new SubscribedBinding(sequence, binding == null ? UNBOUND : new Bound(binding));
        }
        told.forEach(Thread::startVirtualThread);
        return answer;
    }

    @Override
    public void unsubscribe(@NonNull RepositoryKey key) {
        synchronized (lock) {
            subscribed.computeIfPresent(key, (subscribedKey, count) -> count > 1 ? count - 1 : null);
        }
    }

    @Override
    public void close() {
        RepositoryUpdateListener told;
        @Nullable
        RepositoryUpdate         update = null;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            told   = listener;
            // Only an update that is told gets a number, so that the numbers have no gap.
            if (told != null) {
                sequence++;
                update = new RepositoryUpdate(sequence, Map.of(), Value.error(ERROR_CLOSED));
            }
            subscribed.clear();
            groupOf.values().forEach(group -> group.timer.cancel(false));
            groupOf.clear();
            bindings.clear();
        }
        scheduler.shutdownNow();
        if (told != null && update != null) {
            deliver(told, update);
        }
    }

    /**
     * Caller holds the lock. The update the listener is told about what a
     * transaction changed: the subscribed keys. A transaction that changed none of
     * them tells nothing, and the numbers have no gap.
     */
    private List<Runnable> updatesOf(Map<RepositoryKey, BindingStatus> changed) {
        val concerned = new LinkedHashMap<RepositoryKey, BindingStatus>();
        changed.forEach((key, status) -> {
            if (subscribed.containsKey(key)) {
                concerned.put(key, status);
            }
        });
        val told = listener;
        if (concerned.isEmpty() || told == null) {
            return List.of();
        }
        sequence++;
        val update = new RepositoryUpdate(sequence, concerned, null);
        return List.of(() -> deliver(told, update));
    }

    private static void deliver(RepositoryUpdateListener listener, RepositoryUpdate update) {
        try {
            listener.onRepositoryUpdate(update);
        } catch (RuntimeException failure) {
            log.error(ERROR_LISTENER, failure);
        }
    }

    /** Caller holds the lock. A PDP id without bindings leaves nothing behind. */
    private void forgetIfUnused(String pdpId) {
        val held = bindings.get(pdpId);
        if (held != null && held.isEmpty()) {
            bindings.remove(pdpId);
        }
    }

    /**
     * Caller holds the lock. Takes a key out of the group of bindings it ends
     * with. A group without keys is gone, and the wait for its end with it.
     */
    private void leaveGroup(RepositoryKey key) {
        val group = groupOf.remove(key);
        if (group != null) {
            group.bound.remove(key);
            if (group.bound.isEmpty() && group.timer != null) {
                group.timer.cancel(false);
            }
        }
    }

    private void scheduleExpiry(ExpiryGroup group, long publishedAt, Duration timeToLive) {
        group.publishedAt = publishedAt;
        group.timeToLive  = TimeUnit.NANOSECONDS.convert(timeToLive);
        val elapsed   = System.nanoTime() - publishedAt;
        val remaining = Math.max(0L, group.timeToLive - elapsed);
        group.timer = scheduler.schedule(() -> expire(group), remaining, TimeUnit.NANOSECONDS);
    }

    /**
     * Unbinds the keys of a group whose bindings have reached their end, as one
     * transaction. The listener is told on a thread of its own, so that this
     * thread can go on to the end of the next group.
     */
    private void expire(ExpiryGroup group) {
        List<Runnable> told;
        synchronized (lock) {
            told = end(group);
        }
        told.forEach(Thread::startVirtualThread);
    }

    /**
     * Caller holds the lock. Ends every group whose time to live has passed, in
     * the order of their ends, each as a transaction of its own. So a later end
     * never becomes visible before an earlier one.
     *
     * @return the updates the listener is told
     */
    private List<Runnable> endAllThatHaveEnded() {
        val ended = new HashSet<>(groupOf.values()).stream().filter(ExpiryGroup::hasEnded)
                .sorted(Comparator.comparingLong(ExpiryGroup::endsAt)).toList();
        val told  = new ArrayList<Runnable>();
        ended.forEach(group -> told.addAll(end(group)));
        return told;
    }

    /**
     * Caller holds the lock. Unbinds the keys of a group as one transaction.
     * A group that has ended already unbinds nothing.
     *
     * @return the update the listener is told
     */
    private List<Runnable> end(ExpiryGroup group) {
        if (group.timer != null) {
            group.timer.cancel(false);
        }
        val changed = new LinkedHashMap<RepositoryKey, BindingStatus>();
        val pdpIds  = new HashSet<String>();
        group.bound.forEach((key, expected) -> {
            groupOf.remove(key, group);
            val held = bindings.get(key.pdpId());
            if (held != null && held.remove(key, expected)) {
                changed.put(key, UNBOUND);
                pdpIds.add(key.pdpId());
            }
        });
        group.bound.clear();
        val told = updatesOf(changed);
        pdpIds.forEach(this::forgetIfUnused);
        return told;
    }

    /** The bindings of one transaction that have the same time to live and end together. */
    private static final class ExpiryGroup {
        private final Map<RepositoryKey, RepositoryBinding> bound = new HashMap<>();
        private @Nullable ScheduledFuture<?>                timer;
        // When the transaction took effect and how long its bindings live, in nanoseconds.
        private long publishedAt;
        private long timeToLive;

        boolean hasEnded() {
            return System.nanoTime() - publishedAt >= timeToLive;
        }

        long endsAt() {
            return publishedAt + timeToLive;
        }
    }
}
