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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.redis.testcontainers.RedisContainer;

import io.lettuce.core.AclSetuserArgs;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanIterator;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.AttributeRepositoryContractTests;
import io.sapl.extensions.attributerepository.ContractRecorder;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.RepositoryStore.RecordedTransaction;
import io.sapl.extensions.attributerepository.TransportSecurity;

import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Testcontainers
@DisplayName("Persistent attribute repository on Redis")
class RedisRepositoryIT extends AttributeRepositoryContractTests {

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8"));

    private static final AtomicInteger INSTANCES = new AtomicInteger();

    private final String                                      prefix        = "test_" + INSTANCES.incrementAndGet();
    private final RedisClient                                 admin         = newClient();
    private final List<String>                                users         = new ArrayList<>();
    private final Map<RepositoryStore, SwitchableConnections> connections   = new ConcurrentHashMap<>();
    private final AtomicReference<Throwable>                  pubSubFailure = new AtomicReference<>();

    @Test
    @DisplayName("A transaction too large for an argument of Redis is rejected at once, changes nothing, and the next transaction takes effect")
    void whenTransactionTooLargeForArgumentThenRejectedAndNextApplied() {
        // Each value is within the value limit, so the limit of Redis decides.
        val writer    = applicationWithMaxValueBytes(ContractRecorder.recording(),
                RedisRepositoryStore.MOST_VALUE_BYTES).repository();
        val tooLarge  = new CompletableFuture<PublishResult>();
        val next      = new CompletableFuture<PublishResult>();
        val longest   = Value.of("x".repeat(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS.getMaxStringLength()));
        val addresses = Stream.of("a", "b", "c", "d", "e", "f").map(name -> address("test.huge_" + name)).toList();

        writer.publish(Transaction.of(PDP_ID,
                addresses.stream().map(address -> new Put(address, longest)).toArray(AttributeOperation[]::new)),
                tooLarge::complete);
        writer.publish(Transaction.of(PDP_ID, new Put(B, Value.of(1))), next::complete);

        assertThat(tooLarge).isCompletedWithValue(new Rejected(TOO_LARGE));
        assertThat(next).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(addresses.getFirst(), B))
                .isEqualTo(Map.of(addresses.getFirst(), ABSENT, B, present(1)));
    }

    @Override
    protected RepositoryStore newStore() {
        val switchable = new SwitchableConnections(newClient(), pubSubFailure);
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
        try (val connection = admin.connect()) {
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
        try (val connection = admin.connect()) {
            connection.sync().xtrim("{" + prefix + ":" + pdpId + "}:transactions", 0);
        }
    }

    @Override
    protected void setReachable(RepositoryStore store, boolean reachable) {
        connections.get(store).setReachable(reachable);
    }

    /**
     * Deletes the keys of the prefix in every database and the users the test
     * created, and shuts the client of the test down. Each store shut its own
     * client down when it closed.
     */
    @Override
    protected void removeWhatTheTestLeft() {
        try (val connection = admin.connect()) {
            val commands  = connection.sync();
            val databases = Integer.parseInt(commands.configGet("databases").get("databases"));
            for (var database = 0; database < databases; database++) {
                commands.select(database);
                val keys = ScanIterator.scan(commands, ScanArgs.Builder.matches("{" + prefix + ":*")).stream().toList();
                if (!keys.isEmpty()) {
                    commands.del(keys.toArray(String[]::new));
                }
            }
            if (!users.isEmpty()) {
                commands.aclDeluser(users.toArray(String[]::new));
            }
        } finally {
            admin.shutdown();
        }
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
            assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, present(2)));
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
            val address = new AttributeAddress(null, "test.many", List.of(Value.of(i)));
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
        try (val connection = admin.connect()) {
            val tag = "{" + prefix + ":" + PDP_ID + "}:";
            assertThat(connection.sync().hlen(tag + "values")).isZero();
            assertThat(connection.sync().xlen(tag + "transactions")).isEqualTo(4);
        }
        assertThat(application(ContractRecorder.recording()).subscribe(addresses.getFirst(), addresses.getLast()))
                .isEqualTo(Map.of(addresses.getFirst(), ABSENT, addresses.getLast(), ABSENT));
    }

    @Test
    @DisplayName("Trimming keeps every record whose retention has not passed, behind many that have")
    void whenManyOldRecordsThenYoungerRecordsStay() {
        val store = new RedisRepositoryStore(new SwitchableConnections(newClient(), new AtomicReference<>()), prefix,
                Duration.ofMillis(1500), RedisRepositoryStore.DEFAULT_RECEIPT_RETENTION);
        try {
            for (var i = 0; i < 150; i++) {
                store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(i))));
            }
            await().pollDelay(Duration.ofMillis(700)).atMost(WAIT).until(() -> true);
            val kept = store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(101))));
            await().pollDelay(Duration.ofMillis(900)).atMost(WAIT).until(() -> true);
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(102))));
            val recorded = store.transactionsAfter(PDP_ID, kept - 1, Long.MAX_VALUE);
            assertThat(recorded).satisfies(r -> assertThat(r.complete()).isTrue(), r -> assertThat(r.transactions())
                    .extracting(RecordedTransaction::sequenceNumber).containsExactly(kept, kept + 1));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A receipt kept for less than a millisecond is kept for one, so that the commit succeeds")
    void whenReceiptRetentionBelowMillisecondThenCommitSucceeds() {
        val store = new RedisRepositoryStore(new SwitchableConnections(newClient(), new AtomicReference<>()), prefix,
                RedisRepositoryStore.DEFAULT_RETENTION, Duration.ofNanos(999_999));
        try {
            assertThat(store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    static Stream<Arguments> unexpectedFailures() {
        return Stream.of(arguments("an exception", new IllegalStateException("The test failed the subscription.")),
                arguments("an error", new AssertionError("The test failed the subscription.")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unexpectedFailures")
    @DisplayName("A subscription that fails once with an unexpected failure is tried again, so hints keep coming")
    void whenSubscriptionFailsOnceThenHintsStillArrive(String ignored, Throwable failure) {
        pubSubFailure.set(failure);
        val reader = application(ContractRecorder.recording(), USUAL_CAPACITY, Duration.ofHours(1));
        reader.subscribe(A);
        application(ContractRecorder.recording()).publish(new Put(A, Value.of(1)));
        await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).contains(present(1)));
    }

    @Test
    @DisplayName("A repository created from a configuration keeps its values in the configured Redis database")
    void whenDatabaseConfiguredThenValuesKeptThere() {
        val fields = new Binder(new MapConfigurationPropertySource(Map.of("host", REDIS.getHost(), "port",
                REDIS.getFirstMappedPort(), "database", 3, "key-prefix", prefix)));
        val store  = new RedisAttributeRepositoryProvider().createStore(fields, TransportSecurity.plainText());
        try (val repository = new PersistentAttributeRepository(store)) {
            val result = new CompletableFuture<PublishResult>();
            repository.publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), result::complete);
            assertThat(result).succeedsWithin(WAIT).isEqualTo(PublishResult.APPLIED);
        }
        val values = "{" + prefix + ":" + PDP_ID + "}:values";
        try (val connection = admin.connect()) {
            assertThat(connection.sync().exists(values)).isZero();
            connection.sync().select(3);
            assertThat(connection.sync().exists(values)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("A commit whose trimming is not allowed still succeeds once")
    void whenTrimmingDeniedThenCommitStillSucceeds() {
        val store = storeOfUserWithout(CommandType.XTRIM);
        try {
            assertThat(store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = CommandType.class, names = { "SET", "XADD", "INCR", "HSET" })
    @DisplayName("A commit with a write that is not allowed fails without changing anything, also when repeated")
    void whenWriteDeniedThenCommitChangesNothing(CommandType deniedCommand) {
        val store         = storeOfUserWithout(deniedCommand);
        val transactionId = UUID.randomUUID();
        val operations    = List.<AttributeOperation>of(new Put(A, Value.of(1)));
        try {
            assertThatThrownBy(() -> store.commit(transactionId, PDP_ID, operations))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.commit(transactionId, PDP_ID, operations))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            store.close();
        }
        try (val connection = admin.connect()) {
            val tag = "{" + prefix + ":" + PDP_ID + "}:";
            assertThat(connection.sync().exists(tag + "values", tag + "sequence", tag + "transactions",
                    tag + "receipt:" + transactionId)).isZero();
        }
    }

    private RedisRepositoryStore storeOfUserWithout(CommandType deniedCommand) {
        val user = "without_" + deniedCommand.name().toLowerCase() + "_" + prefix;
        try (val connection = admin.connect()) {
            connection.sync().aclSetuser(user, AclSetuserArgs.Builder.on().addPassword("secret").allKeys().allChannels()
                    .allCommands().removeCommand(deniedCommand));
        }
        val client = RedisClient.create(RedisURI.Builder.redis(REDIS.getHost(), REDIS.getFirstMappedPort())
                .withAuthentication(user, "secret".toCharArray()).build());
        client.setOptions(RedisAttributeRepositoryProvider.clientOptions());
        users.add(user);
        return new RedisRepositoryStore(RedisRepositoryStore.connectionsOf(client), prefix);
    }

    private static RedisClient newClient() {
        val client = RedisClient.create(REDIS.getRedisURI());
        client.setOptions(RedisAttributeRepositoryProvider.clientOptions());
        return client;
    }

    /**
     * Connections of one store that the test can cut off Redis. Closing them
     * shuts their client down.
     */
    private static final class SwitchableConnections implements RedisRepositoryStore.Connections {

        private final RedisRepositoryStore.Connections opened;
        private final AtomicReference<Throwable>       pubSubFailure;
        private final AtomicBoolean                    reachable = new AtomicBoolean(true);
        private final List<AutoCloseable>              created   = new CopyOnWriteArrayList<>();

        SwitchableConnections(RedisClient client, AtomicReference<Throwable> pubSubFailure) {
            this.opened        = RedisRepositoryStore.connectionsOf(client);
            this.pubSubFailure = pubSubFailure;
        }

        @Override
        public RedisRepositoryStore.CommandConnection connect() {
            requireReachable();
            val connection = opened.connect();
            created.add(connection);
            return connection;
        }

        @Override
        public StatefulRedisPubSubConnection<String, String> connectPubSub() {
            requireReachable();
            switch (pubSubFailure.getAndSet(null)) {
            case Error error                -> throw error;
            case RuntimeException exception -> throw exception;
            case null, default              -> {
                // No failure to inject.
            }
            }
            val connection = opened.connectPubSub();
            created.add(connection);
            return connection;
        }

        @Override
        public void close() {
            opened.close();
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
