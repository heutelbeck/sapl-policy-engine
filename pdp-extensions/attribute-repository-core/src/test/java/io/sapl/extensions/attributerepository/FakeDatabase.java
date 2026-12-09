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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeEncoding;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.extensions.attributerepository.RepositoryStore.RecordedTransaction;
import io.sapl.extensions.attributerepository.RepositoryStore.RecordedTransactions;
import io.sapl.extensions.attributerepository.RepositoryStore.StoreRead;
import io.sapl.extensions.attributerepository.RepositoryStore.StoredValue;
import lombok.val;

/**
 * A database in memory that keeps the records a {@link RepositoryStore}
 * promises. Several stores, one per application, share it. Tests can make a
 * store unreachable, lose records and lose the answer to a commit.
 */
final class FakeDatabase {

    static final String ERROR_UNREACHABLE = "The fake database cannot be reached.";

    /** Few, so that catching up takes several answers. */
    private static final int PAGE_SIZE = 2;

    /** The rows per PDP id, since a database keeps the PDP id beside the address. */
    private final Map<String, Map<AttributeAddress, Row>>   rows            = new HashMap<>();
    private final Map<String, TreeMap<Long, RecordedEntry>> records         = new HashMap<>();
    private final Map<String, Long>                         sequenceNumbers = new HashMap<>();
    private final Map<UUID, Long>                           committed       = new HashMap<>();
    private final List<RepositoryStore.Events>              watchers        = new CopyOnWriteArrayList<>();
    final AtomicInteger                                     commits         = new AtomicInteger();

    /** A store of one application. */
    Store store() {
        return new Store();
    }

    /** Commits as a writer outside the repositories does, and hints the watchers. */
    synchronized long commitOutside(String pdpId, AttributeOperation... operations) {
        return commit(UUID.randomUUID(), pdpId, List.of(operations), true);
    }

    /** Commits as a writer outside the repositories does, without a hint. */
    synchronized long commitQuietly(String pdpId, AttributeOperation... operations) {
        return commit(UUID.randomUUID(), pdpId, List.of(operations), false);
    }

    /** Loses every record of a PDP id, as trimming old records does. */
    synchronized void loseRecords(String pdpId) {
        records.computeIfAbsent(pdpId, ignored -> new TreeMap<>()).clear();
    }

    /** Loses one record of a PDP id. */
    synchronized void loseRecord(String pdpId, long sequenceNumber) {
        records.computeIfAbsent(pdpId, ignored -> new TreeMap<>()).remove(sequenceNumber);
    }

    synchronized int recordCount(String pdpId) {
        return records.getOrDefault(pdpId, new TreeMap<>()).size();
    }

    synchronized AttributeValue valueAt(String pdpId, AttributeAddress address) {
        val row = rowsOf(pdpId).get(address);
        return row == null ? AttributeValue.ABSENT : new Present(row.value().value());
    }

    private Map<AttributeAddress, Row> rowsOf(String pdpId) {
        return rows.computeIfAbsent(pdpId, ignored -> new HashMap<>());
    }

    private long commit(UUID id, String pdpId, List<AttributeOperation> operations, boolean hint) {
        val known = committed.get(id);
        if (known != null) {
            return known;
        }
        val sequenceNumber = sequenceNumbers.merge(pdpId, 1L, Long::sum);
        val now            = System.nanoTime();
        val changed        = new HashMap<AttributeAddress, Long>();
        for (val operation : operations) {
            switch (operation) {
            case Put(var address, var value, var timeToLive) -> {
                val expiresAt = timeToLive instanceof Limited(var duration) ? now + duration.toNanos() : null;
                rowsOf(pdpId).put(address, new Row(new Present(value), expiresAt));
                changed.put(address, expiresAt);
            }
            case Remove(var address)                         -> {
                rowsOf(pdpId).remove(address);
                changed.put(address, null);
            }
            }
        }
        recordTransaction(pdpId, sequenceNumber, changed.keySet());
        committed.put(id, sequenceNumber);
        commits.incrementAndGet();
        if (hint) {
            watchers.forEach(watcher -> watcher.recorded(pdpId));
        }
        return sequenceNumber;
    }

    private void recordTransaction(String pdpId, long sequenceNumber, Set<AttributeAddress> addresses) {
        val values = new HashMap<AttributeAddress, @Nullable Row>();
        addresses.forEach(address -> values.put(address, rowsOf(pdpId).get(address)));
        records.computeIfAbsent(pdpId, ignored -> new TreeMap<>()).put(sequenceNumber,
                new RecordedEntry(sequenceNumber, values));
    }

    private synchronized void endDue(String pdpId) {
        val now = System.nanoTime();
        val due = rowsOf(pdpId).entrySet().stream().filter(entry -> entry.getValue().isDue(now)).map(Map.Entry::getKey)
                .toList();
        if (due.isEmpty()) {
            return;
        }
        val sequenceNumber = sequenceNumbers.merge(pdpId, 1L, Long::sum);
        due.forEach(rowsOf(pdpId)::remove);
        recordTransaction(pdpId, sequenceNumber, Set.copyOf(due));
        watchers.forEach(watcher -> watcher.recorded(pdpId));
    }

