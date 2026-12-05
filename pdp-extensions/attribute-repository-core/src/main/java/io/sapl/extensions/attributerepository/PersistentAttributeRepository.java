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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.RepositoryStore.RecordedTransaction;
import io.sapl.extensions.attributerepository.RepositoryStore.StoreRead;
import io.sapl.extensions.attributerepository.RepositoryStore.StoredValue;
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
 * An attribute repository that keeps its attribute values in a database, so
 * that several applications share them and they outlive each application.
 * <p>
 * One worker thread takes the jobs of the repository from one queue and alone
 * talks to the database, changes the state of the repository and reports to
 * the listener and the callbacks: published transactions, subscriptions,
 * unsubscriptions, new transactions in the database, the end of a time to live
 * and closing. This gives the one order the repository guarantees. Only
 * published transactions that wait count against the capacity of the queue.
 * <p>
 * The repository remembers the attribute value of every subscribed address and
 * the sequence number of the last transaction it has seen per PDP id. It
 * learns of new transactions from hints of the database and at an interval,
 * reads their records in order and reports each that changed a subscribed
 * address as one change. A transaction of another application takes its place
 * in the order when the repository reads its record. An address unsubscribed
 * before then does not see it. Before the repository answers a subscription it
 * reads the values at one point of the order of their PDP id, and first
 * reports the transactions up to this point. So a subscriber never sees a
 * combination of values of one PDP id the database never held.
 * <p>
 * The order holds per PDP id. Transactions of different PDP ids are
 * independent: the database does not order them against each other, and a
 * subscription to addresses of several PDP ids reads each PDP id at its own
 * point.
 * <p>
 * Before it answers a subscription, the repository reports all transactions of
 * its PDP id it has not seen up to the point of the read, in one go. While it
 * does, every other job waits, those of other PDP ids included. This takes
 * long only if the repository is behind by many transactions, as after a bulk
 * import by another application.
 * <p>
 * The database decides when a value ends. The repository knows how long the
 * values at subscribed addresses live and asks the database to end them when
 * they are due. The end arrives as a recorded transaction like any other. If
 * the database still holds the value, the repository asks again shortly after.
 * <p>
 * If the database cannot be reached, the repository reports every subscribed
 * address unavailable and answers subscriptions so. It holds the published
 * transactions and performs them in order once the database can be reached
 * again. Then it reads the attribute values of all subscribed addresses and
 * reports what changed. Changes in between are not reported one by one. The
 * same happens if the database no longer holds records the repository would
 * need. On close it tries the held transactions once more.
 * <p>
 * The listener and every callback run on the worker, or a callback on the
 * caller. Whatever they throw is caught and logged, and an interrupt flag they
 * leave set is cleared. The worker ends only by closing.
 *
 * @since 5.0.0
 */
@Slf4j
public final class PersistentAttributeRepository implements AttributeRepository {

    static final String ERROR_CALLBACK_THREW              = "A callback of the attribute repository threw, which it must never do.";
    static final String ERROR_CAPACITY_NOT_POSITIVE       = "The capacity of an attribute repository must be at least one, got %d.";
    static final String ERROR_CLOSED                      = "The attribute repository is closed.";
    static final String ERROR_DATABASE_FAILED             = "The attribute repository cannot use its database and tries again in {} ms: {}";
    static final String ERROR_DATABASE_UNREACHABLE        = "The database of the attribute repository cannot be reached.";
    static final String ERROR_DURATION_NOT_POSITIVE       = "The %s of an attribute repository must be longer than zero.";
    static final String ERROR_JOB_FAILED                  = "The attribute repository failed to perform a job and goes on with the next one.";
    static final String ERROR_LISTENER_ALREADY_REGISTERED = "The attribute repository already has a listener.";
    static final String ERROR_LISTENER_THREW              = "The listener of the attribute repository threw, which it must never do.";
    static final String ERROR_NO_LISTENER                 = "The attribute repository has no listener. Register one before subscribing.";
    static final String ERROR_OUTCOME_UNKNOWN             = "The attribute repository closed before it learned whether a transaction took effect. It reports it as rejected, but the database may hold it.";
    static final String ERROR_RETRY_DELAYS_UNORDERED      = "The first retry delay of an attribute repository must not be longer than the longest.";
    static final String ERROR_STORE_CLOSE_FAILED          = "The database of the attribute repository failed to close.";
    static final String ERROR_WORKER_INTERRUPTED          = "The worker of the attribute repository was interrupted, which only code it calls can cause. It goes on.";
    static final String WARN_RECORDS_MISSING              = "The database no longer holds transactions of PDP id {} the attribute repository has not seen, or cannot read one. It reports the current attribute values instead.";
    static final String WARN_TRANSACTION_REJECTED         = "The attribute repository rejected a transaction published without a callback: {}";

