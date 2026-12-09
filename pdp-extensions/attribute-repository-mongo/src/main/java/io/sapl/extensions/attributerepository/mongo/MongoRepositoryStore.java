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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.bson.BSONException;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.jspecify.annotations.Nullable;

import com.mongodb.MongoException;
import com.mongodb.MongoServerException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.stream.EngineThreads;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeFilter.EntityCondition;
import io.sapl.attributes.repository.AttributeFilter.NameCondition;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.extensions.attributerepository.AttributeEncoding;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.RecordEncoding;
import io.sapl.extensions.attributerepository.RepositoryStore;
import io.sapl.extensions.attributerepository.Retention;
import io.sapl.extensions.attributerepository.TransactionRefusedException;
import io.sapl.util.RateLimitedLogger;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The MongoDB database behind a persistent attribute repository. It needs a
 * replica set, for transactions and change streams.
 * <p>
 * The collection {@code <prefix>_values} holds the attribute values, one
 * document per address and PDP id with the id {@code {pdpId, key}}. The key is
 * the canonical text of the address, so that equal addresses in another
 * notation meet. Values are text as {@code AttributeEncoding} writes it.
 * Beside it, a document holds the parts of its address, so that a reader can
 * select values by them: {@code name}, {@code entity} as the canonical text of
 * the entity, missing for an environment attribute, and {@code arguments} as
 * the canonical texts of the arguments. Equal values have equal texts.
 * {@code <prefix>_transactions} holds the record of every transaction with the
 * id {@code {pdpId, sequenceNumber}}, as {@code RecordEncoding} lists it.
 * {@code <prefix>_sequence_numbers} holds the last sequence number per PDP id
 * and {@code <prefix>_receipts} the sequence number of every committed
 * transaction id, kept longer than the records.
 * <p>
 * Every writer changes values in one MongoDB transaction that first raises the
 * sequence number of the PDP id and takes the time of the database from it.
 * Two transactions of one PDP id conflict on this document, so one waits for
 * the other and the sequence numbers become visible in their order. A value
 * with a limited time to live ends by such a transaction too, not by a TTL
 * index, so that every end is recorded. Reads run in a transaction with the
 * read concern snapshot. A change stream on the records gives the hints.
 *
 * @since 5.0.0
 */
@Slf4j
public final class MongoRepositoryStore implements RepositoryStore {

    static final String ERROR_COUNTER_UNREADABLE  = "The counter of the sequence numbers in MongoDB cannot be read.";
    static final String ERROR_DATABASE_FAILED     = "The MongoDB database of the attribute repository failed with error code %d.";
    static final String ERROR_TRANSACTION_REFUSED = "The MongoDB database refuses the transaction with error code %d.";
    static final String ERROR_TRIM_FAILED         = "The attribute repository failed to delete old records in MongoDB with error code {} and tries again later.";
    static final String ERROR_WATCHING_FAILED     = "The attribute repository lost the change stream of MongoDB with error code {} and watches again in {} ms.";

    /**
     * Error codes with which MongoDB refuses the data of a write, so that
     * running it again never succeeds: BadValue, DocumentValidationFailure and
     * BSONObjectTooLarge.
     */
    private static final Set<Integer> REFUSED_DATA = Set.of(2, 121, 10334);

    /** How long the database keeps the record of a transaction by default. */
    public static final Duration DEFAULT_RETENTION = Duration.ofHours(1);

    /**
     * How long the database keeps the receipt of a transaction id by default.
     * A held transaction committed again later can take effect twice.
     */
    public static final Duration DEFAULT_RECEIPT_RETENTION = Duration.ofDays(7);

