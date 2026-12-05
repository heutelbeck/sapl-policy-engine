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

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.attributes.repository.PublishResult.Rejected;

import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * The queue of jobs of an attribute repository. Callers on any thread hand
 * jobs over, one worker thread takes them in the order they were handed over.
 * <p>
 * Only published transactions count against the capacity. A transaction counts
 * from its hand-over until the repository has answered it. After closing, the
 * queue accepts no transaction and no unsubscription, but still accepts jobs
 * that must be answered in their order, such as subscriptions, until the
 * worker has refused every waiting job and stopped.
 *
 * @param <J> the type of the jobs
 * @since 5.0.0
 */
public final class RepositoryJobs<J> {

    static final String ERROR_CAPACITY_NOT_POSITIVE = "The capacity of an attribute repository must be at least one, got %d.";

    private static final Rejected REJECTED_CLOSED = new Rejected(CLOSED);
    private static final Rejected REJECTED_FULL   = new Rejected(QUEUE_FULL);

    private final int              capacity;
    private final ReentrantLock    handOver            = new ReentrantLock();
    private final BlockingQueue<J> jobs                = new LinkedBlockingQueue<>();
    private final AtomicInteger    waitingTransactions = new AtomicInteger();

    /** Guarded by {@link #handOver}. Set by close. No transaction is accepted afterwards. */
    private boolean closed;

    /** Guarded by {@link #handOver}. Set when the worker stops. No job is accepted afterwards. */
    private boolean stopped;

    /**
     * @param capacity how many waiting transactions the queue accepts
     * @throws IllegalArgumentException if the capacity is less than one
     */
    public RepositoryJobs(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException(ERROR_CAPACITY_NOT_POSITIVE.formatted(capacity));
        }
        this.capacity = capacity;
    }

    /**
     * Hands over the job of a published transaction, unless the queue is
     * closed or as many transactions wait as the capacity allows.
     *
     * @param transaction the job of the transaction
     * @return the rejection, or {@code null} if the job was handed over
     */
    public @Nullable Rejected handOverTransaction(J transaction) {
        handOver.lock();
        try {
            if (closed) {
                return REJECTED_CLOSED;
            }
            if (waitingTransactions.get() >= capacity) {
                return REJECTED_FULL;
            }
            waitingTransactions.incrementAndGet();
            jobs.add(transaction);
            return null;
        } finally {
            handOver.unlock();
        }
    }

    /**
     * Frees the place of a transaction once the repository has answered it or
     * no longer holds it.
     */
    public void transactionDone() {
        waitingTransactions.decrementAndGet();
    }

    /**
     * @param job the job
     * @return false if the queue is closed and the job was not handed over
     */
    public boolean handOverUnlessClosed(J job) {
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
     * Hands over a job also after close, so that its answer keeps its place in
     * the order while the worker still performs jobs accepted before.
     *
     * @param job the job
     * @return false if the worker has stopped and the job was not handed over
     */
    public boolean handOverUnlessStopped(J job) {
        handOver.lock();
        try {
            if (stopped) {
                return false;
            }
            jobs.add(job);
            return true;
        } finally {
            handOver.unlock();
        }
    }

    /**
     * Closes the queue and hands over the job that closes the repository. Does
     * nothing if the queue is closed already.
     *
     * @param close the job that closes the repository
     */
    public void close(J close) {
        handOver.lock();
        try {
            if (!closed) {
                closed = true;
                jobs.add(close);
            }
        } finally {
            handOver.unlock();
        }
    }

    /**
     * @return the next job, once one waits
     * @throws InterruptedException if the worker is interrupted while it waits
     */
    public J take() throws InterruptedException {
        return jobs.take();
    }

    /**
     * @param nanos how long to wait at most, in nanoseconds
     * @return the next job, or {@code null} if none was handed over in time
     * @throws InterruptedException if the worker is interrupted while it waits
     */
    public @Nullable J poll(long nanos) throws InterruptedException {
        return jobs.poll(nanos, NANOSECONDS);
    }

    /**
     * Refuses every waiting job and stops the queue once none waits. A job
     * handed over meanwhile, even by a refusal being told, is still refused in
     * its order.
     *
     * @param refuse what refuses one job
     */
    public void refuseUntilStopped(Consumer<J> refuse) {
        do {
            for (var job = jobs.poll(); job != null; job = jobs.poll()) {
                refuse.accept(job);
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
}
