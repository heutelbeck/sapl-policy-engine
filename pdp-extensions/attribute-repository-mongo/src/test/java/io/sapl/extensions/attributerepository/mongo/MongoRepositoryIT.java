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
package io.sapl.extensions.attributerepository.mongo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoTimeoutException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.Filters;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.AttributeRepositoryContractTests;
import io.sapl.extensions.attributerepository.ContractRecorder;
import io.sapl.extensions.attributerepository.RepositoryStore;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@DisplayName("Persistent attribute repository on MongoDB")
class MongoRepositoryIT extends AttributeRepositoryContractTests {

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0").withReplicaSet();

    private static final String DATABASE = "sapl";
    /**
     * The prefix of every test. Each test empties the collections instead of
     * dropping them, since MongoDB keeps the files of a dropped collection
     * open for minutes, and new collections for every test would exhaust the
     * open files of the database.
     */
    private static final String PREFIX   = "test";

    private final Map<RepositoryStore, SwitchableClients> clients  = new ConcurrentHashMap<>();
    private final AtomicBoolean                           hintsOff = new AtomicBoolean();

    @Override
    protected RepositoryStore newStore() {
        val switchable = new SwitchableClients();
        val store      = new HintsOffStore(
                new MongoRepositoryStore(switchable::create, DATABASE, PREFIX, MongoRepositoryStore.DEFAULT_RETENTION),
                hintsOff);
        clients.put(store, switchable);
        return store;
    }

    /**
     * Commits through a store of its own. MongoDB tells every watcher of a
     * written record, so the hints of every application are dropped from now
     * on, and only reading finds the transaction.
     */
    @Override
    protected void commitWithoutHint(String pdpId, AttributeOperation... operations) {
        hintsOff.set(true);
        commitThroughOwnStore(pdpId, operations);
    }