    private static final Duration TRIM_INTERVAL          = Duration.ofMinutes(1);
    private static final Duration FIRST_RETRY            = Duration.ofMillis(200);
    private static final Duration MAX_RETRY              = Duration.ofSeconds(10);
    private static final Duration LOG_INTERVAL           = Duration.ofMinutes(1);
    private static final long     AWAIT_MS               = 500;
    private static final String   ID                     = "_id";
    private static final String   PDP_ID                 = "pdpId";
    private static final String   KEY                    = "key";
    private static final String   ID_PDP_ID              = "_id.pdpId";
    private static final String   ID_KEY                 = "_id.key";
    private static final String   ID_SEQUENCE            = "_id.sequenceNumber";
    private static final String   VALUE                  = "value";
    private static final String   NAME                   = "name";
    private static final String   ENTITY                 = "entity";
    private static final String   ARGUMENTS              = "arguments";
    private static final String   EXPIRES_AT             = "expiresAt";
    private static final String   SEQUENCE_NUMBER        = "sequenceNumber";
    private static final String   RECORDED_AT            = "recordedAt";
    private static final String   CHANGES                = "changes";
    private static final String   NOW                    = "now";
    private static final String   CLOCK                  = "clock";
    private static final String   COMMITTED_AT           = "committedAt";
    private static final String   DATABASE_NOW           = "$$NOW";
    private static final int      PAGE_SIZE              = 256;
    private static final int      MOST_ENDED             = 1000;
    private static final int      MOST_ENDED_BATCHES     = 10;
    private static final long     MOST_BATCH_BYTES       = 8L * 1024 * 1024;
    private static final long     MOST_DOCUMENT_BYTES    = 16L * 1024 * 1024;
    /** Room in a document for its member names, ids, numbers and dates beside its texts. */
    private static final long     DOCUMENT_MEMBERS_BYTES = 4L * 1024;
    private static final long     ID_OVERHEAD_BYTES      = 64;
    /** The most bytes of the text of a value, which the document of its address holds. */
    static final int              MOST_VALUE_BYTES       = Math
            .toIntExact(MOST_DOCUMENT_BYTES - DOCUMENT_MEMBERS_BYTES);
    /**
     * How long a transaction is tried again after a conflict the database
     * answered. A database that does not answer fails the transaction at once.
     */
    private static final Duration CONFLICT_RETRY_TIME    = Duration.ofSeconds(5);

    private static final TransactionOptions WRITING = TransactionOptions.builder()
            .readPreference(ReadPreference.primary()).readConcern(ReadConcern.SNAPSHOT)
            .writeConcern(WriteConcern.MAJORITY).build();

    private final Supplier<MongoClient> clients;
    private final String                databaseName;
    private final MongoCollectionNames  collectionNames;
    private final long                  retentionMillis;
    private final long                  receiptRetentionMillis;
    private final RateLimitedLogger     watchingFailureLog = new RateLimitedLogger(log, LOG_INTERVAL);
    private final RateLimitedLogger     trimFailureLog     = new RateLimitedLogger(log, LOG_INTERVAL);

    /** Used by the worker of the repository only. */
    private @Nullable MongoClient client;
    private boolean               indexesCreated;
    private long                  nextTrim = System.nanoTime();

    private volatile boolean               closed;
    private volatile @Nullable MongoClient watchingClient;
    private volatile @Nullable Thread      watcher;

    /**
     * A store that keeps receipts for {@link #DEFAULT_RECEIPT_RETENTION}.
     *
     * @param clients creates a client whenever the store connects. The store
     * closes each client it no longer uses
     * @param databaseName the database
     * @param prefix the prefix of every collection name
     * @param retention how long the database keeps the record of a
     * transaction
     * @throws InvalidSettingsException if the prefix is not a valid name or the
     * retention is not longer than zero or longer than ten years
     */
    public MongoRepositoryStore(@NonNull Supplier<MongoClient> clients,
            @NonNull String databaseName,
            @NonNull String prefix,
            @NonNull Duration retention) {
        this(clients, databaseName, prefix, retention, DEFAULT_RECEIPT_RETENTION);
    }

