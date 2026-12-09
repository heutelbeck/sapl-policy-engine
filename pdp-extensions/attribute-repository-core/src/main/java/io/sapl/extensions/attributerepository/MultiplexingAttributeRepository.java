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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.api.stream.EngineThreads;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RepositoryCallbacks;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * An attribute repository that holds one repository per PDP id. A PDP id with
 * a repository of its own, for example on a database, uses it. Every other PDP
 * id uses the shared repository. A transaction and a subscription belong to one
 * PDP id, so each goes to exactly one repository.
 * <p>
 * A PDP id in the shared repository puts values up to a size of its own,
 * counted in bytes of the text of a value for the database in UTF-8, by
 * default one MiB. A transaction with a larger value is rejected as
 * {@link PublishResult.ValueTooLarge} before it reaches the shared
 * repository.
 * <p>
 * The repository of a PDP id can be replaced while it runs. The subscribed
 * addresses of the PDP id are then subscribed at the new repository, and its
 * answer reaches the listener as a change. A subscription whose answer the
 * replaced repository did not give yet is answered from the new one. From the
 * replacement on, nothing the replaced repository tells reaches the listener
 * any more, and it is closed, unless it is the shared one.
 * <p>
 * The answers, changes and results of all repositories reach the listener and
 * the callbacks on one thread, in the order the multiplexer took them in. So
 * the answer of a new repository can never overtake what the replaced one told
 * before.
 * <p>
 * A read goes to the repository the PDP id uses at the moment. A read that
 * meets a replacement may find its repository closed and fail as unavailable.
 *
 * @since 5.0.0
 */
@Slf4j
public final class MultiplexingAttributeRepository implements AttributeRepository, AttributeRepositoryReader {

    static final String ERROR_NOT_READABLE = "The attribute repository of the PDP id %s cannot be read.";

    private final AttributeRepository shared;
    private final RepositoryCallbacks callbacks = new RepositoryCallbacks(log);
    private final ReentrantLock       lock      = new ReentrantLock();
    private final ExecutorService     delivery  = Executors.newSingleThreadExecutor(EngineThreads.virtual().factory());

    /** Guarded by {@link #lock}. The repository of every PDP id that has one of its own. */
    private final Map<String, AttributeRepository> own = new HashMap<>();

    /**
     * Guarded by {@link #lock}. The most bytes of a value of every PDP id in
     * the shared repository whose size is not the default.
     */
    private final Map<String, Integer> sharedMaxValueBytes = new HashMap<>();

    /** Guarded by {@link #lock}. What is subscribed per PDP id. */
    private final Map<String, Subscriptions> subscriptions = new HashMap<>();

    /** Guarded by {@link #lock}. */
    private boolean closed;

    /** Guarded by {@link #lock}. Set once every repository has told its last change after close. */
    private boolean deliveryStopped;

    /**
     * @param shared the repository of every PDP id without one of its own. The
     * multiplexer registers its listener and closes it
     */
    public MultiplexingAttributeRepository(@NonNull AttributeRepository shared) {
        this.shared = shared;
        shared.registerListener(changes -> changed(shared, changes));
    }

