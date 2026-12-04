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

    /** The transaction took effect. */
    record Applied() implements PublishResult {}

    /**
     * The transaction did not take effect, and none of its operations did.
     *
     * @param reason why it was rejected
     */
    record Rejected(@NonNull Reason reason) implements PublishResult {}

    /** Why a transaction was rejected. */
    enum Reason {
        /**
         * The repository has as many transactions waiting as it accepts. Trying
         * again later can succeed.
         */
        QUEUE_FULL,
        /** The repository is closed. Trying again never succeeds. */
        CLOSED
    }
}
