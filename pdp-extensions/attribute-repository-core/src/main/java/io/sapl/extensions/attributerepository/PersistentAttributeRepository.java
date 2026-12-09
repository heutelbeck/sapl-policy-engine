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
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.api.stream.EngineThreads;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Absent;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RepositoryCallbacks;
import io.sapl.attributes.repository.RepositoryJobs;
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
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TIMED_OUT;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static io.sapl.pdp.configuration.source.PdpIdValidator.requireValidPdpId;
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
 * independent: the database does not order them against each other. So a
 * transaction, a subscription and a change each name their one PDP id. An
 * address does not name its PDP id. The repository therefore holds what is
 * subscribed and what it remembers per PDP id, and the same address under two
 * PDP ids is two values with two subscriptions.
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
 * address unavailable, in one change per PDP id, and answers subscriptions
 * so. It holds the published
 * transactions and performs them in order once the database can be reached
 * again, each only within its transaction timeout. A transaction whose time
 * has passed is rejected and never performed later, also not if its commit
 * was sent before the database became unreachable. Then it reads the attribute values of all subscribed addresses and
 * reports what changed. Changes in between are not reported one by one. The
 * same happens if the database no longer holds records the repository would
 * need. On close it tries the held transactions once more.
 * <p>
 * A read waits for the worker and then reads the database, so it reflects
 * every transaction published before it at this repository. Before it lists
 * or counts the values of a PDP id, it asks the database to end those whose
 * time to live has passed. A read that fails makes the database unreachable,
 * as every other failure does. While the database cannot be reached, a read
 * fails at once. A listener or a callback of this repository never reads from
 * it, since the read would wait for the worker that runs it.
 * <p>
 * The listener and every callback run on the worker, or a callback on the
 * caller. Whatever they throw is caught and logged, and an interrupt flag they
 * leave set is cleared. The worker ends only by closing.
 *
 * @since 5.0.0
 */
@Slf4j
public final class PersistentAttributeRepository implements AttributeRepository, AttributeRepositoryReader {

    static final String ERROR_CLOSED                       = "The attribute repository is closed.";
    static final String ERROR_DATABASE_FAILED              = "The attribute repository cannot use its database and tries again in {} ms: {}";
    static final String ERROR_DATABASE_UNREACHABLE         = "The database of the attribute repository cannot be reached.";
    static final String ERROR_DURATION_NOT_POSITIVE        = "The %s of an attribute repository must be longer than zero.";
    static final String ERROR_INVALID_PAGE                 = "The offset must be at least zero and the limit at least one, but they are %d and %d.";
    static final String ERROR_JOB_FAILED                   = "The attribute repository failed to perform a job and goes on with the next one.";
    static final String ERROR_MAX_VALUE_BYTES_NOT_POSITIVE = "The most bytes of a value in an attribute repository must be at least one, but they are %d.";
    static final String ERROR_OUTCOME_UNKNOWN              = "The attribute repository closed before it learned whether a transaction took effect. It reports it as rejected, but the database may hold it.";
    static final String ERROR_RETRY_DELAYS_UNORDERED       = "The first retry delay of an attribute repository must not be longer than the longest.";
    static final String ERROR_STORE_CLOSE_FAILED           = "The database of the attribute repository failed to close.";
    static final String ERROR_WORKER_INTERRUPTED           = "The worker of the attribute repository was interrupted, which only code it calls can cause. It goes on.";
    static final String WARN_RECORDS_MISSING               = "The database no longer holds transactions of PDP id {} the attribute repository has not seen, or cannot read one. It reports the current attribute values instead.";
    static final String WARN_TRANSACTION_REFUSED           = "The database of the attribute repository refuses a transaction for its data and rejects it: {}";

    /** The number of waiting transactions a repository accepts by default. */
    public static final int DEFAULT_CAPACITY = 1024;

    /** How often the repository looks for new transactions by default. */
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(1);

    /** How long the repository waits before it tries the database again, at first. */
    public static final Duration DEFAULT_FIRST_RETRY_DELAY = Duration.ofMillis(500);

