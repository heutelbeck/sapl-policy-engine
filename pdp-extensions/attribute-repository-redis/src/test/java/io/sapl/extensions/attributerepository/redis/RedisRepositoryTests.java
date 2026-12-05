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
package io.sapl.extensions.attributerepository.redis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.redis.testcontainers.RedisContainer;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.AttributeRepositoryContractTests;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.Recorder;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.RepositoryStore.RecordedTransaction;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@DisplayName("Persistent attribute repository on Redis")
class RedisRepositoryTests extends AttributeRepositoryContractTests {

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8"));

    private static final AtomicInteger     INSTANCES = new AtomicInteger();
    private static final List<RedisClient> CLIENTS   = new CopyOnWriteArrayList<>();

    private final String                                      prefix      = "test_" + INSTANCES.incrementAndGet();
    private final Map<RepositoryStore, SwitchableConnections> connections = new ConcurrentHashMap<>();

    @AfterAll
    static void shutDownClients() {
        CLIENTS.forEach(RedisClient::shutdown);
    }

    @Override
    protected RepositoryStore newStore() {
        val switchable = new SwitchableConnections(newClient());
        val store      = new RedisRepositoryStore(switchable, prefix);
        connections.put(store, switchable);
        return store;
    }

    @Override
    protected void commitWithoutHint(String pdpId, AttributeOperation... operations) {
        val tag     = "{" + prefix + ":" + pdpId + "}:";
        val changes = new ArrayList<ObjectValue>();
        val fields  = new ArrayList<String>();
        for (val operation : operations) {
            val put     = (Put) operation;
            val address = AttributeEncoding.addressText(put.address());
            changes.add(RecordEncoding.change(address, put.value(), null));
            fields.add(address);
            fields.add(AttributeEncoding.valueText(put.value()));
        }
        fields.addFirst(RecordEncoding.jsonArray(changes));
        try (val connection = newClient().connect()) {
            connection.sync().eval("""
                    local sequence_number = redis.call('INCR', KEYS[3])
                    for index = 2, #ARGV, 2 do
                        redis.call('HSET', KEYS[1], ARGV[index], ARGV[index + 1])
                        redis.call('ZREM', KEYS[2], ARGV[index])
                    end
                    redis.call('XADD', KEYS[4], sequence_number .. '-0', 'changes', ARGV[1], 'at', '0')
                    return sequence_number
                    """, ScriptOutputType.INTEGER,
                    new String[] { tag + "values", tag + "expires", tag + "sequence", tag + "transactions" },
                    fields.toArray(String[]::new));
        }
    }

    @Override
    protected void loseRecords(String pdpId) {
        try (val connection = newClient().connect()) {
            connection.sync().xtrim("{" + prefix + ":" + pdpId + "}:transactions", 0);
        }
    }

    @Override
    protected void setReachable(RepositoryStore store, boolean reachable) {
        connections.get(store).setReachable(reachable);
    }

    @Test
    @DisplayName("A transaction id committed before is not committed again, also after its record was trimmed")
    void whenSameTransactionIdCommittedAgainThenOneEffect() {
        val store = newStore();
        try {
            val id    = UUID.randomUUID();
            val first = store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))));
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(2))));
            loseRecords(PDP_ID);
            assertThat(store.commit(id, PDP_ID, List.of(new Remove(A)))).isEqualTo(first);
            assertThat(application(Recorder.recording()).subscribe(A)).isEqualTo(Map.of(A, present(2)));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("Many values that are due at once end in several short scripts")
    void whenManyValuesDueThenAllEndInSeveralRecords() {
        val operations = new ArrayList<AttributeOperation>();
        val addresses  = new ArrayList<AttributeAddress>();
        for (var i = 0; i < 2_500; i++) {
            val address = new AttributeAddress(null, "test.many", List.of(Value.of(i)), PDP_ID);
            addresses.add(address);
            operations.add(new Put(address, Value.of(i), new TimeToLive.Limited(Duration.ofMillis(1))));
        }
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, operations);
            await().pollDelay(Duration.ofMillis(50)).atMost(WAIT).until(() -> true);
            store.endDue(PDP_ID);
        } finally {
            store.close();
        }
        try (val connection = newClient().connect()) {
            val tag = "{" + prefix + ":" + PDP_ID + "}:";
            assertThat(connection.sync().hlen(tag + "values")).isZero();
            assertThat(connection.sync().xlen(tag + "transactions")).isEqualTo(4);
        }
        assertThat(application(Recorder.recording()).subscribe(addresses.getFirst(), addresses.getLast()))
                .isEqualTo(Map.of(addresses.getFirst(), ABSENT, addresses.getLast(), ABSENT));
    }

    @Test
    @DisplayName("Trimming keeps every record whose retention has not passed, behind many that have")
    void whenManyOldRecordsThenYoungerRecordsStay() {
        val store = new RedisRepositoryStore(new SwitchableConnections(newClient()), prefix, Duration.ofMillis(1500),
                RedisRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        try {
            for (var i = 0; i < 150; i++) {
                store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(i))));
            }
            await().pollDelay(Duration.ofMillis(700)).atMost(WAIT).until(() -> true);
            val kept = store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(101))));
            await().pollDelay(Duration.ofMillis(900)).atMost(WAIT).until(() -> true);
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(102))));
            val recorded = store.transactionsAfter(PDP_ID, kept - 1);
            assertThat(recorded.complete()).isTrue();
            assertThat(recorded.transactions()).extracting(RecordedTransaction::sequenceNumber).containsExactly(kept,
                    kept + 1);
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A receipt kept for less than a millisecond is kept for one, so that the commit succeeds")
    void whenReceiptRetentionBelowMillisecondThenCommitSucceeds() {
        val store = new RedisRepositoryStore(new SwitchableConnections(newClient()), prefix,
                RedisRepositoryStore.DEFAULT_RETENTION, Duration.ofNanos(999_999));
        try {
            assertThat(store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    private static RedisClient newClient() {
        val client = RedisClient.create(REDIS.getRedisURI());
        client.setOptions(RedisAttributeRepositoryProvider.clientOptions());
        CLIENTS.add(client);
        return client;
    }

    /** Connections of one store that the test can cut off Redis. */
    private static final class SwitchableConnections implements RedisRepositoryStore.Connections {

        private final RedisRepositoryStore.Connections opened;
        private final AtomicBoolean                    reachable = new AtomicBoolean(true);
        private final List<AutoCloseable>              created   = new CopyOnWriteArrayList<>();

        SwitchableConnections(RedisClient client) {
            this.opened = RedisRepositoryStore.connectionsOf(client);
        }

        @Override
        public StatefulRedisConnection<String, String> connect() {
            requireReachable();
            val connection = opened.connect();
            created.add(connection);
            return connection;
        }

        @Override
        public StatefulRedisPubSubConnection<String, String> connectPubSub() {
            requireReachable();
            val connection = opened.connectPubSub();
            created.add(connection);
            return connection;
        }

        void setReachable(boolean reachable) {
            this.reachable.set(reachable);
            if (!reachable) {
                for (val connection : created) {
                    try {
                        connection.close();
                    } catch (Exception ignored) {
                        // Closed either way.
                    }
                }
            }
        }

        private void requireReachable() {
            if (!reachable.get()) {
                throw new RedisConnectionException("The test cut the application off Redis.");
            }
        }
    }
}
