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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * An attribute repository that holds its attribute values in memory. They are
 * lost when the application ends.
 * <p>
 * One worker thread takes the jobs of the repository from one queue and alone
 * changes its state and reports to the listener and the callbacks: published
 * transactions, subscriptions, unsubscriptions, the end of a time to live and
 * closing. This gives the one order the repository guarantees. Only published
 * transactions count against the capacity of the queue. Every other job is
 * always accepted.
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
public final class InMemoryAttributeRepository implements AttributeRepository {

    static final String ERROR_CALLBACK_THREW              = "A callback of the attribute repository threw, which it must never do.";
    static final String ERROR_CAPACITY_NOT_POSITIVE       = "The capacity of an attribute repository must be at least one, got %d.";
    static final String ERROR_CLOSED                      = "The attribute repository is closed.";
    static final String ERROR_JOB_FAILED                  = "The attribute repository failed to perform a job and goes on with the next one.";
    static final String ERROR_LISTENER_ALREADY_REGISTERED = "The attribute repository already has a listener.";
    static final String ERROR_LISTENER_THREW              = "The listener of the attribute repository threw, which it must never do.";
    static final String ERROR_NO_LISTENER                 = "The attribute repository has no listener. Register one before subscribing.";
    static final String ERROR_WORKER_INTERRUPTED          = "The worker of the attribute repository was interrupted, which only code it calls can cause. It goes on.";
    static final String WARN_TRANSACTION_REJECTED         = "The attribute repository rejected a transaction published without a callback: {}";

    /** The number of waiting transactions a repository accepts by default. */
    public static final int DEFAULT_CAPACITY = 1024;

    private static final Duration      LOG_INTERVAL    = Duration.ofMinutes(1);
    private static final PublishResult REJECTED_CLOSED = new Rejected(CLOSED);
    private static final PublishResult REJECTED_FULL   = new Rejected(QUEUE_FULL);
    private static final Unavailable   UNAVAILABLE     = new Unavailable(Value.error(ERROR_CLOSED));

    private final int                                 capacity;
    private final ReentrantLock                       handOver            = new ReentrantLock();
    private final BlockingQueue<Job>                  jobs                = new LinkedBlockingQueue<>();
    private final DelayQueue<Expiry>                  expiries            = new DelayQueue<>();
    private final AtomicInteger                       waitingTransactions = new AtomicInteger();
    private final AtomicReference<RepositoryListener> listener            = new AtomicReference<>();
    private final RateLimitedLogger                   callbackFailureLog  = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   listenerFailureLog  = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   jobFailureLog       = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   rejectionLog        = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   interruptLog        = new RateLimitedLogger(log, LOG_INTERVAL);
    private final Thread                              timeToLiveWorker;

    /** Guarded by {@link #handOver}. Set by close. No transaction is accepted afterwards. */
    private boolean closed;

    /** Guarded by {@link #handOver}. Set by the worker when it ends. No job is accepted afterwards. */
    private boolean stopped;

    /** Changed by the worker only. */
    private final Map<AttributeAddress, StoredValue> values             = new HashMap<>();
    private final Map<AttributeAddress, Integer>     subscriptionCounts = new HashMap<>();
    private long                                     sequenceNumber;