    /** How long the repository waits at most before it tries the database again. */
    public static final Duration DEFAULT_MAX_RETRY_DELAY = Duration.ofSeconds(30);

    /**
     * How long a transaction may wait for its database by default. A caller
     * that waits for the result learns it within this time.
     */
    public static final Duration DEFAULT_TRANSACTION_TIMEOUT = Duration.ofSeconds(10);

    private static final Duration      DUE_AGAIN_DELAY    = Duration.ofMillis(50);
    private static final Duration      LONGEST_WAIT       = Duration.ofDays(365);
    private static final int           PAGES_PER_JOB      = 4;
    private static final PublishResult REJECTED_CLOSED    = new Rejected(CLOSED);
    private static final PublishResult REJECTED_REFUSED   = new Rejected(REFUSED);
    private static final PublishResult REJECTED_TIMED_OUT = new Rejected(TIMED_OUT);
    private static final PublishResult REJECTED_TOO_LARGE = new Rejected(TOO_LARGE);
    private static final Unavailable   CLOSED_VALUE       = new Unavailable(Value.error(ERROR_CLOSED));
    private static final Unavailable   UNREACHABLE        = new Unavailable(Value.error(ERROR_DATABASE_UNREACHABLE));

    private final RepositoryStore     store;
    private final long                pollInterval;
    private final long                firstRetryDelay;
    private final long                maxRetryDelay;
    private final long                transactionTimeout;
    private final int                 maxValueBytes;
    private final RepositoryJobs<Job> jobs;
    private final RepositoryCallbacks callbacks          = new RepositoryCallbacks(log);
    private final Set<String>         hintedPdpIds       = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean       lookEverywhere     = new AtomicBoolean();
    private final Hints               hints              = new Hints();
    private final RateLimitedLogger   jobFailureLog      = callbacks.rateLimited();
    private final RateLimitedLogger   interruptLog       = callbacks.rateLimited();
    private final RateLimitedLogger   databaseFailureLog = callbacks.rateLimited();
    private final RateLimitedLogger   missingRecordsLog  = callbacks.rateLimited();
    private final RateLimitedLogger   refusalLog         = callbacks.rateLimited();