    private void commitThroughOwnStore(String pdpId, AttributeOperation... operations) {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), pdpId, List.of(operations));
        } finally {
            store.close();
        }
    }

    @Override
    protected void loseRecords(String pdpId) {
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            client.getDatabase(DATABASE).getCollection(PREFIX + "_transactions")
                    .deleteMany(Filters.eq("_id.pdpId", pdpId));
        }
    }

    @Override
    protected void setReachable(RepositoryStore store, boolean reachable) {
        clients.get(store).setReachable(reachable);
    }

    /**
     * Ends the sessions a test left on the server by cutting a client off in a
     * transaction, which would hold its locks for a minute. Then empties the
     * collections of the prefix, and drops one whose options a test changed,
     * so that the next test starts on empty collections as the first did. The
     * client of every store was closed with its store.
     */
    @Override
    protected void removeWhatTheTestLeft() {
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            client.getDatabase("admin").runCommand(new Document("killAllSessions", List.of()));
            val database = client.getDatabase(DATABASE);
            for (val collection : database.listCollections().into(new ArrayList<>())) {
                val name = collection.getString("name");
                if (name.startsWith(PREFIX + "_")) {
                    if (collection.get("options", Document.class).isEmpty()) {
                        database.getCollection(name).deleteMany(new Document());
                    } else {
                        database.getCollection(name).drop();
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("A transaction the database refuses for its data is rejected and does not hold up the next one")
    void whenDatabaseRefusesTransactionThenRejectedAndNextApplied() {
        val application = application(ContractRecorder.recording());
        application.subscribe(B);
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            client.getDatabase(DATABASE)
                    .runCommand(new Document("collMod", PREFIX + "_values")
                            .append("validator", new Document("name", new Document("$ne", "sapl.refused")))
                            .append("validationLevel", "strict"));
        }

        assertThat(application.publish(new Put(address("sapl.refused"), Value.of(1)))).isEqualTo(new Rejected(REFUSED));
        assertThat(application.publish(new Put(B, Value.of(2)))).isEqualTo(APPLIED);
    }

    @Test
    @DisplayName("A transaction id committed before is not committed again")
    void whenSameTransactionIdCommittedTwiceThenOneEffect() {
        val store = newStore();
        try {
            val id     = UUID.randomUUID();
            val first  = store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))));
            val second = store.commit(id, PDP_ID, List.of(new Remove(A)));
            assertThat(second).isEqualTo(first);
            try (val client = MongoClients.create(MONGO.getConnectionString())) {
                assertThat(
                        client.getDatabase(DATABASE).getCollection(PREFIX + "_values").countDocuments(new Document()))
                        .isEqualTo(1);
            }
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A transaction id is not committed again after its record was trimmed and another writer wrote")
    void whenRecordTrimmedThenTransactionIdStillNotCommittedAgain() {
        val store = newStore();
        try {
            val id    = UUID.randomUUID();
            val first = store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))));
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(2))));
            loseRecords(PDP_ID);
            assertThat(store.commit(id, PDP_ID, List.of(new Put(A, Value.of(1))))).isEqualTo(first);
            assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, present(2)));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("Two applications that end the same due value at once record its end once")
    void whenTwoApplicationsEndDueAtOnceThenOneRecord() {
        val writer = newStore();
        try {
            writer.commit(UUID.randomUUID(), PDP_ID,
                    List.of(new Put(A, Value.of(1), new TimeToLive.Limited(Duration.ofMillis(1)))));
        } finally {
            writer.close();
        }
        await().pollDelay(Duration.ofMillis(50)).atMost(WAIT).until(() -> true);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val sweepers = new ArrayList<CompletableFuture<Void>>();
            for (var i = 0; i < 4; i++) {
                val store = newStore();
                sweepers.add(CompletableFuture.runAsync(() -> {
                    try {
                        store.endDue(PDP_ID);
                    } finally {
                        store.close();
                    }
                }, executor));
            }
            assertThat(sweepers).allSatisfy(sweeper -> assertThat(sweeper).succeedsWithin(WAIT));
        }
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            assertThat(client.getDatabase(DATABASE).getCollection(PREFIX + "_transactions")
                    .countDocuments(Filters.eq("_id.pdpId", PDP_ID))).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("Records written after the collection of records was dropped are still noticed without polling")
    void whenRecordCollectionDroppedThenChangesStillNoticed() {
        val reader = application(ContractRecorder.recording(), 16, Duration.ofHours(1));
        reader.subscribe(A);
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            client.getDatabase(DATABASE).getCollection(PREFIX + "_transactions").drop();
        }
        await().pollDelay(Duration.ofMillis(500)).atMost(WAIT).until(() -> true);
        commitThroughOwnStore(PDP_ID, new Put(A, Value.of(1)));
        await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).contains(present(1)));
    }

    @Test
    @DisplayName("Many values that are due at once end in several records that each stay small")
    void whenManyValuesDueThenAllEndInSeveralRecords() {
        val count      = 2_500;
        val operations = new ArrayList<AttributeOperation>();
        val addresses  = new ArrayList<AttributeAddress>();
        for (var i = 0; i < count; i++) {
            val address = new AttributeAddress(null, "test.many", List.of(Value.of(i)), PDP_ID);
            addresses.add(address);
            operations.add(new Put(address, Value.of(i), new TimeToLive.Limited(Duration.ofMillis(1))));
        }
        commitWithoutHint(PDP_ID, operations.toArray(AttributeOperation[]::new));
        await().pollDelay(Duration.ofMillis(50)).atMost(WAIT).until(() -> true);
        val store = newStore();
        try {
            store.endDue(PDP_ID);
        } finally {
            store.close();
        }
        try (val client = MongoClients.create(MONGO.getConnectionString())) {
            val database = client.getDatabase(DATABASE);
            assertThat(database.getCollection(PREFIX + "_values").countDocuments(new Document())).isZero();
            assertThat(database.getCollection(PREFIX + "_transactions").countDocuments(Filters.eq("_id.pdpId", PDP_ID)))
                    .isEqualTo(4);
        }
        assertThat(application(ContractRecorder.recording()).subscribe(addresses.getFirst(), addresses.getLast()))
                .isEqualTo(Map.of(addresses.getFirst(), ABSENT, addresses.getLast(), ABSENT));
    }

    @Test
    @DisplayName("Due values whose addresses together exceed the size of one document still end and are read")
    void whenDueAddressesExceedDocumentSizeThenAllEnd() {
        val entity    = Value.of("x".repeat(17_000));
        val addresses = new ArrayList<AttributeAddress>();
        val store     = newStore();
        try {
            for (var commit = 0; commit < 10; commit++) {
                val operations = new ArrayList<AttributeOperation>();
                for (var i = 0; i < 100; i++) {
                    val address = new AttributeAddress(entity, "test.large", List.of(Value.of(commit * 100 + i)),
                            PDP_ID);
                    addresses.add(address);
                    operations.add(new Put(address, Value.of(i), new TimeToLive.Limited(Duration.ofMillis(1))));
                }
                store.commit(UUID.randomUUID(), PDP_ID, operations);
            }
            await().pollDelay(Duration.ofMillis(50)).atMost(WAIT).until(() -> true);
            store.endDue(PDP_ID);
            assertThat(store.read(PDP_ID, Set.copyOf(addresses)).values().values())
                    .containsOnly(RepositoryStore.StoredValue.ABSENT);
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A record whose changes are not text counts as missing")
    void whenRecordChangesOfWrongTypeThenMissing() {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            try (val client = MongoClients.create(MONGO.getConnectionString())) {
                client.getDatabase(DATABASE).getCollection(PREFIX + "_transactions")
                        .updateOne(Filters.eq("_id.pdpId", PDP_ID), new Document("$set", new Document("changes", 5)));
            }
            assertThat(store.transactionsAfter(PDP_ID, 0, Long.MAX_VALUE).complete()).isFalse();
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("An unreadable record after the last one asked for does not hide the ones before it")
    void whenLaterRecordUnreadableThenEarlierStillTold() {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(99))));
            try (val client = MongoClients.create(MONGO.getConnectionString())) {
                client.getDatabase(DATABASE).getCollection(PREFIX + "_transactions").updateOne(
                        Filters.eq("_id", new Document("pdpId", PDP_ID).append("sequenceNumber", 2L)),
                        new Document("$set", new Document("changes", 5)));
            }
            val recorded = store.transactionsAfter(PDP_ID, 0, 1);
            assertThat(recorded).satisfies(r -> assertThat(r.complete()).isTrue(), r -> assertThat(r.transactions())
                    .extracting(RepositoryStore.RecordedTransaction::sequenceNumber).containsExactly(1L));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A value row not written by the repository is unavailable, and the other rows of the read are not")
    void whenValueRowMalformedThenOnlyItUnavailable() {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1)), new Put(B, Value.of(2))));
            try (val client = MongoClients.create(MONGO.getConnectionString())) {
                client.getDatabase(DATABASE).getCollection(PREFIX + "_values").updateOne(
                        Filters.eq("_id.key", AttributeEncoding.addressText(B)),
                        new Document("$set", new Document("value", 5)));
            }
            assertThat(store.read(PDP_ID, Set.of(A, B)).values())
                    .isEqualTo(Map.of(A, new RepositoryStore.StoredValue(present(1), null), B,
                            new RepositoryStore.StoredValue(AttributeEncoding.MALFORMED, null)));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("An address too large to ever be stored is absent, and the other addresses of the read keep their values")
    void whenAddressTooLargeToStoreThenAbsentAndOthersRead() {
        val store = newStore();
        try {
            store.commit(UUID.randomUUID(), PDP_ID, List.of(new Put(A, Value.of(1))));
            val huge = new AttributeAddress(Value.of("x".repeat(17_500_000)), "test.huge", List.of(), PDP_ID);
            assertThat(store.read(PDP_ID, Set.of(A, huge)).values()).isEqualTo(Map.of(A,
                    new RepositoryStore.StoredValue(present(1), null), huge, RepositoryStore.StoredValue.ABSENT));
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("A transaction too large for a document of MongoDB is rejected at once, changes nothing, and the next transaction takes effect")
    void whenTransactionTooLargeForDocumentThenRejectedAndNextApplied() {
        // Each value is within the value limit, so the size limit of the record decides.
        val writer   = applicationWithMaxValueBytes(ContractRecorder.recording(), MongoRepositoryStore.MOST_VALUE_BYTES)
                .repository();
        val tooLarge = new CompletableFuture<PublishResult>();
        val next     = new CompletableFuture<PublishResult>();
        val half     = Value.of("x".repeat(9_000_000));

        writer.publish(Transaction.of(new Put(A, half), new Put(address("test.huge"), half)), tooLarge::complete);
        writer.publish(Transaction.of(new Put(B, Value.of(1))), next::complete);

        assertThat(tooLarge).isCompletedWithValue(new Rejected(TOO_LARGE));
        assertThat(next).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(A, B))
                .isEqualTo(Map.of(A, ABSENT, B, present(1)));
    }

    /** A store whose hints are dropped once the test turns them off. */
    private record HintsOffStore(RepositoryStore store, AtomicBoolean hintsOff) implements RepositoryStore {

        @Override
        public void watch(Events events) {
            store.watch(new Events() {
                @Override
                public void recorded(String pdpId) {
                    if (!hintsOff.get()) {
                        events.recorded(pdpId);
                    }
                }

                @Override
                public void mayHaveMissed() {
                    if (!hintsOff.get()) {
                        events.mayHaveMissed();
                    }
                }
            });
        }

        @Override
        public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
            return store.commit(transactionId, pdpId, operations);
        }

        @Override
        public void endDue(String pdpId) {
            store.endDue(pdpId);
        }

        @Override
        public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
            return store.transactionsAfter(pdpId, sequenceNumber, through);
        }

        @Override
        public boolean fits(List<AttributeOperation> operations) {
            return store.fits(operations);
        }

        @Override
        public StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
            return store.read(pdpId, addresses);
        }

        @Override
        public SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset,
                int limit) {
            return store.list(pdpId, filter, offset, limit);
        }

        @Override
        public long count(String pdpId, AttributeFilter filter) {
            return store.count(pdpId, filter);
        }

        @Override
        public void close() {
            store.close();
        }
    }

    /** Creates the clients of one store and can cut them off the database. */
    private static final class SwitchableClients {

        private final AtomicBoolean     reachable = new AtomicBoolean(true);
        private final List<MongoClient> created   = new CopyOnWriteArrayList<>();

        MongoClient create() {
            if (!reachable.get()) {
                throw new MongoTimeoutException("The test cut the application off the database.");
            }
            val client = MongoClients
                    .create(MongoClientSettings.builder()
                            .applyConnectionString(new ConnectionString(MONGO.getConnectionString()))
                            .applyToClusterSettings(cluster -> cluster
                                    .serverSelectionTimeout(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS))
                            .build());
            created.add(client);
            return client;
        }

        void setReachable(boolean reachable) {
            this.reachable.set(reachable);
            if (!reachable) {
                created.forEach(MongoClient::close);
            }
        }
    }
}
