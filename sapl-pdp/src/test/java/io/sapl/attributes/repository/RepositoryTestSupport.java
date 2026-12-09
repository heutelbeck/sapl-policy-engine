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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeValue.Present;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Addresses, values and waiting helpers for the repository tests.
 */
@UtilityClass
class RepositoryTestSupport {

    /** The longest a test waits for the repository. Generous for slow CI. */
    static final Duration WAIT = Duration.ofSeconds(20);

    /** So many levels of nesting that a check recursing through all of them overflows the stack. */
    static final int DEEPER_THAN_A_STACK = 100_000;

    /** The PDP id of the tests that use one PDP id. */
    static final String PDP_ID = "alpha";

    /** Another PDP id, for the tests that tell two apart. */
    static final String OTHER_PDP_ID = "beta";

    static final AttributeAddress A = address("test.a");
    static final AttributeAddress B = address("test.b");
    static final AttributeAddress C = address("test.c");

    /** A change at this address holds the worker in a holding listener. */
    static final AttributeAddress HELD = address("test.held");

    static AttributeAddress address(String name) {
        return new AttributeAddress(null, name, List.of());
    }

    static Present present(long number) {
        return new Present(Value.of(number));
    }

    /**
     * A number inside the given levels of nesting, which are arrays and objects
     * in turn.
     */
    static Value nested(int levels) {
        Value value = Value.of(1);
        for (var level = 0; level < levels; level++) {
            value = level % 2 == 0 ? Value.ofArray(value) : ObjectValue.builder().put("nested", value).build();
        }
        return value;
    }

    /**
     * Publishes a transaction and waits for its result. Since the result
     * arrives after the listener was told the change of the transaction, every
     * change of this and every earlier transaction is recorded on return.
     */
    @SneakyThrows
    static PublishResult publishAndWait(AttributeRepository repository, Transaction transaction) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(transaction, result::complete);
        return result.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    static PublishResult putAndWait(AttributeRepository repository, AttributeAddress address, long number) {
        return putAndWait(repository, PDP_ID, address, number);
    }

    static PublishResult putAndWait(AttributeRepository repository, String pdpId, AttributeAddress address,
            long number) {
        return publishAndWait(repository, Transaction.of(pdpId, new AttributeOperation.Put(address, Value.of(number))));
    }

    static PublishResult removeAndWait(AttributeRepository repository, String pdpId, AttributeAddress address) {
        return publishAndWait(repository, Transaction.of(pdpId, new AttributeOperation.Remove(address)));
    }

    /** Subscribes addresses of {@link #PDP_ID} and waits for the answer. */
    static Map<AttributeAddress, AttributeValue> subscribeAndWait(AttributeRepository repository,
            AttributeAddress... addresses) {
        return subscribeAndWait(repository, PDP_ID, addresses);
    }

    /** Subscribes addresses of a PDP id and waits for the answer. */
    @SneakyThrows
    static Map<AttributeAddress, AttributeValue> subscribeAndWait(AttributeRepository repository, String pdpId,
            AttributeAddress... addresses) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        repository.subscribe(pdpId, Set.of(addresses), answer::complete);
        return answer.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }
}