    /**
     * Changed by the worker only. What is subscribed per PDP id. A PDP id
     * without a subscribed address has no entry and no sequence number.
     */
    private final Map<String, Subscriptions> subscriptions   = new HashMap<>();
    private final Map<String, Long>          sequenceNumbers = new HashMap<>();
    private final TreeSet<Deadline>          deadlineOrder   = new TreeSet<>(Deadline.ORDER);
    private final Deque<Apply>               held            = new ArrayDeque<>();
    private final Set<UUID>                  attempted       = new HashSet<>();
    private boolean                          reachable       = true;
    private long                             deadlinesCreated;
    private long                             readStartedAt;
    private long                             retryDelay;
    private long                             nextRetry;
    private long                             nextPoll;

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
        this(store, capacity, pollInterval, firstRetryDelay, maxRetryDelay, DEFAULT_TRANSACTION_TIMEOUT);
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
     * @param transactionTimeout how long a transaction may wait for its
     * database. After it, the transaction is rejected and never takes effect
     * @throws IllegalArgumentException if the capacity is less than one, a
     * duration is not longer than zero, or the first retry delay is longer
     * than the longest
     */
    public PersistentAttributeRepository(@NonNull RepositoryStore store,
            int capacity,
            @NonNull Duration pollInterval,
            @NonNull Duration firstRetryDelay,
            @NonNull Duration maxRetryDelay,
            @NonNull Duration transactionTimeout) {
        this(store, capacity, pollInterval, firstRetryDelay, maxRetryDelay, transactionTimeout,
                ValueLimit.DEFAULT_MAX_VALUE_BYTES);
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
     * @param transactionTimeout how long a transaction may wait for its
     * database. After it, the transaction is rejected and never takes effect
     * @param maxValueBytes the most bytes in UTF-8 of the text of a value for
     * the database. A transaction with a larger value is rejected as
     * {@link PublishResult.ValueTooLarge} and changes nothing
     * @throws IllegalArgumentException if the capacity or the most bytes of a
     * value is less than one, a duration is not longer than zero, or the first
     * retry delay is longer than the longest
     */
    public PersistentAttributeRepository(@NonNull RepositoryStore store,
            int capacity,
            @NonNull Duration pollInterval,
            @NonNull Duration firstRetryDelay,
            @NonNull Duration maxRetryDelay,
            @NonNull Duration transactionTimeout,
            int maxValueBytes) {
        this.jobs = new RepositoryJobs<>(capacity);
        requirePositive(pollInterval, "poll interval");
        requirePositive(transactionTimeout, "transaction timeout");
        requirePositive(firstRetryDelay, "first retry delay");
        requirePositive(maxRetryDelay, "longest retry delay");
        if (firstRetryDelay.compareTo(maxRetryDelay) > 0) {
            throw new IllegalArgumentException(ERROR_RETRY_DELAYS_UNORDERED);
        }
        if (maxValueBytes < 1) {
            throw new IllegalArgumentException(ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(maxValueBytes));
        }
        this.store              = store;
        this.maxValueBytes      = maxValueBytes;
        this.pollInterval       = cappedNanos(pollInterval);
        this.firstRetryDelay    = cappedNanos(firstRetryDelay);
        this.maxRetryDelay      = cappedNanos(maxRetryDelay);
        this.transactionTimeout = cappedNanos(transactionTimeout);
        this.nextPoll           = System.nanoTime() + this.pollInterval;
        store.watch(hints);
        EngineThreads.virtual().name("attribute-repository-worker").inheritInheritableThreadLocals(false)
                .start(this::work);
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
        if (!ValueLimit.fits(transaction.operations(), maxValueBytes)) {
            callbacks.tellOnCaller(callback, new ValueTooLarge(maxValueBytes));
            return;
        }
        if (!store.fits(transaction.operations())) {
            callbacks.tellOnCaller(callback, REJECTED_TOO_LARGE);
            return;
        }
        val rejection = jobs.handOverTransaction(
                new Apply(UUID.randomUUID(), transaction, callback, System.nanoTime() + transactionTimeout));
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
            callbacks.tellOnCaller(answer, allOf(subscription.addresses(), CLOSED_VALUE));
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
        try {
            return read(() -> {
                val stored     = store.read(pdpId, Set.of(address)).values().get(address);
                val timeToLive = stored == null ? null : stored.timeToLive();
                if (stored == null || (timeToLive != null && (timeToLive.isNegative() || timeToLive.isZero()))) {
                    return ABSENT;
                }
                return stored.value();
            });
        } catch (AttributeRepositoryUnavailableException e) {
            return new Unavailable(Value.error(e.getMessage()));
        }
    }

    @Override
    public SequencedMap<AttributeAddress, Value> list(@NonNull String pdpId, @NonNull AttributeFilter filter,
            int offset, int limit) {
        requireValidPdpId(pdpId);
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException(ERROR_INVALID_PAGE.formatted(offset, limit));
        }
        return read(() -> {
            store.endDue(pdpId);
            val page = new LinkedHashMap<AttributeAddress, Value>();
            store.list(pdpId, filter, offset, limit).forEach((address, value) -> {
                switch (value) {
                case Present(var present)    -> page.put(address, present);
                case Unavailable(var reason) -> page.put(address, reason);
                case Absent ignored          -> {
                    // A store lists only addresses that hold a value.
                }
                }
            });
            return Collections.unmodifiableSequencedMap(page);
        });
    }

    @Override
    public long count(@NonNull String pdpId, @NonNull AttributeFilter filter) {
        requireValidPdpId(pdpId);
        return read(() -> {
            store.endDue(pdpId);
            return store.count(pdpId, filter);
        });
    }

    @Override
    public void close() {
        jobs.close(new Close());
    }

    /**
     * Hands over a read to the worker and waits for its result.
     *
     * @throws AttributeRepositoryUnavailableException if the repository is
     * closed or its database cannot be reached
     */
    private <T> T read(Supplier<T> query) {
        val read = new Read<>(query, new CompletableFuture<T>());
        if (!jobs.handOverUnlessStopped(read)) {
            throw new AttributeRepositoryUnavailableException(ERROR_CLOSED);
        }
        try {
            return read.result().join();
        } catch (CompletionException e) {
            throw new AttributeRepositoryUnavailableException(e.getCause().getMessage(), e.getCause());
        }
    }