    /**
     * @param clients creates a client whenever the store connects. The store
     * closes each client it no longer uses
     * @param databaseName the database
     * @param prefix the prefix of every collection name
     * @param retention how long the database keeps the record of a
     * transaction. An application that cannot read for longer misses records
     * and reports the current values instead
     * @param receiptRetention how long the database keeps the receipt of a
     * transaction id. A transaction held longer can take effect twice
     * @throws InvalidSettingsException if the prefix is not a valid name or a
     * retention is not longer than zero or longer than ten years
     */
    public MongoRepositoryStore(@NonNull Supplier<MongoClient> clients,
            @NonNull String databaseName,
            @NonNull String prefix,
            @NonNull Duration retention,
            @NonNull Duration receiptRetention) {
        this.collectionNames        = MongoCollectionNames.forPrefix(prefix);
        this.clients                = clients;
        this.databaseName           = databaseName;
        this.retentionMillis        = Retention.millis(retention);
        this.receiptRetentionMillis = Retention.millis(receiptRetention);
    }

    @Override
    public void watch(Events events) {
        watcher = EngineThreads.virtual().name("attribute-repository-mongo-watcher")
                .inheritInheritableThreadLocals(false).start(() -> watchRecords(events));
    }

    @Override
    public long commit(UUID transactionId, String pdpId, List<AttributeOperation> operations) {
        val sequenceNumber = inTransaction(WRITING, (session, database) -> {
            val known = receipts(database).find(session, Filters.eq(ID, transactionId.toString())).first();
            if (known != null) {
                return known.getLong(SEQUENCE_NUMBER);
            }
            val next    = nextSequenceNumber(session, database, pdpId);
            val values  = values(database);
            val changes = new ArrayList<ObjectValue>();
            for (val operation : operations) {
                changes.add(apply(session, values, pdpId, operation, next));
            }
            writeRecord(session, database, pdpId, next, changes);
            receipts(database).insertOne(session, new Document(ID, transactionId.toString())
                    .append(SEQUENCE_NUMBER, next.sequenceNumber()).append(COMMITTED_AT, new Date(next.nowMillis())));
            return next.sequenceNumber();
        });
        trimIfDue();
        return sequenceNumber;
    }

    /** Writes one operation of a transaction and returns its change for the record. */
    private static ObjectValue apply(ClientSession session, MongoCollection<Document> values, String pdpId,
            AttributeOperation operation, Next next) {
        val address = operation.address();
        val id      = valueId(pdpId, address);
        val key     = id.getString(KEY);
        return switch (operation) {
        case Put(var ignored, var value, var timeToLive) -> {
            val expiresAt = timeToLive instanceof Limited(var duration) ? next.nowMillis() + millisRoundedUp(duration)
                    : null;
            values.replaceOne(session, Filters.eq(ID, id),
                    withParts(new Document(ID, id), address).append(VALUE, AttributeEncoding.valueText(value))
                            .append(EXPIRES_AT, expiresAt == null ? null : new Date(expiresAt))
                            .append(SEQUENCE_NUMBER, next.sequenceNumber()),
                    new ReplaceOptions().upsert(true));
            yield RecordEncoding.change(key, value,
                    expiresAt == null ? null : TimeUnit.MILLISECONDS.toMicros(expiresAt));
        }
        case Remove ignored                              -> {
            values.deleteOne(session, Filters.eq(ID, id));
            yield RecordEncoding.change(key, null, null);
        }
        };
    }

    /**
     * A transaction fits if its record and every document of a value it puts
     * stay below the size limit of a document. The document of a value holds
     * the text of its address twice, as key and as parts, beside its value.
     */
    @Override
    public boolean fits(List<AttributeOperation> operations) {
        val changes = new ArrayList<ObjectValue>();
        for (val operation : operations) {
            val key = AttributeEncoding.addressText(operation.address());
            switch (operation) {
            case Put(var ignored, var value, var timeToLive) -> {
                if (2 * bytesOf(key) + bytesOf(AttributeEncoding.valueText(value))
                        + DOCUMENT_MEMBERS_BYTES > MOST_DOCUMENT_BYTES) {
                    return false;
                }
                changes.add(RecordEncoding.change(key, value, timeToLive instanceof Limited ? Long.MAX_VALUE : null));
            }
            case Remove ignored                              -> changes.add(RecordEncoding.change(key, null, null));
            }
        }
        return bytesOf(RecordEncoding.jsonArray(changes)) + DOCUMENT_MEMBERS_BYTES <= MOST_DOCUMENT_BYTES;
    }

