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

import lombok.NonNull;

/**
 * The outcome of publishing a {@link Transaction}.
 *
 * @since 5.0.0
 */
public sealed interface PublishResult {

    /** The transaction took effect. */
    PublishResult APPLIED = new Applied();

    /**
     * The transaction took effect. A repository that keeps its values in a
     * database has stored it there, and every later read and every later report
     * to the listener includes it.
     */
    record Applied() implements PublishResult {}

    /**
     * The transaction was rejected. For {@link Reason#QUEUE_FULL},
     * {@link Reason#TOO_LARGE} and {@link Reason#REFUSED} none of its
     * operations took effect. For
     * {@link Reason#CLOSED} its outcome may be unknown, see there.
     *
     * @param reason why it was rejected
     */
    record Rejected(@NonNull Reason reason) implements PublishResult {}

    /**
     * The transaction was rejected, because a value in it is larger than the
     * value limit of the repository for its PDP id. None of its operations
     * took effect. Trying again never succeeds.
     *
     * @param maxValueBytes the value limit, the most bytes of the text of a
     * value
     */
    record ValueTooLarge(int maxValueBytes) implements PublishResult {}

    /** Why a transaction was rejected. */
    enum Reason {
        /**
         * The repository has as many transactions waiting as it accepts. Trying
         * again later can succeed.
         */
        QUEUE_FULL,
        /**
         * The transaction is larger than the database of the repository can
         * store. Trying again never succeeds.
         */
        TOO_LARGE,
        /**
         * The database refuses the transaction for its data. None of its
         * operations took effect. Trying again never succeeds.
         */
        REFUSED,
        /**
         * The transaction did not take effect within the time the repository
         * gives it, as when its database could not be reached. It never takes
         * effect later, so trying again is safe. Only if the repository had
         * sent it to its database when the connection broke can it have taken
         * effect before.
         */
        TIMED_OUT,
        /**
         * The repository is closed. Trying again at this repository never
         * succeeds. A transaction that waited for the database of the repository
         * when it closed may have taken effect. Put and remove are idempotent, so
         * publishing it again to the next repository is safe.
         */
        CLOSED
    }
}
