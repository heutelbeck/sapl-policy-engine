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
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RepositoryCallbacks;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * An attribute repository that routes each PDP id to the attribute repository
 * instance it uses. The instances belong to the node, which builds them at
 * start. Several PDP ids share an instance. A PDP id without an accepted
 * configuration uses no instance: its attributes are unavailable, its
 * transactions are rejected, and no instance gets anything of it. A
 * transaction and a subscription belong to one PDP id, so each goes to
 * exactly one instance.
 * <p>
 * The instance {@value AttributeRepositoryInstances#VOLATILE} keeps its values
 * in memory and does not limit their size itself. A transaction for it with a
 * value larger than its limit, counted in bytes of the text of a value for
 * the database in UTF-8, is rejected as {@link PublishResult.ValueTooLarge}
 * before it reaches the instance. Every other instance limits its values
 * itself.
 * <p>
 * The instance of a PDP id can change while it runs. The subscribed addresses
 * of the PDP id are then subscribed at the new instance, and its answer
 * reaches the listener as a change. A subscription whose answer the instance
 * before did not give yet is answered from the new one. From the change on,
 * nothing the instance before tells about the PDP id reaches the listener any
 * more. No instance is closed by a change, and the values of the PDP id stay
 * in the instance before.
 * <p>
 * The answers, changes and results of all instances reach the listener and
 * the callbacks on one thread, in the order the multiplexer took them in. So
 * the answer of a new instance can never overtake what the one before told.
 * <p>
 * A read goes to the instance the PDP id uses at the moment.
 *
 * @since 5.0.0
 */
@Slf4j
public final class MultiplexingAttributeRepository implements AttributeRepository, AttributeRepositoryReader {

    static final String ERROR_NOT_AN_INSTANCE = "The attribute repository instance %s is no instance of this multiplexer.";
    static final String ERROR_NOT_READABLE    = "The attribute repository of the PDP id %s cannot be read.";

    private final AttributeRepositoryInstances instances;
    private final InMemoryAttributeRepository  closedRepository = new InMemoryAttributeRepository(1);
    private final RepositoryCallbacks          callbacks        = new RepositoryCallbacks(log);
    private final ReentrantLock                lock             = new ReentrantLock();
    private final ExecutorService              delivery         = Executors
            .newSingleThreadExecutor(EngineThreads.virtual().factory());

    /** Guarded by {@link #lock}. The instance of every PDP id with an accepted configuration. */
    private final Map<String, AttributeRepository> routes = new HashMap<>();

    /** Guarded by {@link #lock}. What is subscribed per PDP id. */
    private final Map<String, Subscriptions> subscriptions = new HashMap<>();

    /** Guarded by {@link #lock}. */
    private boolean closed;

    /** Guarded by {@link #lock}. Set once every repository has told its last change after close. */
    private boolean deliveryStopped;

    /**
     * @param instances the instances, each a repository without a listener.
     * The multiplexer registers its listener on each and closes them
     */
    public MultiplexingAttributeRepository(@NonNull AttributeRepositoryInstances instances) {
        this.instances = instances;
        for (val instance : instances.all()) {
            val repository = instance.repository();
            repository.registerListener(changes -> changed(repository, changes));
        }
        closedRepository.registerListener(changes -> changed(closedRepository, changes));
        closedRepository.close();
    }

    /**
     * Lets a PDP id use an instance from now on. The instance it used before
     * stays open. After {@link #close()} nothing changes.
     *
     * @param pdpId the PDP id
     * @param instance one of the instances of the multiplexer
     * @throws IllegalArgumentException if the PDP id is no valid PDP id, or the
     * instance is not one of the multiplexer
     */
    public void use(@NonNull String pdpId, @NonNull AttributeRepositoryInstance instance) {
        AttributeAddress.requireValidPdpId(pdpId);
        if (!instances.all().contains(instance)) {
            throw new IllegalArgumentException(ERROR_NOT_AN_INSTANCE.formatted(instance.name()));
        }
        lock.lock();
        try {
            if (closed) {
                return;
            }
            replace(pdpId, repositoryOf(pdpId), instance.repository());
            routes.put(pdpId, instance.repository());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Takes the instance from a PDP id whose configuration was removed. Its
     * subscribed attributes become unavailable, and its values stay in the
     * instance it used.
     *
     * @param pdpId the PDP id
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    public void remove(@NonNull String pdpId) {
        AttributeAddress.requireValidPdpId(pdpId);
        lock.lock();
        try {
            val before = routes.remove(pdpId);
            if (before != null && !closed) {
                replace(pdpId, before, repositoryOf(pdpId));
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
            val tooLarge   = tooLargeForVolatile(repository, transaction);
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
            val tooLarge   = tooLargeForVolatile(repository, transaction);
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
     * Closes every instance. Their last changes still reach the listener.
     */
    @Override
    public void close() {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            val all = new ArrayList<AttributeRepository>();
            instances.all().forEach(instance -> all.add(instance.repository()));
            all.add(closedRepository);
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
     * Counts the change of the instance of a PDP id, so that no answer the
     * instance before still gives counts any more. Subscribes the addresses of
     * the PDP id at the new instance, as often as each is subscribed, and takes
     * the instance before off them. The first answer of the new instance also
     * holds the addresses of the subscriptions the instance before left open
     * that are no longer subscribed. Guarded by {@link #lock}.
     */
    private void replace(String pdpId, AttributeRepository before, AttributeRepository after) {
        val subscribed = subscriptions.get(pdpId);
        if (before == after || subscribed == null) {
            return;
        }
        val generation = ++subscribed.generation;
        val levels     = levels(subscribed.counts);
        val onlyOpen   = openAddressesNotSubscribed(subscribed);
        val toAnswer   = new HashSet<>(onlyOpen);
        if (!levels.isEmpty()) {
            toAnswer.addAll(levels.getFirst());
        }
        if (toAnswer.isEmpty()) {
            return;
        }
        after.subscribe(Set.copyOf(toAnswer), values -> caughtUp(subscribed, generation, values));
        if (!onlyOpen.isEmpty()) {
            after.unsubscribe(onlyOpen);
        }
        for (var level = 1; level < levels.size(); level++) {
            after.subscribe(levels.get(level), ignored -> {});
        }
        levels.forEach(before::unsubscribe);
    }

    /** The addresses of the subscriptions without an answer that are no longer subscribed. */
    private static Set<AttributeAddress> openAddressesNotSubscribed(Subscriptions subscribed) {
        val addresses = new HashSet<AttributeAddress>();
        subscribed.pending.forEach(open -> addresses.addAll(open.addresses));
        addresses.removeAll(subscribed.counts.keySet());
        return Set.copyOf(addresses);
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
            if (!change.isEmpty()) {
                deliver(() -> callbacks.report(change));
            }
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

    /**
     * The instance a PDP id uses, or the closed repository for a PDP id
     * without one and for nothing of a PDP id. Guarded by {@link #lock}.
     */
    private AttributeRepository repositoryOf(@Nullable String pdpId) {
        val route = pdpId == null ? null : routes.get(pdpId);
        return route == null ? closedRepository : route;
    }

    /**
     * The rejection of a transaction that goes to the instance
     * {@value AttributeRepositoryInstances#VOLATILE} and holds a value larger
     * than its limit, else {@code null}. Guarded by {@link #lock}.
     */
    private @Nullable ValueTooLarge tooLargeForVolatile(AttributeRepository repository, Transaction transaction) {
        if (!instances.isVolatile(repository)) {
            return null;
        }
        val maxValueBytes = instances.volatileMaxValueBytes();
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
        /** Counts the changes of the instance of the PDP id. */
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