    /**
     * Lets a PDP id use a repository of its own from now on. The repository it
     * used before is closed, unless it is the shared one. After {@link #close()}
     * the given repository is closed at once.
     *
     * @param pdpId the PDP id
     * @param repository a repository without a listener. The multiplexer
     * registers its listener and closes it
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    public void use(@NonNull String pdpId, @NonNull AttributeRepository repository) {
        AttributeAddress.requireValidPdpId(pdpId);
        repository.registerListener(changes -> changed(repository, changes));
        lock.lock();
        try {
            if (closed) {
                repository.close();
                return;
            }
            replace(pdpId, repositoryOf(pdpId), repository);
            own.put(pdpId, repository);
            sharedMaxValueBytes.remove(pdpId);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Lets a PDP id use the shared repository from now on, with values up to
     * the default size. The repository of its own is closed.
     *
     * @param pdpId the PDP id
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    public void useShared(@NonNull String pdpId) {
        useShared(pdpId, ValueLimit.DEFAULT_MAX_VALUE_BYTES);
    }

    /**
     * Lets a PDP id use the shared repository from now on, with values up to
     * the given size. The repository of its own is closed. The values the PDP
     * id has in the shared repository stay.
     *
     * @param pdpId the PDP id
     * @param maxValueBytes the most bytes in UTF-8 of the text of a value for
     * the database. A transaction of the PDP id with a larger value is rejected
     * as {@link PublishResult.ValueTooLarge} and changes nothing
     * @throws IllegalArgumentException if the PDP id is no valid PDP id, or the
     * most bytes of a value is less than one
     */
    public void useShared(@NonNull String pdpId, int maxValueBytes) {
        AttributeAddress.requireValidPdpId(pdpId);
        if (maxValueBytes < 1) {
            throw new IllegalArgumentException(
                    PersistentAttributeRepository.ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(maxValueBytes));
        }
        lock.lock();
        try {
            if (maxValueBytes == ValueLimit.DEFAULT_MAX_VALUE_BYTES) {
                sharedMaxValueBytes.remove(pdpId);
            } else {
                sharedMaxValueBytes.put(pdpId, maxValueBytes);
            }
            val before = own.remove(pdpId);
            if (before != null && !closed) {
                replace(pdpId, before, shared);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback) {
        lock.lock();
        try {
            val pdpId      = pdpIdOf(transaction);
            val repository = repositoryOf(pdpId);
            val tooLarge   = tooLargeForShared(repository, pdpId, transaction);
            if (tooLarge != null) {
                deliver(() -> callbacks.tell(callback, tooLarge));
                return;
            }
            repository.publish(transaction, result -> deliver(() -> callbacks.tell(callback, result)));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void publish(@NonNull Transaction transaction) {
        lock.lock();
        try {
            val pdpId      = pdpIdOf(transaction);
            val repository = repositoryOf(pdpId);
            val tooLarge   = tooLargeForShared(repository, pdpId, transaction);
            if (tooLarge != null) {
                callbacks.logRejection(tooLarge);
                return;
            }
            repository.publish(transaction);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void registerListener(@NonNull RepositoryListener listener) {
        callbacks.registerListener(listener);
    }

    @Override
    public void subscribe(@NonNull Set<AttributeAddress> addresses,
            @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        callbacks.requireListener();
        val pdpId = AttributeAddress.pdpIdOf(addresses);
        lock.lock();
        try {
            val repository = repositoryOf(pdpId);
            if (pdpId == null) {
                repository.subscribe(addresses, values -> deliver(() -> callbacks.tell(answer, values)));
                return;
            }
            val subscribed = subscriptions.computeIfAbsent(pdpId, absent -> new Subscriptions());
            addresses.forEach(address -> subscribed.counts.merge(address, 1, Integer::sum));
            val pending = new Pending(Set.copyOf(addresses), answer, subscribed.generation);
            subscribed.pending.add(pending);
            repository.subscribe(addresses, values -> answered(subscribed, pending, values));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void unsubscribe(@NonNull Set<AttributeAddress> addresses) {
        callbacks.requireListener();
        val pdpId = AttributeAddress.pdpIdOf(addresses);
        lock.lock();
        try {
            if (closed || pdpId == null) {
                return;
            }
            val subscribed = subscriptions.get(pdpId);
            if (subscribed != null) {
                addresses.forEach(address -> subscribed.counts.computeIfPresent(address,
                        (unused, count) -> count == 1 ? null : count - 1));
            }
            repositoryOf(pdpId).unsubscribe(addresses);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Closes every repository. Their last changes still reach the listener.
     */
    @Override
    public void close() {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            val all = new ArrayList<AttributeRepository>(own.values());
            all.add(shared);
            all.forEach(AttributeRepository::close);
            // A subscription after close is answered once the repository told everything before it.
            val telling = new AtomicInteger(all.size());
            for (val repository : all) {
                repository.subscribe(Set.of(), told -> {
                    if (telling.decrementAndGet() == 0) {
                        stopDelivery();
                    }
                });
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Subscribes the addresses of a PDP id at the repository that replaces the
     * one before, as often as each is subscribed, and takes the one before off
     * them. Guarded by {@link #lock}.
     */
    private void replace(String pdpId, AttributeRepository before, AttributeRepository after) {
        if (before == after) {
            return;
        }
        val subscribed = subscriptions.get(pdpId);
        if (subscribed != null && !subscribed.counts.isEmpty()) {
            val generation = ++subscribed.generation;
            val levels     = levels(subscribed.counts);
            for (var level = 0; level < levels.size(); level++) {
                if (level == 0) {
                    after.subscribe(levels.getFirst(), values -> caughtUp(subscribed, generation, values));
                } else {
                    after.subscribe(levels.get(level), ignored -> {});
                }
                if (before == shared) {
                    before.unsubscribe(levels.get(level));
                }
            }
        }
        if (before != shared) {
            before.close();
        }
    }

    /** The addresses subscribed at least once, at least twice, and so on. */
    private static List<Set<AttributeAddress>> levels(Map<AttributeAddress, Integer> counts) {
        val levels = new ArrayList<Set<AttributeAddress>>();
        for (var level = 1; !counts.isEmpty(); level++) {
            val atLevel = new HashSet<AttributeAddress>();
            for (val entry : counts.entrySet()) {
                if (entry.getValue() >= level) {
                    atLevel.add(entry.getKey());
                }
            }
            if (atLevel.isEmpty()) {
                break;
            }
            levels.add(Set.copyOf(atLevel));
        }
        return levels;
    }

    /** The answer of the repository a subscription went to. It counts only if no replacement came since. */
    private void answered(Subscriptions subscribed, Pending pending, Map<AttributeAddress, AttributeValue> values) {
        lock.lock();
        try {
            if (pending.generation == subscribed.generation && subscribed.pending.remove(pending)) {
                deliver(() -> callbacks.tell(pending.answer, values));
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * The answer of a repository that replaced another. It answers the
     * subscriptions the replaced ones left open and tells every subscribed
     * address as a change, unless a later replacement came since.
     */
    private void caughtUp(Subscriptions subscribed, int generation, Map<AttributeAddress, AttributeValue> values) {
        lock.lock();
        try {
            if (generation != subscribed.generation) {
                return;
            }
            for (val pending : List.copyOf(subscribed.pending)) {
                if (pending.generation < generation) {
                    subscribed.pending.remove(pending);
                    val answer = restricted(values, pending.addresses);
                    deliver(() -> callbacks.tell(pending.answer, answer));
                }
            }
            val change = restricted(values, subscribed.counts.keySet());
            deliver(() -> callbacks.report(change));
        } finally {
            lock.unlock();
        }
    }

    private static Map<AttributeAddress, AttributeValue> restricted(Map<AttributeAddress, AttributeValue> values,
            Set<AttributeAddress> addresses) {
        val restricted = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : addresses) {
            val value = values.get(address);
            if (value != null) {
                restricted.put(address, value);
            }
        }
        return Map.copyOf(restricted);
    }

    /** A change one repository tells. Only the addresses of the PDP ids it serves reach the listener. */
    private void changed(AttributeRepository source, Map<AttributeAddress, AttributeValue> changes) {
        lock.lock();
        try {
            val served = new HashMap<AttributeAddress, AttributeValue>();
            changes.forEach((address, value) -> {
                if (repositoryOf(address.pdpId()) == source) {
                    served.put(address, value);
                }
            });
            if (!served.isEmpty()) {
                val change = Map.copyOf(served);
                deliver(() -> callbacks.report(change));
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Hands something to tell to the one thread that tells in order. Once every
     * repository told its last change after close, only answers to
     * subscriptions after close are left, and each is told on a thread of its
     * own.
     */
    private void deliver(Runnable telling) {
        lock.lock();
        try {
            if (deliveryStopped) {
                EngineThreads.startVirtual(telling);
            } else {
                delivery.execute(telling);
            }
        } finally {
            lock.unlock();
        }
    }

    private void stopDelivery() {
        lock.lock();
        try {
            deliveryStopped = true;
            delivery.shutdown();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public AttributeValue get(@NonNull AttributeAddress address) {
        try {
            return readerOf(address.pdpId()).get(address);
        } catch (AttributeRepositoryUnavailableException e) {
            return new Unavailable(Value.error(e.getMessage()));
        }
    }

    @Override
    public SequencedMap<AttributeAddress, Value> list(@NonNull String pdpId, @NonNull AttributeFilter filter,
            int offset, int limit) {
        return readerOf(AttributeAddress.requireValidPdpId(pdpId)).list(pdpId, filter, offset, limit);
    }

    @Override
    public long count(@NonNull String pdpId, @NonNull AttributeFilter filter) {
        return readerOf(AttributeAddress.requireValidPdpId(pdpId)).count(pdpId, filter);
    }

    /**
     * The repository a PDP id uses, to read from it outside the lock, since a
     * read waits.
     *
     * @throws AttributeRepositoryUnavailableException if it cannot be read
     */
    private AttributeRepositoryReader readerOf(String pdpId) {
        final AttributeRepository repository;
        lock.lock();
        try {
            repository = repositoryOf(pdpId);
        } finally {
            lock.unlock();
        }
        if (repository instanceof AttributeRepositoryReader reader) {
            return reader;
        }
        throw new AttributeRepositoryUnavailableException(ERROR_NOT_READABLE.formatted(pdpId));
    }

    /** Guarded by {@link #lock}. */
    private AttributeRepository repositoryOf(@Nullable String pdpId) {
        if (pdpId == null) {
            return shared;
        }
        return own.getOrDefault(pdpId, shared);
    }

    /**
     * The rejection of a transaction that goes to the shared repository and
     * holds a value larger than its PDP id puts there, else {@code null}.
     * Guarded by {@link #lock}.
     */
    private @Nullable ValueTooLarge tooLargeForShared(AttributeRepository repository, @Nullable String pdpId,
            Transaction transaction) {
        if (repository != shared || pdpId == null) {
            return null;
        }
        val maxValueBytes = sharedMaxValueBytes.getOrDefault(pdpId, ValueLimit.DEFAULT_MAX_VALUE_BYTES);
        if (ValueLimit.fits(transaction.operations(), maxValueBytes)) {
            return null;
        }
        return new ValueTooLarge(maxValueBytes);
    }

    private static @Nullable String pdpIdOf(Transaction transaction) {
        val operations = transaction.operations();
        return operations.isEmpty() ? null : operations.getFirst().address().pdpId();
    }

    /** What is subscribed for one PDP id. Guarded by {@link #lock}. */
    private static final class Subscriptions {
        private final Map<AttributeAddress, Integer> counts  = new HashMap<>();
        private final List<Pending>                  pending = new ArrayList<>();
        /** Counts the replacements of the repository of the PDP id. */
        private int                                  generation;
    }

    /**
     * A subscription whose answer has not reached the listener yet, from the
     * generation it was subscribed in. Each is its own, also if another has
     * equal addresses.
     */
    private static final class Pending {
        private final Set<AttributeAddress>                           addresses;
        private final Consumer<Map<AttributeAddress, AttributeValue>> answer;
        private final int                                             generation;

        private Pending(Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer,
                int generation) {
            this.addresses  = addresses;
            this.answer     = answer;
            this.generation = generation;
        }
    }
}