    /**
     * Performs the jobs and the due timers until the repository is closed.
     * However the worker ends, it leaves the repository closed, refuses every
     * job still waiting and marks the queue stopped, so that nobody waits for
     * a job that is never performed.
     */
    private void work() {
        try {
            var running = true;
            while (running) {
                try {
                    val job = jobs.poll(nanosUntilNextTimer());
                    running = job == null || perform(job);
                    if (running) {
                        performContained(this::runDueTimers);
                    }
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
            case Read<?> read            -> performRead(read);
            case Close ignored           -> throw new IllegalStateException(ERROR_CLOSED);
            }
        });
        return true;
    }

    private void performContained(Runnable action) {
        try {
            action.run();
        } catch (Throwable e) { // The worker must outlive every failure, an Error included.
            callbacks.logContained(jobFailureLog, ERROR_JOB_FAILED, e);
        }
    }

    private long nanosUntilNextTimer() {
        val now  = System.nanoTime();
        var next = reachable ? nextPoll : nextRetry;
        if (!reachable && !held.isEmpty() && held.getFirst().answerBy() - next < 0) {
            next = held.getFirst().answerBy();
        }
        if (reachable && !deadlineOrder.isEmpty() && deadlineOrder.first().at() - next < 0) {
            next = deadlineOrder.first().at();
        }
        return Math.max(0, next - now);
    }

    private void runDueTimers() {
        val now = System.nanoTime();
        if (!reachable) {
            rejectOverdue(now);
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
        if (apply.overdue(System.nanoTime())) {
            answer(apply, REJECTED_TIMED_OUT);
            return;
        }
        held.addLast(apply);
        if (!reachable) {
            return;
        }
        val operations = apply.transaction().operations();
        if (!operations.isEmpty()) {
            final long sequenceNumber;
            try {
                sequenceNumber = commitHead();
            } catch (TransactionRefusedException e) {
                refused(apply, e);
                return;
            } catch (Throwable e) { // Every other failure of the store is an outage, an Error included.
                becomeUnreachable(e);
                return;
            }
            try {
                val pdpId = apply.transaction().pdpId();
                if (!catchUpThrough(pdpId, sequenceNumber)) {
                    readAgainAfterMissingRecords(pdpId);
                }
            } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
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
        final long sequenceNumber;
        try {
            sequenceNumber = store.commit(apply.id(), apply.transaction().pdpId(), lastOperationPerAddress(operations));
        } catch (TransactionRefusedException e) {
            attempted.remove(apply.id());
            held.removeFirst();
            throw e;
        }
        attempted.remove(apply.id());
        held.removeFirst();
        return sequenceNumber;
    }

    /** Answers a transaction the database refused, which no longer holds up the ones after it. */
    private void refused(Apply apply, TransactionRefusedException refusal) {
        refusalLog.warn(WARN_TRANSACTION_REFUSED, refusal.getMessage());
        answer(apply, REJECTED_REFUSED);
    }

    /** Answers a transaction, which then no longer waits. */
    private void answer(Apply apply, PublishResult result) {
        jobs.transactionDone();
        callbacks.tell(apply.callback(), result);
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

    private void subscribe(Subscribe subscription) {
        val pdpId     = subscription.pdpId();
        val addresses = subscription.addresses();
        val answer    = new HashMap<AttributeAddress, AttributeValue>();
        if (!addresses.isEmpty()) {
            val read       = new HashMap<AttributeAddress, StoredValue>();
            val readAt     = reachable ? readAtOnePoint(pdpId, addresses, read) : 0L;
            val subscribed = subscriptions.computeIfAbsent(pdpId, Subscriptions::new);
            for (val address : addresses) {
                subscribed.counts.merge(address, 1, Integer::sum);
                if (reachable) {
                    remember(subscribed, address, read.getOrDefault(address, StoredValue.ABSENT), readAt);
                } else {
                    subscribed.values.put(address, UNREACHABLE);
                }
                answer.put(address, subscribed.values.get(address));
            }
        }
        callbacks.tell(subscription.answer(), Map.copyOf(answer));
    }

    /**
     * Reads the values of addresses of one PDP id at one point of its order
     * and reports the transactions up to this point to the addresses
     * subscribed before. If records up to this point are missing, it reads the
     * addresses subscribed before together with the new ones at a later point
     * instead, and reports the values of the addresses subscribed before as
     * changes. If the database cannot be reached, the repository is
     * unreachable afterwards and nothing was read.
     *
     * @param read takes the values read
     * @return when the read started, as a {@link System#nanoTime()} value
     */
    private long readAtOnePoint(String pdpId, Set<AttributeAddress> addresses,
            Map<AttributeAddress, StoredValue> read) {
        var startedAt = System.nanoTime();
        try {
            store.endDue(pdpId);
            startedAt = System.nanoTime();
            var result = store.read(pdpId, addresses);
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
                reportChanges(pdpId, result.values());
            }
            if (reachable) {
                read.putAll(result.values());
            }
        } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
            becomeUnreachable(e);
        }
        return startedAt;
    }

    /**
     * Performs a read on the database. A failure makes the database
     * unreachable, and the read fails.
     */
    private void performRead(Read<?> read) {
        if (!reachable) {
            read.fail(ERROR_DATABASE_UNREACHABLE);
            return;
        }
        try {
            read.answer();
        } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
            becomeUnreachable(e);
            read.fail(ERROR_DATABASE_UNREACHABLE);
        }
    }

