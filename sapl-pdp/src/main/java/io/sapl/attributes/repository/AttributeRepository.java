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

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import lombok.NonNull;
import lombok.val;

/**
 * Holds attribute values that applications publish, and tells its listener
 * how the attribute values at subscribed addresses change.
 * <p>
 * The repository applies transactions, subscriptions and the end of a time to
 * live one after the other, in one order. Every answer and every change it
 * reports belongs to a place in this order, so a subscriber sees a consistent,
 * ordered stream and never has to check it.
 * <p>
 * No method blocks for longer than it takes to hand over its job, and none
 * throws because of a runtime situation. A {@code null} argument is a
 * programming error and throws.
 * <p>
 * Callbacks run on the thread where their result arises: on the caller before
 * the method returns, or on the thread that applies the transactions. A
 * callback must not block for long or do large IO, because every later job
 * waits for it. Neither does it open subscriptions at the attribute broker or
 * wait for a decision. An exception it throws is caught and logged, and the
 * repository goes on.
 *
 * @since 5.0.0
 */
public interface AttributeRepository extends AutoCloseable {

    /** The value limit of a repository that is given none, one MiB. */
    int DEFAULT_MAX_VALUE_BYTES = 1024 * 1024;

    /**
     * Tells whether a transaction keeps a value limit. A value counts with the
     * bytes in UTF-8 of its text for a database, as
     * {@link AttributeEncoding#valueText} writes it, in every repository, also
     * in one that holds its values in memory. The address does not count.
     *
     * @param transaction a transaction
     * @param maxValueBytes the value limit, the most bytes of the text of a
     * value
     * @return whether the value of every put of the transaction has at most
     * so many bytes
     */
    static boolean fits(@NonNull Transaction transaction, int maxValueBytes) {
        for (val operation : transaction.operations()) {
            if (operation instanceof Put(var address, var value, var timeToLive)
                    && !AttributeEncoding.fitsIn(AttributeEncoding.valueText(value), maxValueBytes)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Publishes a transaction and tells its result.
     * <p>
     * The result is {@link PublishResult#APPLIED} once the transaction took
     * effect: a repository that keeps its values in a database has stored it
     * there, and every later read and every later report to the listener
     * includes it. It is a {@link PublishResult.Rejected rejection} if the
     * repository holds as many waiting transactions as it accepts, if the
     * transaction is larger than it can store, if its database refuses the data
     * of the transaction, if it could not take effect within the time the
     * repository gives it, or if it is closed. A transaction rejected for its
     * size, its data or a full queue changes nothing. One rejected for its time
     * never takes effect later. One rejected because
     * the repository closed while the transaction waited for its database may
     * have taken effect. Put and remove are idempotent, so publishing such a
     * transaction again to the next repository is safe.
     *
     * @param transaction the transaction
     * @param callback receives the result once
     */
    void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback);

    /**
     * Publishes a transaction without asking for its result. A rejection is
     * logged.
     *
     * @param transaction the transaction
     */
    void publish(@NonNull Transaction transaction);

    /**
     * Puts a value without a limit to its time to live at an address.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @param value the value
     */
    default void put(@NonNull String pdpId, @NonNull AttributeAddress address, @NonNull Value value) {
        publish(Transaction.of(pdpId, new Put(address, value)));
    }

    /**
     * Puts a value without a limit to its time to live at an address and tells
     * the result.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @param value the value
     * @param callback receives the result once
     */
    default void put(@NonNull String pdpId, @NonNull AttributeAddress address, @NonNull Value value,
            @NonNull Consumer<PublishResult> callback) {
        publish(Transaction.of(pdpId, new Put(address, value)), callback);
    }

    /**
     * Puts a value at an address.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @param value the value
     * @param timeToLive how long the value lives
     */
    default void put(@NonNull String pdpId, @NonNull AttributeAddress address, @NonNull Value value,
            @NonNull TimeToLive timeToLive) {
        publish(Transaction.of(pdpId, new Put(address, value, timeToLive)));
    }

    /**
     * Puts a value at an address and tells the result.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @param value the value
     * @param timeToLive how long the value lives
     * @param callback receives the result once
     */
    default void put(@NonNull String pdpId, @NonNull AttributeAddress address, @NonNull Value value,
            @NonNull TimeToLive timeToLive, @NonNull Consumer<PublishResult> callback) {
        publish(Transaction.of(pdpId, new Put(address, value, timeToLive)), callback);
    }

    /**
     * Removes the value at an address.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     */
    default void remove(@NonNull String pdpId, @NonNull AttributeAddress address) {
        publish(Transaction.of(pdpId, new Remove(address)));
    }

    /**
     * Removes the value at an address and tells the result.
     *
     * @param pdpId the PDP id the address holds in
     * @param address the address
     * @param callback receives the result once
     */
    default void remove(@NonNull String pdpId, @NonNull AttributeAddress address,
            @NonNull Consumer<PublishResult> callback) {
        publish(Transaction.of(pdpId, new Remove(address)), callback);
    }

    /**
     * Registers the one listener of this repository. It receives the changes
     * of the attribute values at subscribed addresses, each with the PDP id the
     * addresses hold in. It is registered before the first subscription.
     *
     * @param listener receives the changes
     * @throws IllegalStateException if a listener is already registered
     */
    void registerListener(@NonNull RepositoryListener listener);

    /**
     * Subscribes addresses of one PDP id and tells their attribute values.
     * <p>
     * The answer contains every given address, also one without a value and
     * one that was subscribed before. It arrives once, at the place of the
     * subscription in the order of the repository: it reflects every
     * transaction before, and the listener receives every change after. An
     * address subscribed several times stays subscribed until it is
     * unsubscribed as often.
     * <p>
     * After {@link #close()} the answer makes every given address
     * {@link AttributeValue.Unavailable unavailable}, as the last change of
     * {@code close} does for the addresses subscribed before. It still keeps
     * its place in the order: it arrives after the changes of the transactions
     * accepted before {@code close}. Once the repository has performed all of
     * them, the answer arrives at once on the caller.
     * <p>
     * Without a registered listener it throws, also after {@code close}.
     *
     * @param pdpId the PDP id the addresses hold in
     * @param addresses the addresses
     * @param answer receives the attribute value per given address once
     * (unmodifiable)
     * @throws IllegalStateException if no listener is registered
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    void subscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses,
            @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer);

    /**
     * Unsubscribes addresses of one PDP id once. An address whose
     * subscriptions are all unsubscribed is no longer reported to the
     * listener. After {@link #close()} nothing happens.
     *
     * @param pdpId the PDP id the addresses hold in
     * @param addresses the addresses
     * @throws IllegalStateException if no listener is registered
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    void unsubscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses);

    /**
     * Closes the repository. The listener receives a last change per PDP id
     * that makes every subscribed address
     * {@link AttributeValue.Unavailable unavailable}.
     * Afterwards every transaction is rejected as
     * {@link PublishResult.Reason#CLOSED closed}.
     */
    @Override
    void close();
}
