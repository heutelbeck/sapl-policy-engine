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

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import lombok.val;

import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@DisplayName("Persistent attribute repository on a database in memory")
class FakeDatabaseRepositoryTests extends AttributeRepositoryContractTests {

    private final FakeDatabase database = new FakeDatabase();

    @Override
    protected RepositoryStore newStore() {
        return database.store();
    }

    @Override
    protected void commitWithoutHint(String pdpId, AttributeOperation... operations) {
        database.commitQuietly(pdpId, operations);
    }

    @Override
    protected void loseRecords(String pdpId) {
        database.loseRecords(pdpId);
    }

    @Override
    protected void setReachable(RepositoryStore store, boolean reachable) {
        ((FakeDatabase.Store) store).unreachable.set(!reachable);
    }

    @Test
    @DisplayName("A transaction whose commit answer was lost takes effect once")
    void whenCommitAnswerLostThenTransactionTakesEffectOnce() throws InterruptedException {
        val application = application(Recorder.recording());
        val store       = (FakeDatabase.Store) application.store();
        store.loseNextAnswer.set(true);
        val reachableAgain = Thread.ofVirtual().start(() -> {
            await().atMost(WAIT).until(() -> store.unreachable.get());
            store.unreachable.set(false);
        });
        assertThat(application.publish(new Put(A, Value.of(1)))).isEqualTo(APPLIED);
        assertThat(reachableAgain.join(WAIT)).isTrue();
        assertThat(database.commits.get()).isEqualTo(1);
        assertThat(application.subscribe(A)).isEqualTo(Map.of(A, present(1)));
    }

    @Test
    @DisplayName("Closing the repository closes its database connection")
    void whenClosedThenStoreClosed() {
        val application = application(Recorder.recording());
        application.repository().close();
        await().atMost(WAIT).until(() -> ((FakeDatabase.Store) application.store()).closed.get());
    }
}