    private void unsubscribe(Unsubscribe unsubscribe) {
        val pdpId      = unsubscribe.pdpId();
        val subscribed = subscriptions.get(pdpId);
        if (subscribed == null) {
            return;
        }
        for (val address : unsubscribe.addresses()) {
            val count = subscribed.counts.get(address);
            if (count == null) {
                continue;
            }
            if (count > 1) {
                subscribed.counts.put(address, count - 1);
                continue;
            }
            subscribed.counts.remove(address);
            subscribed.values.remove(address);
            forgetDeadline(subscribed, address);
        }
        if (subscribed.counts.isEmpty()) {
            subscriptions.remove(pdpId);
            sequenceNumbers.remove(pdpId);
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
            var more           = true;
            var pages          = 0;
            var sequenceNumber = sequenceNumbers.get(pdpId);
            while (more && reachable && sequenceNumber != null) {
                if (pages++ == PAGES_PER_JOB) {
                    hints.recorded(pdpId);
                    return;
                }
                readStartedAt = System.nanoTime();
                val recorded = store.transactionsAfter(pdpId, sequenceNumber, Long.MAX_VALUE);
                if (!recorded.complete()) {
                    readAgainAfterMissingRecords(pdpId);
                    return;
                }
                recorded.transactions().forEach(transaction -> report(pdpId, transaction));
                more           = recorded.more();
                sequenceNumber = sequenceNumbers.get(pdpId);
            }
        } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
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
        var sequenceNumber = sequenceNumbers.get(pdpId);
        while (reachable && sequenceNumber != null && sequenceNumber < target) {
            readStartedAt = System.nanoTime();
            val recorded = store.transactionsAfter(pdpId, sequenceNumber, target);
            if (!recorded.complete() || recorded.transactions().isEmpty()) {
                return false;
            }
            for (val transaction : recorded.transactions()) {
                if (transaction.sequenceNumber() > target) {
                    return true;
                }
                report(pdpId, transaction);
            }
            sequenceNumber = sequenceNumbers.get(pdpId);
        }
        return true;
    }

    private void readAgainAfterMissingRecords(String pdpId) {
        missingRecordsLog.warn(WARN_RECORDS_MISSING, pdpId);
        readStartedAt = System.nanoTime();
        val result = store.read(pdpId, subscribedAddressesOf(pdpId));
        sequenceNumbers.put(pdpId, result.sequenceNumber());
        reportChanges(pdpId, result.values());
    }