    /**
     * A repository that accepts {@link #DEFAULT_CAPACITY} waiting transactions.
     */
    public InMemoryAttributeRepository() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * @param capacity how many waiting transactions the repository accepts
     * @throws IllegalArgumentException if the capacity is less than one
     */
    public InMemoryAttributeRepository(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException(ERROR_CAPACITY_NOT_POSITIVE.formatted(capacity));
        }
        this.capacity         = capacity;
        this.timeToLiveWorker = Thread.ofVirtual().name("attribute-repository-time-to-live")
                .inheritInheritableThreadLocals(false).start(this::handOverDue);
        Thread.ofVirtual().name("attribute-repository-worker").inheritInheritableThreadLocals(false).start(this::work);
    }

    @Override
    public void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback) {
        val rejection = handOverTransaction(new Apply(transaction, callback));
        if (rejection != null) {
            tellOnCaller(callback, rejection);
        }
    }

    @Override
    public void publish(@NonNull Transaction transaction) {
        publish(transaction, this::logRejection);
    }

    @Override
    public void registerListener(@NonNull RepositoryListener listener) {
        if (!this.listener.compareAndSet(null, listener)) {
            throw new IllegalStateException(ERROR_LISTENER_ALREADY_REGISTERED);
        }
    }

    @Override
    public void subscribe(@NonNull Set<AttributeAddress> addresses,
            @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        requireListener();
        val subscription = new Subscribe(Set.copyOf(addresses), answer);
        if (!handOverUnlessStopped(subscription)) {
            tellOnCaller(answer, unavailable(subscription.addresses()));
        }
    }

    @Override
    public void unsubscribe(@NonNull Set<AttributeAddress> addresses) {
        requireListener();
        handOverUnlessClosed(new Unsubscribe(Set.copyOf(addresses)));
    }

    @Override
    public void close() {
        handOver.lock();
        try {
            if (!closed) {
                closed = true;
                jobs.add(new Close());
            }
        } finally {
            handOver.unlock();
        }
    }

    private @Nullable PublishResult handOverTransaction(Apply apply) {
        handOver.lock();
        try {
            if (closed) {
                return REJECTED_CLOSED;
            }
            if (waitingTransactions.get() >= capacity) {
                return REJECTED_FULL;
            }
            waitingTransactions.incrementAndGet();
            jobs.add(apply);
            return null;
        } finally {
            handOver.unlock();
        }
    }

    private boolean handOverUnlessClosed(Job job) {
        handOver.lock();
        try {
            if (closed) {
                return false;
            }
            jobs.add(job);
            return true;
        } finally {
            handOver.unlock();
        }
    }

    /**
     * Hands over a subscription also after close, so that its answer keeps its
     * place in the order while the worker still performs jobs accepted before.
     * The worker answers it as unavailable when it closes down.
     */
    private boolean handOverUnlessStopped(Subscribe subscription) {
        handOver.lock();
        try {
            if (stopped) {
                return false;
            }
            jobs.add(subscription);
            return true;
        } finally {
            handOver.unlock();
        }
    }

    private void requireListener() {
        if (listener.get() == null) {
            throw new IllegalStateException(ERROR_NO_LISTENER);
        }
    }

    private void logRejection(PublishResult result) {
        if (result instanceof Rejected(var reason)) {
            rejectionLog.warn(WARN_TRANSACTION_REJECTED, reason);
        }
    }

    private void work() {
        var running = true;
        while (running) {
            try {
                running = perform(jobs.take());
            } catch (InterruptedException e) {
                logContained(interruptLog, ERROR_WORKER_INTERRUPTED, e);
            }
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
            case Close ignored           -> {
                closeDown();
                return false;
            }
            }
        } catch (Throwable e) { // NOSONAR the worker must outlive every failure, an Error included
            logContained(jobFailureLog, ERROR_JOB_FAILED, e);
            return !(job instanceof Close);
        }
        return true;
    }

    private void apply(Apply apply) {
        waitingTransactions.decrementAndGet();
        val sequence = ++sequenceNumber;
        val before   = new HashMap<AttributeAddress, AttributeValue>();
        val limited  = new HashMap<AttributeAddress, Duration>();
        for (val operation : apply.transaction().operations()) {
            val address = operation.address();
            before.putIfAbsent(address, valueAt(address));
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                values.put(address, new StoredValue(value, sequence));
                if (timeToLive instanceof Limited(var duration)) {
                    limited.put(address, duration);
                } else {
                    limited.remove(address);
                }
            }
            case Remove ignored                              -> {
                values.remove(address);
                limited.remove(address);
            }
            }
        }
        scheduleEnds(limited, sequence);
        report(changesSince(before));
        tell(apply.callback(), APPLIED);
    }

    /**
     * Schedules one end per distinct time to live of the transaction, counted
     * from now, the moment the transaction takes effect.
     */
    private void scheduleEnds(Map<AttributeAddress, Duration> limited, long sequence) {
        val byDuration = new HashMap<Duration, Set<AttributeAddress>>();
        limited.forEach((address, duration) -> byDuration.computeIfAbsent(duration, d -> new HashSet<>()).add(address));
        val now = System.nanoTime();
        byDuration.forEach((duration, addresses) -> expiries
                .add(new Expiry(now + duration.toNanos(), sequence, Set.copyOf(addresses))));
    }

    private void expire(Expire expire) {
        val before = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : expire.addresses()) {
            val stored = values.get(address);
            if (stored != null && stored.sequenceNumber() == expire.sequenceNumber()) {
                before.put(address, new Present(stored.value()));
                values.remove(address);
            }
        }
        report(changesSince(before));
    }

    private void subscribe(Subscribe subscription) {
        val answer = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : subscription.addresses()) {
            subscriptionCounts.merge(address, 1, Integer::sum);
            answer.put(address, valueAt(address));
        }
        tell(subscription.answer(), Map.copyOf(answer));
    }

    private void unsubscribe(Unsubscribe unsubscribe) {
        for (val address : unsubscribe.addresses()) {
            subscriptionCounts.computeIfPresent(address, (ignored, count) -> count > 1 ? count - 1 : null);
        }
    }

    /**
     * Reports every subscribed address unavailable, stops the time to live
     * thread and refuses every job still waiting: transactions as closed,
     * subscriptions with an unavailable answer. Only once the queue is empty is
     * the worker marked stopped, so that a subscription handed over meanwhile,
     * even by an answer being told, is still answered in its order.
     */
    private void closeDown() {
        report(unavailable(subscriptionCounts.keySet()));
        subscriptionCounts.clear();
        values.clear();
        expiries.clear();
        timeToLiveWorker.interrupt();
        do {
            for (var job = jobs.poll(); job != null; job = jobs.poll()) {
                refuse(job);
            }
        } while (!stopIfNothingWaits());
    }

    private boolean stopIfNothingWaits() {
        handOver.lock();
        try {
            stopped = jobs.isEmpty();
            return stopped;
        } finally {
            handOver.unlock();
        }
    }

    private void refuse(Job job) {
        if (job instanceof Apply apply) {
            waitingTransactions.decrementAndGet();
            tell(apply.callback(), REJECTED_CLOSED);
        } else if (job instanceof Subscribe subscription) {
            tell(subscription.answer(), unavailable(subscription.addresses()));
        }
    }

    private AttributeValue valueAt(AttributeAddress address) {
        val stored = values.get(address);
        return stored == null ? ABSENT : new Present(stored.value());
    }

    /**
     * @return the new attribute value of every subscribed address whose value
     * differs from the one before
     */
    private Map<AttributeAddress, AttributeValue> changesSince(Map<AttributeAddress, AttributeValue> before) {
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        before.forEach((address, previous) -> {
            if (subscriptionCounts.containsKey(address)) {
                val current = valueAt(address);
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

    private void report(Map<AttributeAddress, AttributeValue> changes) {
        if (changes.isEmpty()) {
            return;
        }
        try {
            listener.get().onChange(changes);
        } catch (Throwable e) { // NOSONAR foreign code must not stop the worker, an Error included
            logContained(listenerFailureLog, ERROR_LISTENER_THREW, e);
        }
        // The listener may have left the flag set. The next foreign code must not see it.
        Thread.interrupted();
    }

    /** Tells a result on the worker and clears an interrupt flag the callback left set. */
    private <T> void tell(Consumer<T> callback, T result) {
        callContained(callback, result);
        Thread.interrupted();
    }

    /**
     * Tells a result on the caller. An interrupt flag the callback set is
     * cleared, one the caller had set before is kept.
     */
    private <T> void tellOnCaller(Consumer<T> callback, T result) {
        val interruptedBefore = Thread.currentThread().isInterrupted();
        callContained(callback, result);
        if (!interruptedBefore) {
            Thread.interrupted();
        }
    }

    private <T> void callContained(Consumer<T> callback, T result) {
        try {
            callback.accept(result);
        } catch (Throwable e) { // NOSONAR foreign code must not stop the worker or escape to the caller
            logContained(callbackFailureLog, ERROR_CALLBACK_THREW, e);
        }
    }

    /**
     * Logs a failure of foreign code. A failure that cannot even be logged, for
     * example because reading its message throws, is logged without it. A log
     * backend that fails as well is ignored, since nothing is left to report it
     * to, and it must not stop the worker or escape to the caller.
     */
    private static void logContained(RateLimitedLogger failureLog, String message, Throwable failure) {
        try {
            failureLog.error(message, failure);
        } catch (Throwable unloggable) { // NOSONAR logging a foreign failure must not stop the worker either
            logWithoutFailure(message);
        }
    }

    private static void logWithoutFailure(String message) {
        try {
            log.error(message);
        } catch (Throwable ignored) { // NOSONAR a failing log backend has nowhere left to be reported
            // Deliberately empty.
        }
    }

    /**
     * Waits for the end of each limited time to live and hands over the job to
     * end it. Stops when the repository is closed.
     */
    private void handOverDue() {
        try {
            while (true) {
                val due = expiries.take();
                if (!handOverUnlessClosed(new Expire(due.addresses(), due.sequenceNumber()))) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record StoredValue(Value value, long sequenceNumber) {}

    private sealed interface Job permits Apply, Subscribe, Unsubscribe, Expire, Close {
    }

    private record Apply(Transaction transaction, Consumer<PublishResult> callback) implements Job {}

    private record Subscribe(Set<AttributeAddress> addresses, Consumer<Map<AttributeAddress, AttributeValue>> answer)
            implements Job {}

    private record Unsubscribe(Set<AttributeAddress> addresses) implements Job {}

    private record Expire(Set<AttributeAddress> addresses, long sequenceNumber) implements Job {}

    private record Close() implements Job {}

    /**
     * The end of the limited time to live of the values a transaction put.
     * Ordered by deadline, then by sequence number. Deadlines are
     * {@link System#nanoTime()} values and are compared by their difference.
     */
    private record Expiry(long deadline, long sequenceNumber, Set<AttributeAddress> addresses) implements Delayed {

        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(deadline - System.nanoTime(), NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            if (other instanceof Expiry(var otherDeadline, var otherSequenceNumber, var ignored)) {
                val byDeadline = Long.signum(deadline - otherDeadline);
                return byDeadline != 0 ? byDeadline : Long.compare(sequenceNumber, otherSequenceNumber);
            }
            return Long.compare(getDelay(NANOSECONDS), other.getDelay(NANOSECONDS));
        }
    }
}