    /**
     * Ends the due values in transactions of at most {@value #MOST_ENDED}
     * values each, so that no record outgrows the size limit of a document.
     * Ends at most {@value #MOST_ENDED_BATCHES} of them per call, so that
     * values that keep becoming due do not keep the repository waiting. The
     * rest are ended at the next call.
     */
    @Override
    public void endDue(String pdpId) {
        var more = true;
        for (var batch = 0; more && batch < MOST_ENDED_BATCHES; batch++) {
            more = inTransaction(WRITING, (session, database) -> endSomeDue(session, database, pdpId));
        }
        trimIfDue();
    }

    /**
     * Ends due values, at most {@value #MOST_ENDED} and as many as fit into
     * {@value #MOST_BATCH_BYTES} bytes of the record and of the filter, half
     * of what a document may hold, in one recorded transaction.
     *
     * @return true if more values may be due
     */
    private boolean endSomeDue(ClientSession session, MongoDatabase database, String pdpId) {
        val values  = values(database);
        val ids     = new ArrayList<Document>();
        val changes = new ArrayList<ObjectValue>();
        var bytes   = 0L;
        var full    = false;
        try (val due = values
                .find(session,
                        Filters.and(Filters.eq(ID_PDP_ID, pdpId), Filters.type(EXPIRES_AT, "date"),
                                Filters.expr(new Document("$lte", List.of("$" + EXPIRES_AT, DATABASE_NOW)))))
                .projection(new Document(ID, 1)).limit(MOST_ENDED).iterator()) {
            while (due.hasNext()) {
                val id     = due.next().get(ID, Document.class);
                val change = RecordEncoding.change(id.getString(KEY), null, null);
                bytes += bytesOf(RecordEncoding.jsonArray(List.of(change))) + bytesOf(id);
                if (!ids.isEmpty() && bytes > MOST_BATCH_BYTES) {
                    full = true;
                    break;
                }
                ids.add(id);
                changes.add(change);
            }
        }
        if (ids.isEmpty()) {
            return false;
        }
        val next = nextSequenceNumber(session, database, pdpId);
        values.deleteMany(session, Filters.in(ID, ids));
        writeRecord(session, database, pdpId, next, changes);
        return full || ids.size() == MOST_ENDED;
    }