    private void endDue(String pdpId) {
        try {
            store.endDue(pdpId);
        } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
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
            pdpIds.add(due.pdpId());
            setDeadline(subscriptions.get(due.pdpId()), due.address(), now + DUE_AGAIN_DELAY.toNanos());
        }
        for (val pdpId : pdpIds) {
            if (!reachable) {
                return;
            }
            endDue(pdpId);
            catchUp(pdpId);
        }
    }

    private void setDeadline(Subscriptions subscribed, AttributeAddress address, long at) {
        forgetDeadline(subscribed, address);
        val deadline = new Deadline(at, deadlinesCreated++, subscribed.pdpId, address);
        subscribed.deadlines.put(address, deadline);
        deadlineOrder.add(deadline);
    }

    private void forgetDeadline(Subscriptions subscribed, AttributeAddress address) {
        val deadline = subscribed.deadlines.remove(address);
        if (deadline != null) {
            deadlineOrder.remove(deadline);
        }
    }

    /**
     * Holds the published transactions until the database can be reached
     * again, and reports every subscribed address unavailable, in one change
     * per PDP id.
     */
    private void becomeUnreachable(Throwable failure) {
        if (reachable) {
            reachable  = false;
            retryDelay = firstRetryDelay;
            sequenceNumbers.clear();
            deadlineOrder.clear();
            subscriptions.values().forEach(this::reportUnreachable);
        } else {
            retryDelay = Math.min(retryDelay * 2, maxRetryDelay);
        }
        nextRetry = System.nanoTime() + retryDelay;
        logDatabaseFailure(failure);
    }

    private void reportUnreachable(Subscriptions subscribed) {
        subscribed.deadlines.clear();
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        for (val entry : subscribed.values.entrySet()) {
            if (!UNREACHABLE.equals(entry.getValue())) {
                changes.put(entry.getKey(), UNREACHABLE);
                entry.setValue(UNREACHABLE);
            }
        }
        callbacks.report(subscribed.pdpId, Map.copyOf(changes));
    }

    /**
     * Logs why the database cannot be used: the message of a failure the store
     * words itself, of any other failure only the type, since its message may
     * quote attribute values.
     */
    private void logDatabaseFailure(Throwable failure) {
        try {
            databaseFailureLog.error(ERROR_DATABASE_FAILED, NANOSECONDS.toMillis(retryDelay), reasonOf(failure));
        } catch (Throwable unloggable) { // A failing log backend must not stop the worker.
            callbacks.logWithoutFailure(ERROR_DATABASE_UNREACHABLE);
        }
    }

    private static String reasonOf(Throwable failure) {
        if (failure instanceof StoreFailedException) {
            return failure.getMessage();
        }
        return failure.getClass().getName();
    }

    /**
     * Performs the held transactions in order, reads the attribute values of
     * all subscribed addresses and reports what changed, in one change per
     * PDP id.
     */
    private void recover() {
        val committed = new ArrayList<Apply>();
        try {
            commitHeld(committed);
            val reads = new ArrayList<GroupRead>();
            for (val pdpId : subscriptions.keySet()) {
                store.endDue(pdpId);
                val readAt = System.nanoTime();
                reads.add(new GroupRead(pdpId, readAt, store.read(pdpId, subscribedAddressesOf(pdpId))));
            }
            reachable = true;
            nextPoll  = System.nanoTime() + pollInterval;
            for (val groupRead : reads) {
                sequenceNumbers.put(groupRead.pdpId(), groupRead.read().sequenceNumber());
                readStartedAt = groupRead.readAt();
                reportChanges(groupRead.pdpId(), groupRead.read().values());
            }
        } catch (Throwable e) { // Every failure of the store is an outage, an Error included.
            becomeUnreachable(e);
        } finally {
            committed.forEach(apply -> answer(apply, APPLIED));
        }
    }

    /**
     * Rejects the held transactions whose time has passed. They were held in
     * the order of their publication, so these are the first ones.
     */
    private void rejectOverdue(long now) {
        while (!held.isEmpty() && held.getFirst().overdue(now)) {
            rejectFirstHeld();
        }
    }

    /**
     * Rejects the first held transaction, which is never committed again, also
     * if its commit was sent before the database became unreachable.
     */
    private void rejectFirstHeld() {
        val apply = held.removeFirst();
        attempted.remove(apply.id());
        answer(apply, REJECTED_TIMED_OUT);
    }

    /** Commits the held transactions in order until one fails, which stays held. */
    private void commitHeld(List<Apply> committed) {
        while (!held.isEmpty()) {
            val apply = held.getFirst();
            if (apply.overdue(System.nanoTime())) {
                rejectFirstHeld();
                continue;
            }
            if (apply.transaction().operations().isEmpty()) {
                held.removeFirst();
            } else {
                try {
                    commitHead();
                } catch (TransactionRefusedException e) {
                    refused(apply, e);
                    continue;
                }
            }
            committed.add(apply);
        }
    }

    private Set<AttributeAddress> subscribedAddressesOf(String pdpId) {
        val subscribed = subscriptions.get(pdpId);
        return subscribed == null ? Set.of() : Set.copyOf(subscribed.counts.keySet());
    }

    /** Takes over a recorded transaction and reports what it changed. */
    private void report(String pdpId, RecordedTransaction transaction) {
        sequenceNumbers.put(pdpId, transaction.sequenceNumber());
        reportChanges(pdpId, transaction.values());
    }

    /**
     * Takes over stored values of addresses of a PDP id and reports those of
     * its subscribed addresses that changed.
     */
    private void reportChanges(String pdpId, Map<AttributeAddress, StoredValue> values) {
        val subscribed = subscriptions.get(pdpId);
        if (subscribed == null) {
            return;
        }
        val changes = new HashMap<AttributeAddress, AttributeValue>();
        values.forEach((address, stored) -> {
            if (subscribed.counts.containsKey(address)) {
                val before = subscribed.values.get(address);
                remember(subscribed, address, stored, readStartedAt);
                val after = subscribed.values.get(address);
                if (!after.equals(before)) {
                    changes.put(address, after);
                }
            }
        });
        callbacks.report(pdpId, Map.copyOf(changes));
    }

    /**
     * Takes over a stored value. Its time to live counts from when the read
     * that told it started, so that the time the read took does not lengthen
     * it. A time to live longer than a year is looked at again after a year.
     * A value whose time to live has passed is absent, and the repository
     * asks the database to end it.
     */
    private void remember(Subscriptions subscribed, AttributeAddress address, StoredValue stored, long readAt) {
        val timeToLive = stored.timeToLive();
        if (timeToLive == null) {
            subscribed.values.put(address, stored.value());
            forgetDeadline(subscribed, address);
        } else if (timeToLive.isNegative() || timeToLive.isZero()) {
            subscribed.values.put(address, ABSENT);
            setDeadline(subscribed, address, readAt);
        } else {
            subscribed.values.put(address, stored.value());
            setDeadline(subscribed, address, readAt + cappedNanos(timeToLive));
        }
    }

    /**
     * Reports every subscribed address unavailable, in one last change per
     * PDP id, and tries the held transactions once more. Closes the database
     * and refuses every transaction that stays held. The worker ends after it
     * and refuses every job still waiting.
     */
    private void closeDown() {
        subscriptions.forEach(
                (pdpId, subscribed) -> callbacks.report(pdpId, allOf(subscribed.counts.keySet(), CLOSED_VALUE)));
        subscriptions.clear();
        sequenceNumbers.clear();
        deadlineOrder.clear();
        val committed = new ArrayList<Apply>();
        try {
            commitHeld(committed);
        } catch (Throwable e) { // Every held transaction must be answered, also after an Error.
            logDatabaseFailure(e);
        }
        committed.forEach(apply -> answer(apply, APPLIED));
        try {
            store.close();
        } catch (Throwable e) { // A failing store must not keep the worker from closing down.
            callbacks.logContained(jobFailureLog, ERROR_STORE_CLOSE_FAILED, e);
        }
        while (!held.isEmpty()) {
            val apply = held.removeFirst();
            if (attempted.remove(apply.id())) {
                callbacks.logWithoutFailure(ERROR_OUTCOME_UNKNOWN);
            }
            answer(apply, REJECTED_CLOSED);
        }
    }

    /**
     * Refuses a job that waits when the worker ends. A refusal that fails does
     * not keep the jobs after it from their answer.
     */
    private void refuse(Job job) {
        try {
            if (job instanceof Apply apply) {
                answer(apply, REJECTED_CLOSED);
            } else if (job instanceof Subscribe(var ignored, var addresses, var answer)) {
                callbacks.tell(answer, allOf(addresses, CLOSED_VALUE));
            } else if (job instanceof Read<?> read) {
                read.fail(ERROR_CLOSED);
            }
        } catch (Throwable e) { // Every waiting job must be answered, also after an Error.
            callbacks.logContained(jobFailureLog, ERROR_JOB_FAILED, e);
        }
    }

    private static Map<AttributeAddress, AttributeValue> allOf(Collection<AttributeAddress> addresses,
            AttributeValue value) {
        val result = new HashMap<AttributeAddress, AttributeValue>();
        addresses.forEach(address -> result.put(address, value));
        return Map.copyOf(result);
    }

    /** Turns hints of the database into jobs, at most one waiting per PDP id. */
    private final class Hints implements RepositoryStore.Events {

        @Override
        public void recorded(String pdpId) {
            if (hintedPdpIds.add(pdpId) && !jobs.handOverUnlessClosed(new Recorded(pdpId))) {
                hintedPdpIds.remove(pdpId);
            }
        }

        @Override
        public void mayHaveMissed() {
            if (lookEverywhere.compareAndSet(false, true) && !jobs.handOverUnlessClosed(new Recorded(null))) {
                lookEverywhere.set(false);
            }
        }
    }

    /**
     * What is subscribed for one PDP id, and what the repository remembers of
     * it: how often each address is subscribed, its attribute value, and when
     * that value is due. Changed by the worker only.
     */
    private static final class Subscriptions {
        private final String                                pdpId;
        private final Map<AttributeAddress, Integer>        counts    = new HashMap<>();
        private final Map<AttributeAddress, AttributeValue> values    = new HashMap<>();
        private final Map<AttributeAddress, Deadline>       deadlines = new HashMap<>();

        private Subscriptions(String pdpId) {
            this.pdpId = pdpId;
        }
    }

    /**
     * When the value at an address of a PDP id is due, as a
     * {@link System#nanoTime()} value, ordered by time and then by creation.
     */
    private record Deadline(long at, long created, String pdpId, AttributeAddress address) {

        static final Comparator<Deadline> ORDER = (first, second) -> {
            val byTime = Long.signum(first.at - second.at);
            return byTime == 0 ? Long.compare(first.created, second.created) : byTime;
        };
    }

    private sealed interface Job permits Apply, Subscribe, Unsubscribe, Recorded, Read, Close {
    }

    /** A transaction to apply, which never takes effect after {@code answerBy}, a time of {@link System#nanoTime()}. */
    private record Apply(UUID id, Transaction transaction, Consumer<PublishResult> callback, long answerBy)
            implements Job {

        boolean overdue(long now) {
            return now - answerBy >= 0;
        }
    }

    private record Subscribe(
            String pdpId,
            Set<AttributeAddress> addresses,
            Consumer<Map<AttributeAddress, AttributeValue>> answer) implements Job {}

    private record Unsubscribe(String pdpId, Set<AttributeAddress> addresses) implements Job {}

    /** The values of the subscribed addresses of a PDP id, read when the read started. */
    private record GroupRead(String pdpId, long readAt, StoreRead read) {}

    /** Transactions of a PDP id were recorded, or of any PDP id if it is {@code null}. */
    private record Recorded(@Nullable String pdpId) implements Job {}

    /** A read whose result the caller waits for. */
    private record Read<T>(Supplier<T> query, CompletableFuture<T> result) implements Job {

        void answer() {
            result.complete(query.get());
        }

        void fail(String reason) {
            result.completeExceptionally(new AttributeRepositoryUnavailableException(reason));
        }
    }

    private record Close() implements Job {}
}
