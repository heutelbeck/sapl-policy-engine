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
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import io.sapl.api.model.Value;
import io.sapl.api.stream.EngineThreads;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.pdp.configuration.source.PdpIdValidator.requireValidPdpId;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * An attribute repository that holds its attribute values in memory. They are
 * lost when the application ends.
 * <p>
 * One worker thread takes the jobs of the repository from one queue and alone
 * changes its state and reports to the listener and the callbacks: published
 * transactions, subscriptions, unsubscriptions, reads, the end of a time to
 * live and closing. This gives the one order the repository guarantees. Only
 * published transactions count against the capacity of the queue. Every other
 * job is always accepted. A read waits for the worker, so a listener or a
 * callback of this repository never reads from it.
 * <p>
 * A transaction with a value larger than the value limit of the repository is
 * rejected on the caller as {@link PublishResult.ValueTooLarge}. A value
 * counts as {@link AttributeRepository#fits} tells.
 * <p>
 * It holds the values and the subscriptions of each PDP id apart. The same
 * address under two PDP ids is two values, and a transaction, a subscription
 * or the end of a time to live under one PDP id changes and tells nothing
 * under another. It lists the values of a PDP id ordered by attribute name,
 * then by entity, then by arguments.
 * <p>
 * Every transaction gets a sequence number, and every value carries the
 * sequence number of the transaction that put it. A second thread waits for
 * the end of each limited time to live and only hands over a job to the
 * worker: remove the values at these addresses if they still carry this
 * sequence number. A value put again in the meantime carries a newer sequence
 * number and stays. A value ends when this job takes effect, so reading never
 * checks a deadline.
 * <p>
 * The end of a time to live that no longer applies stays waiting until its
 * deadline and then changes nothing. So the number of waiting ends at one
 * address grows with the rate of puts there times the time to live.
 * <p>
 * The listener runs on the worker, a callback on the worker or on the caller.
 * Whatever they throw is caught and logged, and an interrupt flag they leave
 * set is cleared, so that nothing they do can stop the worker or reach the
 * caller. An interrupt the caller had set before stays set. The worker ends
 * only by closing.
 *
 * @since 5.0.0
 */
@Slf4j
public final class InMemoryAttributeRepository implements AttributeRepository, AttributeRepositoryReader {

    static final String ERROR_CLOSED                       = "The attribute repository is closed.";
    static final String ERROR_INVALID_PAGE                 = "The offset must be at least zero and the limit at least one, but they are %d and %d.";
    static final String ERROR_JOB_FAILED                   = "The attribute repository failed to perform a job and goes on with the next one.";
    static final String ERROR_MAX_VALUE_BYTES_NOT_POSITIVE = "The most bytes of a value in an attribute repository must be at least one, but they are %d.";
    static final String ERROR_WORKER_INTERRUPTED           = "The worker of the attribute repository was interrupted, which only code it calls can cause. It goes on.";

    /** The number of waiting transactions a repository accepts by default. */
    public static final int DEFAULT_CAPACITY = 1024;

    private static final PublishResult REJECTED_CLOSED  = new Rejected(CLOSED);
    private static final PublishResult REJECTED_REFUSED = new Rejected(REFUSED);
    private static final Unavailable   UNAVAILABLE      = new Unavailable(Value.error(ERROR_CLOSED));

    private static final Comparator<AttributeAddress> ORDER = Comparator.comparing(AttributeAddress::name)
            .thenComparing(address -> String.valueOf(address.entity()))
            .thenComparing(address -> address.arguments().toString());

    private final RepositoryJobs<Job> jobs;
    private final int                 maxValueBytes;
    private final RepositoryCallbacks callbacks     = new RepositoryCallbacks(log);
    private final DelayQueue<Expiry>  expiries      = new DelayQueue<>();
    private final RateLimitedLogger   jobFailureLog = callbacks.rateLimited();
    private final RateLimitedLogger   interruptLog  = callbacks.rateLimited();
    private final Thread              timeToLiveWorker;

    /**
     * Changed by the worker only. Values and subscriptions are held per PDP
     * id, since an address does not name the PDP id it holds in. A PDP id
     * without values or without subscriptions has no entry.
     */
    private final Map<String, Map<AttributeAddress, StoredValue>> values             = new HashMap<>();
    private final Map<String, Map<AttributeAddress, Integer>>     subscriptionCounts = new HashMap<>();
    private long                                                  sequenceNumber;

    /**
     * A repository that accepts {@link #DEFAULT_CAPACITY} waiting transactions
     * and has the value limit {@link #DEFAULT_MAX_VALUE_BYTES}.
     */
    public InMemoryAttributeRepository() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * A repository with the value limit {@link #DEFAULT_MAX_VALUE_BYTES}.
     *
     * @param capacity how many waiting transactions the repository accepts
     * @throws IllegalArgumentException if the capacity is less than one
     */
    public InMemoryAttributeRepository(int capacity) {
        this(capacity, DEFAULT_MAX_VALUE_BYTES);
    }

    /**
     * @param capacity how many waiting transactions the repository accepts
     * @param maxValueBytes the value limit, the most bytes in UTF-8 of the
     * text of a value
     * @throws IllegalArgumentException if the capacity or the value limit is
     * less than one
     */
    public InMemoryAttributeRepository(int capacity, int maxValueBytes) {
        this.jobs = new RepositoryJobs<>(capacity);
        if (maxValueBytes < 1) {
            throw new IllegalArgumentException(ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(maxValueBytes));
        }
        this.maxValueBytes    = maxValueBytes;
        this.timeToLiveWorker = EngineThreads.virtual().name("attribute-repository-time-to-live")
                .inheritInheritableThreadLocals(false).start(this::handOverDue);
        EngineThreads.virtual().name("attribute-repository-worker").inheritInheritableThreadLocals(false)
                .start(this::work);
    }

    @Override
    public void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback) {
        if (!AttributeRepository.fits(transaction, maxValueBytes)) {
            callbacks.tellOnCaller(callback, new ValueTooLarge(maxValueBytes));
            return;
        }
        val rejection = jobs.handOverTransaction(new Apply(transaction, callback));
        if (rejection != null) {
            callbacks.tellOnCaller(callback, rejection);
        }
    }

    @Override
    public void publish(@NonNull Transaction transaction) {
        publish(transaction, callbacks::logRejection);
    }

    @Override
    public void registerListener(@NonNull RepositoryListener listener) {
        callbacks.registerListener(listener);
    }

    @Override
    public void subscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses,
            @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        callbacks.requireListener();
        requireValidPdpId(pdpId);
        val subscription = new Subscribe(pdpId, Set.copyOf(addresses), answer);
        if (!jobs.handOverUnlessStopped(subscription)) {
            callbacks.tellOnCaller(answer, unavailable(subscription.addresses()));
        }
    }

    @Override
    public void unsubscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses) {
        callbacks.requireListener();
        requireValidPdpId(pdpId);
        jobs.handOverUnlessClosed(new Unsubscribe(pdpId, Set.copyOf(addresses)));
    }

    @Override
    public AttributeValue get(@NonNull String pdpId, @NonNull AttributeAddress address) {
        requireValidPdpId(pdpId);
        return read(() -> valueAt(pdpId, address)).orElse(UNAVAILABLE);
    }

    @Override
    public SequencedMap<AttributeAddress, Value> list(@NonNull String pdpId, @NonNull AttributeFilter filter,
            int offset, int limit) {
        requireValidPdpId(pdpId);
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException(ERROR_INVALID_PAGE.formatted(offset, limit));
        }
        return read(() -> page(pdpId, filter, offset, limit))
                .orElseThrow(InMemoryAttributeRepository::unavailableToRead);
    }

    @Override
    public long count(@NonNull String pdpId, @NonNull AttributeFilter filter) {
        requireValidPdpId(pdpId);
        return read(() -> selected(pdpId, filter).count()).orElseThrow(InMemoryAttributeRepository::unavailableToRead);
    }

    @Override
    public void close() {
        jobs.close(new Close());
    }

    /**
     * Hands over a read to the worker and waits for its result.
     *
     * @return the result, or empty if the repository is closed
     */
    private <T> Optional<T> read(Supplier<T> query) {
        val read = new Read<>(query, new CompletableFuture<Optional<T>>());
        if (!jobs.handOverUnlessStopped(read)) {
            return Optional.empty();
        }
        return read.result().join();
    }

    private SequencedMap<AttributeAddress, Value> page(String pdpId, AttributeFilter filter, int offset, int limit) {
        val page    = new LinkedHashMap<AttributeAddress, Value>();
        val ofPdpId = valuesOf(pdpId);
        selected(pdpId, filter).sorted(ORDER).skip(offset).limit(limit)
                .forEach(address -> page.put(address, ofPdpId.get(address).value()));
        return Collections.unmodifiableSequencedMap(page);
    }

    private Stream<AttributeAddress> selected(String pdpId, AttributeFilter filter) {
        return valuesOf(pdpId).keySet().stream().filter(filter::matches);
    }

    private Map<AttributeAddress, StoredValue> valuesOf(String pdpId) {
        return values.getOrDefault(pdpId, Map.of());
    }

    private static AttributeRepositoryUnavailableException unavailableToRead() {
        return new AttributeRepositoryUnavailableException(ERROR_CLOSED);
    }

    /**
     * Performs the jobs until the repository is closed. However the worker
     * ends, it leaves the repository closed, refuses every job still waiting
     * and marks the queue stopped, so that nobody waits for a job that is
     * never performed. Only once the queue is empty is it marked stopped, so
     * that a subscription handed over meanwhile, even by an answer being told,
     * is still answered in its order.
     */
    private void work() {
        try {
            var running = true;
            while (running) {
                try {
                    running = perform(jobs.take());
                } catch (InterruptedException e) {
                    callbacks.logContained(interruptLog, ERROR_WORKER_INTERRUPTED, e);
                }
            }
        } finally {
            jobs.close(new Close());
            jobs.refuseUntilStopped(this::refuse);
        }
    }

    /**
     * @return false once the repository is closed and the worker stops
     */
    private boolean perform(Job job) {
        try {
            switch (job) {
            case Apply apply             -> apply(apply);
            case Subscribe subscription  -> subscribe(subscription);
            case Unsubscribe unsubscribe -> unsubscribe(unsubscribe);
            case Expire expire           -> expire(expire);
            case Read<?> read            -> read.answer();
            case Close ignored           -> {
                closeDown();
                return false;
            }
            }
        } catch (Throwable e) { // the worker must outlive every failure, an Error included
            callbacks.logContained(jobFailureLog, ERROR_JOB_FAILED, e);
            return !(job instanceof Close);
        }
        return true;
    }

    /**
     * Applies a transaction as a whole. What it changes is worked out before
     * any value changes. A transaction that fails there has changed nothing
     * and is rejected as refused.
     */
    private void apply(Apply apply) {
        jobs.transactionDone();
        final Effect effect;
        try {
            effect = effectOf(apply.transaction());
        } catch (Throwable e) { // the publisher must be answered after every failure, an Error included
            callbacks.logContained(jobFailureLog, ERROR_JOB_FAILED, e);
            callbacks.tell(apply.callback(), REJECTED_REFUSED);
            return;
        }
        val pdpId    = apply.transaction().pdpId();
        val sequence = ++sequenceNumber;
        val ofPdpId  = values.computeIfAbsent(pdpId, absent -> new HashMap<>());
        effect.after().forEach((address, value) -> {
            if (value instanceof Present(var present)) {
                ofPdpId.put(address, new StoredValue(present, sequence));
            } else {
                ofPdpId.remove(address);
            }
        });
        forgetIfEmpty(values, pdpId);
        scheduleEnds(pdpId, effect.limited(), sequence);
        callbacks.report(pdpId, effect.changes());
        callbacks.tell(apply.callback(), APPLIED);
    }

    /** Drops the entry of a PDP id that holds nothing any more. */
    private static <T> void forgetIfEmpty(Map<String, Map<AttributeAddress, T>> perPdpId, String pdpId) {
        perPdpId.computeIfPresent(pdpId, (ignored, ofPdpId) -> ofPdpId.isEmpty() ? null : ofPdpId);
    }

    /**
     * Works out what a transaction changes, without changing anything: the
     * attribute value of each of its addresses afterwards, the limited times
     * to live, and what the listener is to be told. All of it holds in the PDP
     * id of the transaction.
     */
    private Effect effectOf(Transaction transaction) {
        val pdpId   = transaction.pdpId();
        val after   = new HashMap<AttributeAddress, AttributeValue>();
        val limited = new HashMap<AttributeAddress, Duration>();
        for (val operation : transaction.operations()) {
            val address = operation.address();
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                after.put(address, new Present(value));
                if (timeToLive instanceof Limited(var duration)) {
                    limited.put(address, duration);
                } else {
                    limited.remove(address);
                }
            }
            case Remove ignored                              -> {
                after.put(address, ABSENT);
                limited.remove(address);
            }
            }
        }
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        after.forEach((address, value) -> {
            if (isSubscribed(pdpId, address) && !value.equals(valueAt(pdpId, address))) {
                changes.put(address, value);
            }
        });
        return new Effect(after, limited, Map.copyOf(changes));
    }

    /**
     * Schedules one end per distinct time to live of the transaction, counted
     * from now, the moment the transaction takes effect.
     */
    private void scheduleEnds(String pdpId, Map<AttributeAddress, Duration> limited, long sequence) {
        val byDuration = new HashMap<Duration, Set<AttributeAddress>>();
        limited.forEach((address, duration) -> byDuration.computeIfAbsent(duration, d -> new HashSet<>()).add(address));
        val now = System.nanoTime();
        byDuration.forEach((duration, addresses) -> expiries
                .add(new Expiry(now + duration.toNanos(), sequence, pdpId, Set.copyOf(addresses))));
    }

    private void expire(Expire expire) {
        val pdpId   = expire.pdpId();
        val ofPdpId = values.get(pdpId);
        if (ofPdpId == null) {
            return;
        }
        val before = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : expire.addresses()) {
            val stored = ofPdpId.get(address);
            if (stored != null && stored.sequenceNumber() == expire.sequenceNumber()) {
                before.put(address, new Present(stored.value()));
                ofPdpId.remove(address);
            }
        }
        forgetIfEmpty(values, pdpId);
        callbacks.report(pdpId, changesSince(pdpId, before));
    }

    private void subscribe(Subscribe subscription) {
        val pdpId  = subscription.pdpId();
        val counts = subscriptionCounts.computeIfAbsent(pdpId, absent -> new HashMap<>());
        val answer = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : subscription.addresses()) {
            counts.merge(address, 1, Integer::sum);
            answer.put(address, valueAt(pdpId, address));
        }
        forgetIfEmpty(subscriptionCounts, pdpId);
        callbacks.tell(subscription.answer(), Map.copyOf(answer));
    }

    private void unsubscribe(Unsubscribe unsubscribe) {
        val pdpId  = unsubscribe.pdpId();
        val counts = subscriptionCounts.get(pdpId);
        if (counts == null) {
            return;
        }
        for (val address : unsubscribe.addresses()) {
            counts.computeIfPresent(address, (ignored, count) -> count > 1 ? count - 1 : null);
        }
        forgetIfEmpty(subscriptionCounts, pdpId);
    }

    /**
     * Reports the subscribed addresses of every PDP id unavailable, one last
     * change per PDP id, and stops the time to live thread. The worker ends
     * after it and refuses every job still waiting.
     */
    private void closeDown() {
        subscriptionCounts.forEach((pdpId, counts) -> callbacks.report(pdpId, unavailable(counts.keySet())));
        subscriptionCounts.clear();
        values.clear();
        expiries.clear();
        timeToLiveWorker.interrupt();
    }

    /**
     * Refuses a job that waits when the worker ends: a transaction as closed, a
     * subscription with an unavailable answer. A refusal that fails does not
     * keep the jobs after it from their answer.
     */
    private void refuse(Job job) {
        try {
            if (job instanceof Apply(var ignored, var callback)) {
                jobs.transactionDone();
                callbacks.tell(callback, REJECTED_CLOSED);
            } else if (job instanceof Subscribe(var ignoredPdpId, var addresses, var answer)) {
                callbacks.tell(answer, unavailable(addresses));
            } else if (job instanceof Read<?> read) {
                read.refuse();
            }
        } catch (Throwable e) { // every waiting job must be answered, also after an Error
            callbacks.logContained(jobFailureLog, ERROR_JOB_FAILED, e);
        }
    }

    private AttributeValue valueAt(String pdpId, AttributeAddress address) {
        val stored = valuesOf(pdpId).get(address);
        return stored == null ? ABSENT : new Present(stored.value());
    }

    private boolean isSubscribed(String pdpId, AttributeAddress address) {
        return subscriptionCounts.getOrDefault(pdpId, Map.of()).containsKey(address);
    }

    /**
     * @return the new attribute value of every subscribed address of the PDP
     * id whose value differs from the one before
     */
    private Map<AttributeAddress, AttributeValue> changesSince(String pdpId,
            Map<AttributeAddress, AttributeValue> before) {
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        before.forEach((address, previous) -> {
            if (isSubscribed(pdpId, address)) {
                val current = valueAt(pdpId, address);
                if (!current.equals(previous)) {
                    changes.put(address, current);
                }
            }
        });
        return Map.copyOf(changes);
    }

    private static Map<AttributeAddress, AttributeValue> unavailable(Collection<AttributeAddress> addresses) {
        val result = new HashMap<AttributeAddress, AttributeValue>();
        addresses.forEach(address -> result.put(address, UNAVAILABLE));
        return Map.copyOf(result);
    }

    /**
     * Waits for the end of each limited time to live and hands over the job to
     * end it. Stops when the repository is closed.
     */
    private void handOverDue() {
        try {
            while (true) {
                val due = expiries.take();
                if (!jobs.handOverUnlessClosed(new Expire(due.pdpId(), due.addresses(), due.sequenceNumber()))) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record StoredValue(Value value, long sequenceNumber) {}

    /** What a transaction changes, worked out before it changes anything. */
    private record Effect(
            Map<AttributeAddress, AttributeValue> after,
            Map<AttributeAddress, Duration> limited,
            Map<AttributeAddress, AttributeValue> changes) {}

    private sealed interface Job permits Apply, Subscribe, Unsubscribe, Expire, Read, Close {
    }

    private record Apply(Transaction transaction, Consumer<PublishResult> callback) implements Job {}

    private record Subscribe(
            String pdpId,
            Set<AttributeAddress> addresses,
            Consumer<Map<AttributeAddress, AttributeValue>> answer) implements Job {}

    private record Unsubscribe(String pdpId, Set<AttributeAddress> addresses) implements Job {}

    private record Expire(String pdpId, Set<AttributeAddress> addresses, long sequenceNumber) implements Job {}

    /**
     * A read whose result the caller waits for. The result is always completed,
     * empty if the read is refused or fails, so that the caller never waits
     * forever.
     */
    private record Read<T>(Supplier<T> query, CompletableFuture<Optional<T>> result) implements Job {

        void answer() {
            try {
                result.complete(Optional.of(query.get()));
            } finally {
                refuse();
            }
        }

        void refuse() {
            result.complete(Optional.empty());
        }
    }

    private record Close() implements Job {}

    /**
     * The end of the limited time to live of the values a transaction put.
     * Ordered by deadline, then by sequence number. Deadlines are
     * {@link System#nanoTime()} values and are compared by their difference.
     */
    private record Expiry(long deadline, long sequenceNumber, String pdpId, Set<AttributeAddress> addresses)
            implements Delayed {

        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(deadline - System.nanoTime(), NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            if (other instanceof Expiry(var otherDeadline, var otherSequenceNumber, var ignoredPdpId, var ignored)) {
                val byDeadline = Long.signum(deadline - otherDeadline);
                return byDeadline == 0 ? Long.compare(sequenceNumber, otherSequenceNumber) : byDeadline;
            }
            return Long.compare(getDelay(NANOSECONDS), other.getDelay(NANOSECONDS));
        }
    }
}