    private synchronized RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
        val last = Math.min(through, sequenceNumbers.getOrDefault(pdpId, RepositoryStore.NO_TRANSACTION));
        if (last == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        val after = records.getOrDefault(pdpId, new TreeMap<>()).subMap(sequenceNumber, false, last, true);
        if (after.size() != last - sequenceNumber || after.firstKey() != sequenceNumber + 1) {
            return RecordedTransactions.MISSING;
        }
        val now          = System.nanoTime();
        val transactions = new ArrayList<RecordedTransaction>();
        after.values().stream().limit(PAGE_SIZE).forEach(entry -> transactions.add(entry.toTransaction(now)));
        return new RecordedTransactions(transactions, true, after.size() > PAGE_SIZE);
    }

    private synchronized StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
        val now    = System.nanoTime();
        val values = new HashMap<AttributeAddress, StoredValue>();
        addresses.forEach(address -> values.put(address, Row.stored(rowsOf(pdpId).get(address), now)));
        return new StoreRead(sequenceNumbers.getOrDefault(pdpId, RepositoryStore.NO_TRANSACTION), values);
    }

    private synchronized SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter,
            int offset, int limit) {
        val page = new LinkedHashMap<AttributeAddress, AttributeValue>();
        rowsOf(pdpId).entrySet().stream().filter(entry -> filter.matches(entry.getKey()))
                .sorted(Comparator.comparing(entry -> AttributeEncoding.addressText(entry.getKey()))).skip(offset)
                .limit(limit).forEach(entry -> page.put(entry.getKey(), entry.getValue().value()));
        return page;
    }

    private synchronized long count(String pdpId, AttributeFilter filter) {
        return rowsOf(pdpId).keySet().stream().filter(filter::matches).count();
    }

    private record Row(Present value, @Nullable Long expiresAt) {

        static StoredValue stored(@Nullable Row row, long now) {
            if (row == null) {
                return StoredValue.ABSENT;
            }
            val expiresAt = row.expiresAt();
            return new StoredValue(row.value(), expiresAt == null ? null : Duration.ofNanos(expiresAt - now));
        }

        boolean isDue(long now) {
            return expiresAt != null && expiresAt - now <= 0;
        }
    }

    private record RecordedEntry(long sequenceNumber, Map<AttributeAddress, @Nullable Row> values) {

        RecordedTransaction toTransaction(long now) {
            val stored = new HashMap<AttributeAddress, StoredValue>();
            values.forEach((address, row) -> stored.put(address, Row.stored(row, now)));
            return new RecordedTransaction(sequenceNumber, stored);
        }
    }

    /** The store of one application. */
    final class Store implements RepositoryStore {

        final AtomicBoolean                   unreachable     = new AtomicBoolean();
        final AtomicBoolean                   loseNextAnswer  = new AtomicBoolean();
        final AtomicBoolean                   refuseNext      = new AtomicBoolean();
        final AtomicInteger                   commitsReceived = new AtomicInteger();
        final AtomicBoolean                   closed          = new AtomicBoolean();
        final CountDownLatch                  commitEntered   = new CountDownLatch(1);
        final AtomicReference<CountDownLatch> commitGate      = new AtomicReference<>();
        final AtomicReference<Error>          commitError     = new AtomicReference<>();
        final AtomicBoolean                   endingDelayed   = new AtomicBoolean();
        final AtomicReference<Runnable>       afterRead       = new AtomicReference<>(() -> {});

        @Override
        public void watch(Events events) {
            watchers.add(events);
        }

        @Override
        public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
            requireReachable();
            commitsReceived.incrementAndGet();
            commitEntered.countDown();
            awaitGate();
            val error = commitError.getAndSet(null);
            if (error != null) {
                throw error;
            }
            if (refuseNext.getAndSet(false)) {
                throw new TransactionRefusedException("The test refused the transaction.");
            }
            synchronized (FakeDatabase.this) {
                val sequenceNumber = FakeDatabase.this.commit(transactionId, pdpId, operations, true);
                if (loseNextAnswer.getAndSet(false)) {
                    unreachable.set(true);
                    throw new StoreFailedException(ERROR_UNREACHABLE);
                }
                return sequenceNumber;
            }
        }

        @Override
        public void endDue(String pdpId) {
            requireReachable();
            if (!endingDelayed.get()) {
                FakeDatabase.this.endDue(pdpId);
            }
        }

        @Override
        public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
            requireReachable();
            return FakeDatabase.this.transactionsAfter(pdpId, sequenceNumber, through);
        }

        @Override
        public StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
            requireReachable();
            val read = FakeDatabase.this.read(pdpId, addresses);
            afterRead.get().run();
            return read;
        }

        @Override
        public SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset,
                int limit) {
            requireReachable();
            return FakeDatabase.this.list(pdpId, filter, offset, limit);
        }

        @Override
        public long count(String pdpId, AttributeFilter filter) {
            requireReachable();
            return FakeDatabase.this.count(pdpId, filter);
        }

        @Override
        public void close() {
            closed.set(true);
        }

        /** Waits until the test opens the gate, if it closed one. */
        private void awaitGate() {
            val gate = commitGate.get();
            if (gate == null) {
                return;
            }
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void requireReachable() {
            if (unreachable.get()) {
                throw new StoreFailedException(ERROR_UNREACHABLE);
            }
        }
    }
}