    /** How many bytes a text takes in a document. */
    private static long bytesOf(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    /** How many bytes the id of a value takes in a filter, with room for its member names. */
    private static long bytesOf(Document id) {
        return bytesOf(id.getString(PDP_ID)) + bytesOf(id.getString(KEY)) + ID_OVERHEAD_BYTES;
    }

    @Override
    public RecordedTransactions transactionsAfter(String pdpId, long sequenceNumber, long through) {
        return inTransaction(WRITING, (session, database) -> {
            val point = point(session, database, pdpId);
            return page(session, database, pdpId, sequenceNumber,
                    new Point(Math.min(point.sequenceNumber(), through), point.nowMicros()));
        });
    }

    @Override
    public StoreRead read(String pdpId, Set<AttributeAddress> addresses) {
        return inTransaction(WRITING, (session, database) -> {
            val point = point(session, database, pdpId);
            return new StoreRead(point.sequenceNumber(), valuesAt(session, database, pdpId, addresses, point));
        });
    }

    @Override
    public SequencedMap<AttributeAddress, AttributeValue> list(String pdpId, AttributeFilter filter, int offset,
            int limit) {
        val selection = selection(pdpId, filter);
        return inTransaction(WRITING, (session, database) -> {
            val page = new LinkedHashMap<AttributeAddress, AttributeValue>();
            for (val document : values(database).find(session, selection).sort(Sorts.ascending(ID_KEY)).skip(offset)
                    .limit(limit)) {
                val address = AttributeEncoding.addressFromText(document.get(ID, Document.class).getString(KEY));
                if (address != null) {
                    page.put(address, document.get(VALUE) instanceof String text ? AttributeEncoding.valueFromText(text)
                            : AttributeEncoding.MALFORMED);
                }
            }
            return page;
        });
    }

    @Override
    public long count(String pdpId, AttributeFilter filter) {
        val selection = selection(pdpId, filter);
        return inTransaction(WRITING, (session, database) -> values(database).countDocuments(session, selection));
    }

    /** The documents of a PDP id whose address parts meet the filter. */
    private static Bson selection(String pdpId, AttributeFilter filter) {
        val conditions = new ArrayList<Bson>();
        conditions.add(Filters.eq(ID_PDP_ID, pdpId));
        switch (filter.name()) {
        case NameCondition.Any ignored            -> {
            // Every name.
        }
        case NameCondition.Exactly(var name)      -> conditions.add(Filters.eq(NAME, name));
        case NameCondition.InLibrary(var library) -> {
            // The names of a library lie from "library." to before "library/",
            // since '/' follows '.' and a name holds neither.
            conditions.add(Filters.gte(NAME, library + "."));
            conditions.add(Filters.lt(NAME, library + "/"));
        }
        }
        switch (filter.entity()) {
        case EntityCondition.Any ignored         -> {
            // Every entity and none.
        }
        case EntityCondition.Environment ignored -> conditions.add(Filters.exists(ENTITY, false));
        case EntityCondition.EqualTo(var entity) ->
            conditions.add(Filters.eq(ENTITY, AttributeEncoding.partText(entity)));
        }
        filter.arguments().forEach((position, argument) -> conditions
                .add(Filters.eq(ARGUMENTS + "." + position, AttributeEncoding.partText(argument))));
        val argumentCount = filter.argumentCount();
        if (argumentCount != null) {
            conditions.add(Filters.size(ARGUMENTS, argumentCount));
        }
        return Filters.and(conditions);
    }

    /** Adds the parts of the address a reader selects by. */
    private static Document withParts(Document document, AttributeAddress address) {
        document.append(NAME, address.name());
        if (address.entity() != null) {
            document.append(ENTITY, AttributeEncoding.partText(address.entity()));
        }
        return document.append(ARGUMENTS, address.arguments().stream().map(AttributeEncoding::partText).toList());
    }

    @Override
    public void close() {
        closed = true;
        val thread = watcher;
        if (thread != null) {
            thread.interrupt();
        }
        closeQuietly(watchingClient);
        closeQuietly(client);
        client = null;
    }

    private void watchRecords(Events events) {
        var delay = FIRST_RETRY;
        while (!closed) {
            MongoClient watching = null;
            try {
                watching       = clients.get();
                watchingClient = watching;
                watchChanges(events, watching);
            } catch (MongoException | IllegalStateException e) {
                if (closed) {
                    return;
                }
                watchingFailureLog.warn(ERROR_WATCHING_FAILED, errorCode(e), delay.toMillis());
                if (!sleep(delay)) {
                    return;
                }
                delay = delay.multipliedBy(2).compareTo(MAX_RETRY) > 0 ? MAX_RETRY : delay.multipliedBy(2);
                continue;
            } finally {
                closeQuietly(watching);
            }
            delay = FIRST_RETRY;
        }
    }

    /**
     * Passes the PDP id of every inserted record on until the store closes or
     * the stream ends, for example since the collection was dropped.
     */
    private void watchChanges(Events events, MongoClient watching) {
        try (val cursor = records(watching.getDatabase(databaseName))
                .watch(List.of(Aggregates.match(Filters.eq("operationType", "insert"))))
                .maxAwaitTime(AWAIT_MS, TimeUnit.MILLISECONDS).cursor()) {
            events.mayHaveMissed();
            while (!closed) {
                if (cursor.getServerCursor() == null) {
                    sleep(FIRST_RETRY);
                    return;
                }
                val change      = cursor.tryNext();
                val documentKey = change == null ? null : change.getDocumentKey();
                if (documentKey != null) {
                    val id = documentKey.get(ID);
                    if (id != null && id.isDocument() && id.asDocument().isString(PDP_ID)) {
                        events.recorded(id.asDocument().getString(PDP_ID).getValue());
                    } else {
                        events.mayHaveMissed();
                    }
                }
            }
        }
    }

    /**
     * Runs the work in one transaction. A transient conflict the database
     * answered, such as a write conflict with another application, is tried
     * again for a short time. Data the database refuses rejects the work and
     * keeps the client. Any other failure, above all a database that
     * cannot be reached, fails at once, so that the repository reports the
     * outage within seconds and reconnects by itself.
     */
    private <T> T inTransaction(TransactionOptions options, MongoWork<T> work) {
        val retryUntil = System.nanoTime() + CONFLICT_RETRY_TIME.toNanos();
        while (true) {
            try {
                return once(options, work);
            } catch (MongoServerException e) {
                if (REFUSED_DATA.contains(e.getCode())) {
                    throw new TransactionRefusedException(ERROR_TRANSACTION_REFUSED.formatted(e.getCode()));
                }
                if (!e.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)
                        || System.nanoTime() - retryUntil >= 0) {
                    throw failed(e);
                }
            } catch (MongoException | BSONException | IllegalStateException e) {
                throw failed(e);
            }
        }
    }

