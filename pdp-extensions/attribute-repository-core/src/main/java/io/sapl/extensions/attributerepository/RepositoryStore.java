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
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeEncoding;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeValue;

/**
 * The database behind a {@link PersistentAttributeRepository}.
 * <p>
 * The database holds the attribute values and a record of every transaction
 * that changed them. The transactions of one PDP id have consecutive sequence
 * numbers, starting at one, in the order in which they took effect. A record
 * holds the attribute value each address of the transaction has afterwards.
 * Every writer of the database, also an application outside SAPL, changes
 * attribute values only together with such a record, in one database
 * transaction. So a reader that knows the sequence number it has seen can tell
 * every later change, in order, and can tell when records it would need are
 * gone.
 * <p>
 * The database decides when a value with a limited time to live ends: a value
 * ends by a recorded transaction that removes it, which
 * {@link #endDue(String)} performs. Until then a read returns it, as every
 * record before says. So a read and the records never contradict each other.
 * <p>
 * The repository calls {@link #watch(Events)} once and then every other method
 * except {@link #close()} from its one worker, one call at a time. A method
 * that cannot reach the database throws a {@link RuntimeException}. The
 * repository then reports the subscribed addresses unavailable and calls again
 * later. A store that words the failure itself throws a
 * {@link StoreFailedException}, which the repository logs with its message.
 * A method must give up within a bounded time, so that the repository can go
 * on.
 *
 * @since 5.0.0
 */
public interface RepositoryStore extends AutoCloseable {

    /** The sequence number of a PDP id before its first transaction. */
    long NO_TRANSACTION = 0;

    /**
     * Starts telling the repository that transactions were recorded. A hint
     * may be missing or come twice: the repository also looks for new
     * transactions on its own, at an interval.
     *
     * @param events receives the hints
     */
    void watch(Events events);

    /**
     * Performs a transaction and records it, as one database transaction.
     * <p>
     * A transaction id that was already committed is not performed again: the
     * call returns the sequence number it got. So the repository can repeat a
     * call whose answer was lost. The store keeps the receipt of a transaction
     * id for a bounded time only, after which a repeated call takes effect
     * again.
     *
     * @param transactionId identifies the transaction
     * @param pdpId the PDP id the addresses hold in
     * @param operations at most one operation per address
     * @return the sequence number of the transaction
     * @throws TransactionRefusedException if the database refuses the
     * transaction for its data, so that trying it again never succeeds
     */
    long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations);

    /**
     * Tells whether the database can store a transaction. The repository asks
     * before it accepts a transaction, on the thread that publishes it, so the
     * store answers without asking the database. A transaction it cannot store
     * is rejected, so that it never holds up the transactions after it.
     *
     * @param operations the operations of the transaction
     * @return whether the database can store it, by default always
     */
    default boolean fits(List<AttributeOperation> operations) {
        return true;
    }

    /**
     * Ends every value of the PDP id whose time to live has passed, as one
     * recorded transaction, or as several if many are due at once. Does
     * nothing if no value is due.
     *
     * @param pdpId the PDP id
     */
    void endDue(String pdpId);

    /**
     * Tells the recorded transactions of a PDP id after a sequence number, in
     * order, up to another one at most. A store may tell only the first of many
     * and say that more follow. A record after the last one asked for does not
     * count, also if it cannot be read.
     *
     * @param pdpId the PDP id
     * @param sequenceNumber the last sequence number the repository has seen
     * @param through the last sequence number to tell
     * @return the transactions, and whether the database still holds all of
     * them
     */
    RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through);

    /**
     * Reads attribute values of a PDP id at one point of its order.
     *
     * @param pdpId the PDP id
     * @param addresses the addresses to read
     * @return the attribute value of every given address, and the point
     */
    StoreRead read(String pdpId, Set<AttributeAddress> addresses);

    /**
     * Reads one page of the values of a PDP id whose addresses the filter
     * selects, in an order of the database that stays the same while the values
     * do not change. A value whose time to live has passed may be listed until
     * it is ended. An address the database holds in a form it cannot read is
     * left out.
     *
     * @param pdpId the PDP id
     * @param filter selects the addresses
     * @param offset how many selected values of the order to skip, at least zero
     * @param limit how many values to list at most, at least one
     * @return the attribute value per address, in the order of the database,
     * {@link AttributeEncoding#MALFORMED} for a value it cannot read
     */
    SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset, int limit);

    /**
     * Counts the values of a PDP id whose addresses the filter selects. A value
     * whose time to live has passed counts until it is ended.
     *
     * @param pdpId the PDP id
     * @param filter selects the addresses
     * @return the number of selected addresses of the PDP id that hold a value
     */
    long count(String pdpId, AttributeFilter filter);

    /** Stops watching and releases the connections. Never throws. */
    @Override
    void close();

    /** Hints that transactions were recorded. Called on any thread. */
    interface Events {

        /**
         * Transactions of a PDP id were recorded.
         *
         * @param pdpId the PDP id
         */
        void recorded(String pdpId);

        /** Hints of any PDP id may have been missed. */
        void mayHaveMissed();
    }

    /**
     * An attribute value as the database holds it.
     *
     * @param value the attribute value, {@link AttributeValue#ABSENT} for none
     * @param timeToLive how long the value still lives when it was read, or
     * {@code null} if it is not limited. Zero or negative if it is due.
     */
    record StoredValue(AttributeValue value, @Nullable Duration timeToLive) {

        /** No value. */
        public static final StoredValue ABSENT = new StoredValue(AttributeValue.ABSENT, null);
    }

    /**
     * A recorded transaction.
     *
     * @param sequenceNumber its sequence number
     * @param values the attribute value of every address it changed,
     * afterwards
     */
    record RecordedTransaction(long sequenceNumber, Map<AttributeAddress, StoredValue> values) {

        /**
         * @param sequenceNumber its sequence number
         * @param values the attribute value of every address it changed
         */
        public RecordedTransaction {
            values = Map.copyOf(values);
        }
    }

    /**
     * Recorded transactions in order.
     *
     * @param transactions the transactions
     * @param complete false if the database no longer holds every transaction
     * that was asked for, or holds one it cannot read
     * @param more true if more transactions follow than one answer holds
     */
    record RecordedTransactions(List<RecordedTransaction> transactions, boolean complete, boolean more) {

        /** No transaction is missing and none follows. */
        public static final RecordedTransactions NONE = new RecordedTransactions(List.of(), true, false);

        /** Transactions are missing. */
        public static final RecordedTransactions MISSING = new RecordedTransactions(List.of(), false, false);

        /**
         * @param transactions the transactions
         * @param complete whether none is missing
         * @param more whether more follow
         */
        public RecordedTransactions {
            transactions = List.copyOf(transactions);
        }
    }

    /**
     * Attribute values at one point of the order of a PDP id.
     *
     * @param sequenceNumber the sequence number of the last transaction the
     * values reflect
     * @param values the attribute value of every address that was read
     */
    record StoreRead(long sequenceNumber, Map<AttributeAddress, StoredValue> values) {

        /**
         * @param sequenceNumber the sequence number the values reflect
         * @param values the attribute value per address
         */
        public StoreRead {
            values = Map.copyOf(values);
        }
    }
}
