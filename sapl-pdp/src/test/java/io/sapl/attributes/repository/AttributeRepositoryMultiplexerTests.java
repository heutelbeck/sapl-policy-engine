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

import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.PDP_ID;
import static io.sapl.attributes.repository.RepositoryTestSupport.WAIT;
import static io.sapl.attributes.repository.RepositoryTestSupport.present;
import static io.sapl.attributes.repository.RepositoryTestSupport.putAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.val;

@DisplayName("An attribute repository where a multiplexer is asked for")
class AttributeRepositoryMultiplexerTests {

    private record Change(String attributeRepository, String pdpId, Map<AttributeAddress, AttributeValue> changes) {}

    @Test
    @DisplayName("a repository without instances answers a subscription whatever instance it names, and reports its changes without the name of an instance")
    void whenRepositoryHasNoInstancesThenItAnswersEveryNameAndReportsWithoutName() {
        val changes = new CopyOnWriteArrayList<Change>();
        val answer  = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        try (val repository = new InMemoryAttributeRepository()) {
            val multiplexer = AttributeRepositoryMultiplexer.of(repository);
            multiplexer.registerListener((name, pdpId, changed) -> changes.add(new Change(name, pdpId, changed)));
            putAndWait(repository, A, 1);

            multiplexer.subscribe("named", PDP_ID, Set.of(A), answer::complete);
            assertThat(answer.orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS).join()).isEqualTo(Map.of(A, present(1)));

            putAndWait(repository, A, 2);
            await().atMost(WAIT).untilAsserted(
                    () -> assertThat(changes).containsExactly(new Change(null, PDP_ID, Map.of(A, present(2)))));

            multiplexer.unsubscribe("named", PDP_ID, Set.of(A));
            putAndWait(repository, A, 3);
            assertThat(changes).hasSize(1);
        }
    }

    @Test
    @DisplayName("a repository that has instances is its own multiplexer")
    void whenRepositoryHasInstancesThenItIsItsOwnMultiplexer() {
        try (val withInstances = new WithInstances()) {
            assertThat(AttributeRepositoryMultiplexer.of(withInstances)).isSameAs(withInstances);
        }
    }

    private static final class WithInstances implements AttributeRepository, AttributeRepositoryMultiplexer {

        private final AttributeRepository instance = new InMemoryAttributeRepository();

        @Override
        public void registerListener(Listener listener) {
            instance.registerListener((pdpId, changes) -> listener.onChange("instance", pdpId, changes));
        }

        @Override
        public void subscribe(String attributeRepository, String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            instance.subscribe(pdpId, addresses, answer);
        }

        @Override
        public void unsubscribe(String attributeRepository, String pdpId, Set<AttributeAddress> addresses) {
            instance.unsubscribe(pdpId, addresses);
        }

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            instance.publish(transaction, callback);
        }

        @Override
        public void publish(Transaction transaction) {
            instance.publish(transaction);
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            instance.registerListener(listener);
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            instance.subscribe(pdpId, addresses, answer);
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            instance.unsubscribe(pdpId, addresses);
        }

        @Override
        public void close() {
            instance.close();
        }
    }
}