    /** A transaction that is not committed is aborted when its session closes. */
    private <T> T once(TransactionOptions options, MongoWork<T> work) {
        val database = database();
        try (val session = currentClient().startSession()) {
            session.startTransaction(options);
            val result = work.perform(session, database);
            session.commitTransaction();
            return result;
        }
    }

    /**
     * Gives up the client after a failure, which is reported by its error code
     * only, since the message of the database may quote attribute values.
     */
    private IllegalStateException failed(RuntimeException failure) {
        closeQuietly(client);
        client = null;
        return new IllegalStateException(ERROR_DATABASE_FAILED.formatted(errorCode(failure)));
    }

    private static int errorCode(RuntimeException failure) {
        return failure instanceof MongoException mongo ? mongo.getCode() : -1;
    }

    private MongoClient currentClient() {
        var current = client;
        if (current == null) {
            current        = clients.get();
            client         = current;
            indexesCreated = false;
        }
        return current;
    }

    private MongoDatabase database() {
        val database = currentClient().getDatabase(databaseName);
        if (!indexesCreated) {
            createIndexes(database);
            indexesCreated = true;
        }
        return database;
    }

    private void createIndexes(MongoDatabase database) {
        values(database).createIndex(Indexes.ascending(ID_PDP_ID, EXPIRES_AT),
                new IndexOptions().partialFilterExpression(Filters.type(EXPIRES_AT, "date")));
        values(database).createIndex(Indexes.ascending(ID_PDP_ID, ID_KEY));
        values(database).createIndex(Indexes.ascending(ID_PDP_ID, NAME));
        records(database).createIndex(Indexes.ascending(RECORDED_AT));
        records(database).createIndex(Indexes.ascending(ID_PDP_ID, ID_SEQUENCE));
        receipts(database).createIndex(Indexes.ascending(COMMITTED_AT));
    }

    /**
     * Deletes old records and receipts once a minute. A failure does not fail
     * what was done before. It is logged and tried again a minute later.
     */
    private void trimIfDue() {
        val now = System.nanoTime();
        if (now - nextTrim < 0) {
            return;
        }
        nextTrim = now + TRIM_INTERVAL.toNanos();
        try {
            val database = database();
            records(database).deleteMany(olderThan(RECORDED_AT, retentionMillis));
            receipts(database).deleteMany(olderThan(COMMITTED_AT, receiptRetentionMillis));
        } catch (MongoException | IllegalStateException e) {
            trimFailureLog.warn(ERROR_TRIM_FAILED, errorCode(e));
        }
    }