    /** The number of waiting transactions a repository accepts by default. */
    public static final int DEFAULT_CAPACITY = 1024;

    /** How often the repository looks for new transactions by default. */
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(1);

    /** How long the repository waits before it tries the database again, at first. */
    public static final Duration DEFAULT_FIRST_RETRY_DELAY = Duration.ofMillis(500);

    /** How long the repository waits at most before it tries the database again. */
    public static final Duration DEFAULT_MAX_RETRY_DELAY = Duration.ofSeconds(30);

    private static final Duration      DUE_AGAIN_DELAY = Duration.ofMillis(50);
    private static final Duration      LONGEST_WAIT    = Duration.ofDays(365);
    private static final int           PAGES_PER_JOB   = 4;
    private static final Duration      LOG_INTERVAL    = Duration.ofMinutes(1);
    private static final PublishResult REJECTED_CLOSED = new Rejected(CLOSED);
    private static final PublishResult REJECTED_FULL   = new Rejected(QUEUE_FULL);
    private static final Unavailable   CLOSED_VALUE    = new Unavailable(Value.error(ERROR_CLOSED));
    private static final Unavailable   UNREACHABLE     = new Unavailable(Value.error(ERROR_DATABASE_UNREACHABLE));

    private final RepositoryStore                     store;
    private final int                                 capacity;
    private final long                                pollInterval;
    private final long                                firstRetryDelay;
    private final long                                maxRetryDelay;
    private final ReentrantLock                       handOver            = new ReentrantLock();
    private final BlockingQueue<Job>                  jobs                = new LinkedBlockingQueue<>();
    private final AtomicInteger                       waitingTransactions = new AtomicInteger();
    private final AtomicReference<RepositoryListener> listener            = new AtomicReference<>();
    private final Set<String>                         hintedPdpIds        = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean                       lookEverywhere      = new AtomicBoolean();
    private final Hints                               hints               = new Hints();
    private final RateLimitedLogger                   callbackFailureLog  = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   listenerFailureLog  = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   jobFailureLog       = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   rejectionLog        = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   interruptLog        = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   databaseFailureLog  = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger                   missingRecordsLog   = new RateLimitedLogger(log, LOG_INTERVAL);

    /** Guarded by {@link #handOver}. Set by close. No transaction is accepted afterwards. */
    private boolean closed;

    /** Guarded by {@link #handOver}. Set by the worker when it ends. No job is accepted afterwards. */
    private boolean stopped;

    /** Changed by the worker only. */
    private final Map<AttributeAddress, Integer>        subscriptionCounts = new HashMap<>();
    private final Map<AttributeAddress, AttributeValue> attributeValues    = new HashMap<>();
    private final Map<String, Integer>                  subscribedPerPdpId = new HashMap<>();
    private final Map<String, Long>                     sequenceNumbers    = new HashMap<>();
    private final Map<AttributeAddress, Deadline>       deadlines          = new HashMap<>();
    private final TreeSet<Deadline>                     deadlineOrder      = new TreeSet<>(Deadline.ORDER);
    private final Deque<Apply>                          held               = new ArrayDeque<>();
    private final Set<UUID>                             attempted          = new HashSet<>();
    private boolean                                     reachable          = true;
    private long                                        deadlinesCreated;
    private long                                        readStartedAt;
    private long                                        retryDelay;
    private long                                        nextRetry;
    private long                                        nextPoll;