    private static Bson olderThan(String field, long millis) {
        return Filters.expr(
                new Document("$lt", List.of("$" + field, new Document("$subtract", List.of(DATABASE_NOW, millis)))));
    }

    /** Raises the sequence number of the PDP id and takes the time of the database. */
    private Next nextSequenceNumber(ClientSession session, MongoDatabase database, String pdpId) {
        val update  = List.<Bson>of(new Document("$set",
                new Document(SEQUENCE_NUMBER,
                        new Document("$add", List.of(new Document("$ifNull", List.of("$" + SEQUENCE_NUMBER, 0L)), 1L)))
                        .append(NOW, DATABASE_NOW)));
        val counter = counters(database).findOneAndUpdate(session, Filters.eq(ID, pdpId), update,
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        if (counter == null || !(counter.get(NOW) instanceof Date now)) {
            throw new IllegalStateException(ERROR_COUNTER_UNREADABLE);
        }
        return new Next(counter.getLong(SEQUENCE_NUMBER), now.getTime());
    }

    private void writeRecord(ClientSession session, MongoDatabase database, String pdpId, Next next,
            List<ObjectValue> changes) {
        records(database).insertOne(session,
                new Document(ID, new Document(PDP_ID, pdpId).append(SEQUENCE_NUMBER, next.sequenceNumber()))
                        .append(RECORDED_AT, new Date(next.nowMillis()))
                        .append(CHANGES, RecordEncoding.jsonArray(changes)));
    }

    private Point point(ClientSession session, MongoDatabase database, String pdpId) {
        val counter = counters(database).find(session, Filters.eq(ID, pdpId))
                .projection(new Document(SEQUENCE_NUMBER, 1).append(CLOCK, DATABASE_NOW)).first();
        if (counter == null) {
            return new Point(NO_TRANSACTION, 0);
        }
        return new Point(counter.getLong(SEQUENCE_NUMBER),
                TimeUnit.MILLISECONDS.toMicros(counter.getDate(CLOCK).getTime()));
    }

    /**
     * Reads the records after a sequence number up to the point, at most one
     * page. Missing or unreadable records make the page incomplete.
     */
    private RecordedTransactions page(ClientSession session, MongoDatabase database, String pdpId, long sequenceNumber,
            Point point) {
        if (point.sequenceNumber() == sequenceNumber) {
            return RecordedTransactions.NONE;
        }
        if (point.sequenceNumber() < sequenceNumber) {
            return RecordedTransactions.MISSING;
        }
        val last         = Math.min(point.sequenceNumber(), sequenceNumber + PAGE_SIZE);
        val transactions = new ArrayList<RecordedTransaction>();
        var expected     = sequenceNumber + 1;
        for (val document : records(database).find(session, Filters.and(Filters.eq(ID_PDP_ID, pdpId),
                Filters.gt(ID_SEQUENCE, sequenceNumber), Filters.lte(ID_SEQUENCE, last)))
                .sort(Sorts.ascending(ID_SEQUENCE))) {
            if (!(document.get(ID) instanceof Document id) || !(id.get(SEQUENCE_NUMBER) instanceof Long number)
                    || !(document.get(CHANGES) instanceof String text)) {
                return RecordedTransactions.MISSING;
            }
            val changes = RecordEncoding.decodeChanges(text, point.nowMicros());
            if (number != expected || changes == null) {
                return RecordedTransactions.MISSING;
            }
            transactions.add(new RecordedTransaction(number, changes));
            expected++;
        }
        if (expected != last + 1) {
            return RecordedTransactions.MISSING;
        }
        return new RecordedTransactions(transactions, true, last < point.sequenceNumber());
    }

    /**
     * Reads the values of addresses. An address whose id alone does not fit
     * into a document of {@value #MOST_DOCUMENT_BYTES} bytes can never have
     * been stored, so it is absent without asking the database.
     */
    private Map<AttributeAddress, StoredValue> valuesAt(ClientSession session, MongoDatabase database, String pdpId,
            Set<AttributeAddress> addresses, Point point) {
        val byKey  = new HashMap<String, AttributeAddress>();
        val ids    = new ArrayList<Document>();
        val result = new HashMap<AttributeAddress, StoredValue>();
        addresses.forEach(address -> {
            val id = valueId(pdpId, address);
            result.put(address, StoredValue.ABSENT);
            if (bytesOf(id) < MOST_DOCUMENT_BYTES) {
                byKey.put(id.getString(KEY), address);
                ids.add(id);
            }
        });
        for (val batch : batches(ids)) {
            for (val document : values(database).find(session, Filters.in(ID, batch))) {
                val address = byKey.get(document.get(ID, Document.class).getString(KEY));
                if (address != null) {
                    result.put(address, stored(document, point));
                }
            }
        }
        return result;
    }

    /** The value a document holds, or unavailable if it is not written as this store writes it. */
    private static StoredValue stored(Document document, Point point) {
        val expiresAt = document.get(EXPIRES_AT);
        if (!(document.get(VALUE) instanceof String text) || (expiresAt != null && !(expiresAt instanceof Date))) {
            return new StoredValue(AttributeEncoding.MALFORMED, null);
        }
        return RecordEncoding.stored(AttributeEncoding.valueFromText(text),
                expiresAt instanceof Date date ? TimeUnit.MILLISECONDS.toMicros(date.getTime()) : null,
                point.nowMicros());
    }

    /** Splits ids into batches that each fit into {@value #MOST_BATCH_BYTES} bytes of a filter. */
    private static List<List<Document>> batches(List<Document> ids) {
        val batches = new ArrayList<List<Document>>();
        var batch   = new ArrayList<Document>();
        var bytes   = 0L;
        for (val id : ids) {
            val size = bytesOf(id);
            if (!batch.isEmpty() && bytes + size > MOST_BATCH_BYTES) {
                batches.add(batch);
                batch = new ArrayList<>();
                bytes = 0;
            }
            batch.add(id);
            bytes += size;
        }
        if (!batch.isEmpty()) {
            batches.add(batch);
        }
        return batches;
    }

    private static Document valueId(String pdpId, AttributeAddress address) {
        return new Document(PDP_ID, pdpId).append(KEY, AttributeEncoding.addressText(address));
    }

    /** A positive time to live below one millisecond still lives one millisecond. */
    private static long millisRoundedUp(Duration duration) {
        val millis = duration.toMillis();
        return duration.minusMillis(millis).isZero() ? millis : millis + 1;
    }

    private MongoCollection<Document> values(MongoDatabase database) {
        return database.getCollection(collectionNames.values());
    }

    private MongoCollection<Document> receipts(MongoDatabase database) {
        return database.getCollection(collectionNames.receipts());
    }

    private MongoCollection<Document> records(MongoDatabase database) {
        return database.getCollection(collectionNames.transactions());
    }

    private MongoCollection<Document> counters(MongoDatabase database) {
        return database.getCollection(collectionNames.sequenceNumbers());
    }

    private static boolean sleep(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void closeQuietly(@Nullable MongoClient client) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (RuntimeException ignored) {
            // The client is given up either way.
        }
    }

    /** The next sequence number and the time of the database, in milliseconds. */
    private record Next(long sequenceNumber, long nowMillis) {}

    /** A point of the order of a PDP id: its sequence number and the time of the database. */
    private record Point(long sequenceNumber, long nowMicros) {}

    @FunctionalInterface
    private interface MongoWork<T> {
        T perform(ClientSession session, MongoDatabase database);
    }
}