    /**
     * A repository with the default capacity and timing.
     *
     * @param store the database
     */
    public PersistentAttributeRepository(@NonNull RepositoryStore store) {
        this(store, DEFAULT_CAPACITY, DEFAULT_POLL_INTERVAL, DEFAULT_FIRST_RETRY_DELAY, DEFAULT_MAX_RETRY_DELAY);
    }

    /**
     * @param store the database. The repository closes it when it is closed
     * @param capacity how many waiting transactions the repository accepts
     * @param pollInterval how often the repository looks for new transactions
     * without a hint of the database
     * @param firstRetryDelay how long the repository waits before it tries an
     * unreachable database again, at first. The wait doubles with each failure
     * @param maxRetryDelay the longest wait before the next try. A duration
     * longer than a year counts as a year
     * @throws IllegalArgumentException if the capacity is less than one, a
     * duration is not longer than zero, or the first retry delay is longer
     * than the longest
     */
    public PersistentAttributeRepository(@NonNull RepositoryStore store,
            int capacity,
            @NonNull Duration pollInterval,
            @NonNull Duration firstRetryDelay,
            @NonNull Duration maxRetryDelay) {
        if (capacity < 1) {
            throw new IllegalArgumentException(ERROR_CAPACITY_NOT_POSITIVE.formatted(capacity));
        }
        requirePositive(pollInterval, "poll interval");
        requirePositive(firstRetryDelay, "first retry delay");
        requirePositive(maxRetryDelay, "longest retry delay");
        if (firstRetryDelay.compareTo(maxRetryDelay) > 0) {
            throw new IllegalArgumentException(ERROR_RETRY_DELAYS_UNORDERED);
        }
        this.store           = store;
        this.capacity        = capacity;
        this.pollInterval    = cappedNanos(pollInterval);
        this.firstRetryDelay = cappedNanos(firstRetryDelay);
        this.maxRetryDelay   = cappedNanos(maxRetryDelay);
        this.nextPoll        = System.nanoTime() + this.pollInterval;
        store.watch(hints);
        Thread.ofVirtual().name("attribute-repository-worker").inheritInheritableThreadLocals(false).start(this::work);
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(ERROR_DURATION_NOT_POSITIVE.formatted(name));
        }
    }

    /** A duration in nanoseconds, at most {@link #LONGEST_WAIT}, so that adding it to a time never overflows. */
    private static long cappedNanos(Duration duration) {
        return duration.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT.toNanos() : duration.toNanos();
    }

    @Override
    public void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback) {
        val rejection = handOverTransaction(new Apply(UUID.randomUUID(), transaction, callback));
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
            tellOnCaller(answer, allOf(subscription.addresses(), CLOSED_VALUE));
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
                val job = jobs.poll(nanosUntilNextTimer(), NANOSECONDS);
                running = job == null || perform(job);
                if (running) {
                    performContained(this::runDueTimers);
                }
            } catch (InterruptedException e) {
                logContained(interruptLog, ERROR_WORKER_INTERRUPTED, e);
            }
        }
    }

    /**
     * @return false once the repository is closed and the worker stops
     */
    private boolean perform(Job job) {
        if (job instanceof Close) {
            performContained(this::closeDown);
            return false;
        }
        performContained(() -> {
            switch (job) {
            case Apply apply             -> apply(apply);
            case Subscribe subscription  -> subscribe(subscription);
            case Unsubscribe unsubscribe -> unsubscribe(unsubscribe);
            case Recorded recorded       -> recorded(recorded);
            case Close ignored           -> throw new IllegalStateException(ERROR_CLOSED);
            }
        });
        return true;
    }

    private void performContained(Runnable action) {
        try {
            action.run();
        } catch (Throwable e) { // NOSONAR the worker must outlive every failure, an Error included
            logContained(jobFailureLog, ERROR_JOB_FAILED, e);
        }
    }

    private long nanosUntilNextTimer() {
        val now  = System.nanoTime();
        var next = reachable ? nextPoll : nextRetry;
        if (reachable && !deadlineOrder.isEmpty() && deadlineOrder.first().at() - next < 0) {
            next = deadlineOrder.first().at();
        }
        return Math.max(0, next - now);
    }

    private void runDueTimers() {
        val now = System.nanoTime();
        if (!reachable) {
            if (now - nextRetry >= 0) {
                recover();
            }
            return;
        }
        endDueValues(now);
        if (reachable && now - nextPoll >= 0) {
            nextPoll = now + pollInterval;
            for (val pdpId : List.copyOf(sequenceNumbers.keySet())) {
                if (!reachable) {
                    return;
                }
                endDue(pdpId);
                catchUp(pdpId);
            }
        }
    }

    /**
     * Commits a transaction and reports it to the subscribed addresses before
     * it is answered, or holds it until the database can be reached.
     */
    private void apply(Apply apply) {
        held.addLast(apply);
        if (!reachable) {
            return;
        }
        val operations = apply.transaction().operations();
        if (!operations.isEmpty()) {
            final long sequenceNumber;
            try {
                sequenceNumber = commitHead();
            } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
                becomeUnreachable(e);
                return;
            }
            try {
                val pdpId = pdpIdOf(operations);
                if (!catchUpThrough(pdpId, sequenceNumber)) {
                    readAgainAfterMissingRecords(pdpId);
                }
            } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
                becomeUnreachable(e);
            }
        } else {
            held.removeFirst();
        }
        answer(apply, APPLIED);
    }

    /**
     * Commits the first held transaction, which stays held until the commit
     * succeeds.
     *
     * @return the sequence number of the transaction
     */
    private long commitHead() {
        val apply      = held.getFirst();
        val operations = apply.transaction().operations();
        attempted.add(apply.id());
        val sequenceNumber = store.commit(apply.id(), pdpIdOf(operations), lastOperationPerAddress(operations));
        attempted.remove(apply.id());
        held.removeFirst();
        return sequenceNumber;
    }

    /** Answers a transaction, which then no longer waits. */
    private void answer(Apply apply, PublishResult result) {
        waitingTransactions.decrementAndGet();
        tell(apply.callback(), result);
    }

    /** A later operation on an address decides its value, so only the last one is performed. */
    private static List<AttributeOperation> lastOperationPerAddress(List<AttributeOperation> operations) {
        val last = new LinkedHashMap<AttributeAddress, AttributeOperation>();
        for (val operation : operations) {
            last.remove(operation.address());
            last.put(operation.address(), operation);
        }
        return List.copyOf(last.values());
    }

    private static String pdpIdOf(List<AttributeOperation> operations) {
        return operations.getFirst().address().pdpId();
    }

    private void subscribe(Subscribe subscription) {
        val read   = new HashMap<AttributeAddress, StoredValue>();
        val readAt = new HashMap<String, Long>();
        if (reachable) {
            for (val group : byPdpId(subscription.addresses()).entrySet()) {
                if (!readAtOnePoint(group.getKey(), group.getValue(), read, readAt)) {
                    break;
                }
            }
        }
        val answer = new HashMap<AttributeAddress, AttributeValue>();
        for (val address : subscription.addresses()) {
            if (subscriptionCounts.merge(address, 1, Integer::sum) == 1) {
                subscribedPerPdpId.merge(address.pdpId(), 1, Integer::sum);
            }
            if (reachable) {
                remember(address, read.getOrDefault(address, StoredValue.ABSENT), readAt.get(address.pdpId()));
            } else {
                attributeValues.put(address, UNREACHABLE);
            }
            answer.put(address, attributeValues.get(address));
        }
        tell(subscription.answer(), Map.copyOf(answer));
    }

    /**
     * Reads the values of addresses of one PDP id at one point of its order
     * and reports the transactions up to this point to the addresses
     * subscribed before. If records up to this point are missing, it reads the
     * addresses subscribed before together with the new ones at a later point
     * instead, and reports the values of the addresses subscribed before as
     * changes.
     *
     * @return false if the database could not be reached
     */
    private boolean readAtOnePoint(String pdpId, Set<AttributeAddress> addresses,
            Map<AttributeAddress, StoredValue> read, Map<String, Long> readAt) {
        try {
            store.endDue(pdpId);
            var startedAt = System.nanoTime();
            var result    = store.read(pdpId, addresses);
            if (!sequenceNumbers.containsKey(pdpId)) {
                sequenceNumbers.put(pdpId, result.sequenceNumber());
            } else if (reachable && !catchUpThrough(pdpId, result.sequenceNumber())) {
                missingRecordsLog.warn(WARN_RECORDS_MISSING, pdpId);
                val together = new HashSet<>(subscribedAddressesOf(pdpId));
                together.addAll(addresses);
                startedAt     = System.nanoTime();
                readStartedAt = startedAt;
                result        = store.read(pdpId, together);
                sequenceNumbers.put(pdpId, result.sequenceNumber());
                reportChanges(result.values());
            }
            if (!reachable) {
                return false;
            }
            read.putAll(result.values());
            readAt.put(pdpId, startedAt);
            return true;
        } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
            becomeUnreachable(e);
            return false;
        }
    }

    private void unsubscribe(Unsubscribe unsubscribe) {
        for (val address : unsubscribe.addresses()) {
            val count = subscriptionCounts.get(address);
            if (count == null) {
                continue;
            }
            if (count > 1) {
                subscriptionCounts.put(address, count - 1);
                continue;
            }
            subscriptionCounts.remove(address);
            attributeValues.remove(address);
            forgetDeadline(address);
            val pdpId     = address.pdpId();
            val remaining = subscribedPerPdpId.merge(pdpId, -1, Integer::sum);
            if (remaining == 0) {
                subscribedPerPdpId.remove(pdpId);
                sequenceNumbers.remove(pdpId);
            }
        }
    }

    private void recorded(Recorded recorded) {
        if (recorded.pdpId() == null) {
            lookEverywhere.set(false);
            for (val pdpId : List.copyOf(sequenceNumbers.keySet())) {
                catchUp(pdpId);
            }
        } else {
            hintedPdpIds.remove(recorded.pdpId());
            catchUp(recorded.pdpId());
        }
    }

    /**
     * Reports the recorded transactions of a PDP id the repository has not
     * seen, page by page. After a few pages it hands the rest over as a new
     * job, so that a busy PDP id does not keep other jobs and close waiting.
     * Does nothing for a PDP id without subscribed addresses.
     */
    private void catchUp(String pdpId) {
        try {
            var more  = true;
            var pages = 0;
            while (more && reachable && sequenceNumbers.containsKey(pdpId)) {
                if (pages++ == PAGES_PER_JOB) {
                    hints.recorded(pdpId);
                    return;
                }
                readStartedAt = System.nanoTime();
                val recorded = store.transactionsAfter(pdpId, sequenceNumbers.get(pdpId), Long.MAX_VALUE);
                if (!recorded.complete()) {
                    readAgainAfterMissingRecords(pdpId);
                    return;
                }
                recorded.transactions().forEach(transaction -> report(pdpId, transaction));
                more = recorded.more();
            }
        } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
            becomeUnreachable(e);
        }
    }

    /**
     * Reports the recorded transactions of a PDP id up to a sequence number,
     * page by page, however many there are.
     *
     * @return false if records were missing, so that the values must be read
     * at a later point instead
     */
    private boolean catchUpThrough(String pdpId, long target) {
        while (reachable && sequenceNumbers.containsKey(pdpId) && sequenceNumbers.get(pdpId) < target) {
            readStartedAt = System.nanoTime();
            val recorded = store.transactionsAfter(pdpId, sequenceNumbers.get(pdpId), target);
            if (!recorded.complete() || recorded.transactions().isEmpty()) {
                return false;
            }
            for (val transaction : recorded.transactions()) {
                if (transaction.sequenceNumber() > target) {
                    return true;
                }
                report(pdpId, transaction);
            }
        }
        return true;
    }

    private void readAgainAfterMissingRecords(String pdpId) {
        missingRecordsLog.warn(WARN_RECORDS_MISSING, pdpId);
        readStartedAt = System.nanoTime();
        val result = store.read(pdpId, subscribedAddressesOf(pdpId));
        sequenceNumbers.put(pdpId, result.sequenceNumber());
        reportChanges(result.values());
    }

    private void endDue(String pdpId) {
        try {
            store.endDue(pdpId);
        } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
            becomeUnreachable(e);
        }
    }

    /**
     * Asks the database to end the values whose time to live has passed, and
     * reports the ends. A value the database does not end yet is due again
     * shortly after.
     */
    private void endDueValues(long now) {
        val pdpIds = new HashSet<String>();
        while (!deadlineOrder.isEmpty() && deadlineOrder.first().at() - now <= 0) {
            val due = deadlineOrder.first();
            pdpIds.add(due.address().pdpId());
            setDeadline(due.address(), now + DUE_AGAIN_DELAY.toNanos());
        }
        for (val pdpId : pdpIds) {
            if (!reachable) {
                return;
            }
            endDue(pdpId);
            catchUp(pdpId);
        }
    }

    private void setDeadline(AttributeAddress address, long at) {
        forgetDeadline(address);
        val deadline = new Deadline(at, deadlinesCreated++, address);
        deadlines.put(address, deadline);
        deadlineOrder.add(deadline);
    }

    private void forgetDeadline(AttributeAddress address) {
        val deadline = deadlines.remove(address);
        if (deadline != null) {
            deadlineOrder.remove(deadline);
        }
    }

    /**
     * Holds the published transactions until the database can be reached
     * again, and reports every subscribed address unavailable.
     */
    private void becomeUnreachable(Throwable failure) {
        if (reachable) {
            reachable  = false;
            retryDelay = firstRetryDelay;
            sequenceNumbers.clear();
            deadlines.clear();
            deadlineOrder.clear();
            val changes = new HashMap<AttributeAddress, AttributeValue>();
            for (val entry : attributeValues.entrySet()) {
                if (!UNREACHABLE.equals(entry.getValue())) {
                    changes.put(entry.getKey(), UNREACHABLE);
                    entry.setValue(UNREACHABLE);
                }
            }
            report(Map.copyOf(changes));
        } else {
            retryDelay = Math.min(retryDelay * 2, maxRetryDelay);
        }
        nextRetry = System.nanoTime() + retryDelay;
        logDatabaseFailure(failure);
    }

    /**
     * Logs the type of a failure of the database, not its message, which may
     * quote attribute values.
     */
    private void logDatabaseFailure(Throwable failure) {
        try {
            databaseFailureLog.error(ERROR_DATABASE_FAILED, NANOSECONDS.toMillis(retryDelay),
                    failure.getClass().getName());
        } catch (Throwable unloggable) { // NOSONAR a failing log backend must not stop the worker
            logWithoutFailure(ERROR_DATABASE_UNREACHABLE);
        }
    }

    /**
     * Performs the held transactions in order, reads the attribute values of
     * all subscribed addresses and reports what changed.
     */
    private void recover() {
        val committed = new ArrayList<Apply>();
        try {
            commitHeld(committed);
            val reads = new ArrayList<GroupRead>();
            for (val group : byPdpId(subscriptionCounts.keySet()).entrySet()) {
                store.endDue(group.getKey());
                val readAt = System.nanoTime();
                reads.add(new GroupRead(group.getKey(), readAt, store.read(group.getKey(), group.getValue())));
            }
            reachable = true;
            nextPoll  = System.nanoTime() + pollInterval;
            val changes = new HashMap<AttributeAddress, AttributeValue>();
            for (val groupRead : reads) {
                sequenceNumbers.put(groupRead.pdpId(), groupRead.read().sequenceNumber());
                readStartedAt = groupRead.readAt();
                takeOver(groupRead.read().values(), changes);
            }
            report(Map.copyOf(changes));
        } catch (Throwable e) { // NOSONAR every failure of the store is an outage, an Error included
            becomeUnreachable(e);
        } finally {
            committed.forEach(apply -> answer(apply, APPLIED));
        }
    }

    /** Commits the held transactions in order until one fails, which stays held. */
    private void commitHeld(List<Apply> committed) {
        while (!held.isEmpty()) {
            val apply = held.getFirst();
            if (apply.transaction().operations().isEmpty()) {
                held.removeFirst();
            } else {
                commitHead();
            }
            committed.add(apply);
        }
    }

    private Set<AttributeAddress> subscribedAddressesOf(String pdpId) {
        val addresses = new HashSet<AttributeAddress>();
        for (val address : subscriptionCounts.keySet()) {
            if (address.pdpId().equals(pdpId)) {
                addresses.add(address);
            }
        }
        return addresses;
    }

    private static Map<String, Set<AttributeAddress>> byPdpId(Collection<AttributeAddress> addresses) {
        val groups = new HashMap<String, Set<AttributeAddress>>();
        addresses.forEach(address -> groups.computeIfAbsent(address.pdpId(), ignored -> new HashSet<>()).add(address));
        return groups;
    }

    /** Takes over a recorded transaction and reports what it changed. */
    private void report(String pdpId, RecordedTransaction transaction) {
        sequenceNumbers.put(pdpId, transaction.sequenceNumber());
        reportChanges(transaction.values());
    }

    /** Takes over stored values of addresses and reports those of subscribed addresses that changed. */
    private void reportChanges(Map<AttributeAddress, StoredValue> values) {
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        takeOver(values, changes);
        report(Map.copyOf(changes));
    }

    /** Takes over stored values of subscribed addresses and collects those that changed. */
    private void takeOver(Map<AttributeAddress, StoredValue> values, Map<AttributeAddress, AttributeValue> changes) {
        values.forEach((address, stored) -> {
            if (subscriptionCounts.containsKey(address)) {
                val before = attributeValues.get(address);
                remember(address, stored, readStartedAt);
                val after = attributeValues.get(address);
                if (!after.equals(before)) {
                    changes.put(address, after);
                }
            }
        });
    }

    /**
     * Takes over a stored value. Its time to live counts from when the read
     * that told it started, so that the time the read took does not lengthen
     * it. A time to live longer than a year is looked at again after a year.
     * A value whose time to live has passed is absent, and the repository
     * asks the database to end it.
     */
    private void remember(AttributeAddress address, StoredValue stored, long readAt) {
        val timeToLive = stored.timeToLive();
        if (timeToLive == null) {
            attributeValues.put(address, stored.value());
            forgetDeadline(address);
        } else if (timeToLive.isNegative() || timeToLive.isZero()) {
            attributeValues.put(address, ABSENT);
            setDeadline(address, readAt);
        } else {
            attributeValues.put(address, stored.value());
            setDeadline(address, readAt + cappedNanos(timeToLive));
        }
    }

    /**
     * Reports every subscribed address unavailable and tries the held
     * transactions once more. Closes the database and refuses every job still
     * waiting and every transaction that stays held.
     */
    private void closeDown() {
        report(allOf(subscriptionCounts.keySet(), CLOSED_VALUE));
        subscriptionCounts.clear();
        attributeValues.clear();
        subscribedPerPdpId.clear();
        sequenceNumbers.clear();
        deadlines.clear();
        deadlineOrder.clear();
        val committed = new ArrayList<Apply>();
        try {
            commitHeld(committed);
        } catch (Throwable e) { // NOSONAR every held transaction must be answered, also after an Error
            logDatabaseFailure(e);
        }
        committed.forEach(apply -> answer(apply, APPLIED));
        try {
            store.close();
        } catch (Throwable e) { // NOSONAR a failing store must not keep the worker from closing down
            logContained(jobFailureLog, ERROR_STORE_CLOSE_FAILED, e);
        }
        while (!held.isEmpty()) {
            val apply = held.removeFirst();
            if (attempted.remove(apply.id())) {
                logWithoutFailure(ERROR_OUTCOME_UNKNOWN);
            }
            answer(apply, REJECTED_CLOSED);
        }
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
            answer(apply, REJECTED_CLOSED);
        } else if (job instanceof Subscribe subscription) {
            tell(subscription.answer(), allOf(subscription.addresses(), CLOSED_VALUE));
        }
    }

    private static Map<AttributeAddress, AttributeValue> allOf(Collection<AttributeAddress> addresses,
            AttributeValue value) {
        val result = new HashMap<AttributeAddress, AttributeValue>();
        addresses.forEach(address -> result.put(address, value));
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
     * Tells a result on the caller. The interrupt flag is as the caller had it
     * before, whatever the callback did to it.
     */
    private <T> void tellOnCaller(Consumer<T> callback, T result) {
        val interruptedBefore = Thread.currentThread().isInterrupted();
        callContained(callback, result);
        if (interruptedBefore) {
            Thread.currentThread().interrupt();
        } else {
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
     * Logs a failure. A failure that cannot even be logged is logged without
     * it. A log backend that fails as well is ignored, since nothing is left to
     * report it to.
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

    /** Turns hints of the database into jobs, at most one waiting per PDP id. */
    private final class Hints implements RepositoryStore.Events {

        @Override
        public void recorded(String pdpId) {
            if (hintedPdpIds.add(pdpId) && !handOverUnlessClosed(new Recorded(pdpId))) {
                hintedPdpIds.remove(pdpId);
            }
        }

        @Override
        public void mayHaveMissed() {
            if (lookEverywhere.compareAndSet(false, true) && !handOverUnlessClosed(new Recorded(null))) {
                lookEverywhere.set(false);
            }
        }
    }

    /**
     * When the value at an address is due, as a {@link System#nanoTime()}
     * value, ordered by time and then by creation.
     */
    private record Deadline(long at, long created, AttributeAddress address) {

        static final Comparator<Deadline> ORDER = (first, second) -> {
            val byTime = Long.signum(first.at - second.at);
            return byTime != 0 ? byTime : Long.compare(first.created, second.created);
        };
    }

    private sealed interface Job permits Apply, Subscribe, Unsubscribe, Recorded, Close {
    }

    private record Apply(UUID id, Transaction transaction, Consumer<PublishResult> callback) implements Job {}

    private record Subscribe(Set<AttributeAddress> addresses, Consumer<Map<AttributeAddress, AttributeValue>> answer)
            implements Job {}

    private record Unsubscribe(Set<AttributeAddress> addresses) implements Job {}

    /** The values of the subscribed addresses of a PDP id, read when the read started. */
    private record GroupRead(String pdpId, long readAt, StoreRead read) {}

    /** Transactions of a PDP id were recorded, or of any PDP id if it is {@code null}. */
    private record Recorded(@Nullable String pdpId) implements Job {}

    private record Close() implements Job {}
}
