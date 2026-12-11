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

import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryInterfaceContractTests;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.ContractRecorder;
import io.sapl.attributes.repository.ContractRecorder.Answer;
import io.sapl.attributes.repository.ContractRecorder.Change;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

/**
 * The guarantees of an attribute repository on a database, for every
 * database: those of the interface, and those of applications that share one
 * database. A subclass provides the database and the means to disturb it.
 */
public abstract class AttributeRepositoryContractTests
        extends AttributeRepositoryInterfaceContractTests<PersistentAttributeRepository> {

    /** More transactions than a few pages of the database hold. */
    protected static final int QUIET_TRANSACTIONS = 12;

    private static final Duration NEVER       = Duration.ofHours(1);
    private static final Duration FIRST_RETRY = Duration.ofMillis(50);
    private static final Duration MAX_RETRY   = Duration.ofMillis(200);
    private static final int      MANY        = 300;

    private final Map<PersistentAttributeRepository, RepositoryStore> stores = new IdentityHashMap<>();

    /**
     * @return the store of a new application on the shared database
     */
    protected abstract RepositoryStore newStore();

    /**
     * Commits a transaction as a writer outside the repositories does, but
     * without telling anybody, so that only reading finds it.
     *
     * @param pdpId the PDP id
     * @param operations the operations
     */
    protected abstract void commitWithoutHint(String pdpId, AttributeOperation... operations);

    /**
     * Removes every record of transactions of the PDP id from the database,
     * as trimming old records does.
     *
     * @param pdpId the PDP id
     */
    protected abstract void loseRecords(String pdpId);

    /**
     * Cuts a store off the database or lets it reach the database again.
     *
     * @param store the store
     * @param reachable whether it can reach the database
     */
    protected abstract void setReachable(RepositoryStore store, boolean reachable);

    @Override
    protected PersistentAttributeRepository repositoryOfNewApplication(RepositoryListener listener, int capacity,
            int maxValueBytes) {
        return repository(listener, capacity, NEVER, PersistentAttributeRepository.DEFAULT_TRANSACTION_TIMEOUT,
                maxValueBytes);
    }

    protected Application<PersistentAttributeRepository> application(ContractRecorder recorder, int capacity,
            Duration pollInterval) {
        return application(recorder, capacity, pollInterval, PersistentAttributeRepository.DEFAULT_TRANSACTION_TIMEOUT);
    }

    protected Application<PersistentAttributeRepository> application(ContractRecorder recorder, int capacity,
            Duration pollInterval, Duration transactionTimeout) {
        return applicationOn(repository(recorder, capacity, pollInterval, transactionTimeout,
                AttributeRepository.DEFAULT_MAX_VALUE_BYTES), recorder);
    }

    private PersistentAttributeRepository repository(RepositoryListener listener, int capacity, Duration pollInterval,
            Duration transactionTimeout, int maxValueBytes) {
        val store      = newStore();
        val repository = new PersistentAttributeRepository(store, capacity, pollInterval, FIRST_RETRY, MAX_RETRY,
                transactionTimeout, maxValueBytes);
        repository.registerListener(listener);
        stores.put(repository, store);
        return repository;
    }

    /**
     * @param application an application of the test
     * @return the store its repository works on
     */
    protected RepositoryStore storeOf(Application<PersistentAttributeRepository> application) {
        return stores.get(application.repository());
    }

    @Test
    @DisplayName("A transaction over a subscribed and a newly subscribed address is reported before the answer")
    void whenSubscriptionMeetsTransactionOverOldAndNewAddressThenChangeComesBeforeAnswer() {
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A);
        commitWithoutHint(PDP_ID, put(A, ONE), put(B, ONE));
        reader.subscribe(B);
        assertThat(reader.recorder().told()).containsExactly(new Answer(Map.of(A, ABSENT)),
                new Change(PDP_ID, Map.of(A, ONE)), new Answer(Map.of(B, ONE)));
    }

    @Test
    @DisplayName("Once the database can be reached again, every PDP id is told its own value at the same address")
    void whenDatabaseReachableAgainThenEachPdpIdIsToldItsOwnValue() {
        val application = application(ContractRecorder.recording());
        application.publish(PDP_ID, put(A, ONE));
        application.publish(OTHER_PDP_ID, put(A, TWO));
        application.subscribe(PDP_ID, A);
        application.subscribe(OTHER_PDP_ID, A);
        setReachable(storeOf(application), false);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, put(B, ONE)), result::complete);
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(OTHER_PDP_ID, A).isEmpty()
                && !application.recorder().changesOf(PDP_ID, A).isEmpty());

        setReachable(storeOf(application), true);

        assertThat(result).succeedsWithin(WAIT).isEqualTo(APPLIED);
        await().atMost(WAIT).until(() -> application.recorder().changesOf(OTHER_PDP_ID, A).size() == 2
                && application.recorder().changesOf(PDP_ID, A).size() == 2);
        assertThat(application.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(PDP_ID, A)).satisfiesExactly(
                        first -> assertThat(first).isInstanceOf(Unavailable.class),
                        second -> assertThat(second).isEqualTo(ONE)),
                recorder -> assertThat(recorder.changesOf(OTHER_PDP_ID, A)).satisfiesExactly(
                        first -> assertThat(first).isInstanceOf(Unavailable.class),
                        second -> assertThat(second).isEqualTo(TWO)));
    }

    @Test
    @DisplayName("A value whose time to live passed while no application ran is absent for a new application")
    void whenTimeToLivePassedWhileNoApplicationRanThenNewApplicationReadsAbsent() {
        val writer = application(ContractRecorder.recording());
        writer.publish(putLimited(A, ONE, Duration.ofMillis(300)));
        writer.repository().close();
        await().pollDelay(Duration.ofMillis(600)).atMost(WAIT).until(() -> true);
        assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, ABSENT));
    }

    @Test
    @DisplayName("After lost records a subscriber gets the current values and no state in between")
    void whenRecordsLostThenCurrentValuesReported() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.holdingOn(HELD));
        reader.subscribe(A, HELD);
        writer.publish(put(HELD, ONE));
        reader.recorder().awaitHeld();
        writer.publish(put(A, ONE));
        writer.publish(put(A, TWO));
        loseRecords(PDP_ID);
        reader.recorder().release();
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().changesOf(A)).containsExactly(TWO);
    }

    @Test
    @DisplayName("While the database cannot be reached, subscribed addresses and answers are unavailable, and it recovers")
    void whenDatabaseUnreachableThenUnavailableAndAfterwardsRecovered() {
        val application = application(ContractRecorder.recording());
        application.subscribe(A);
        setReachable(storeOf(application), false);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, put(A, ONE)), result::complete);
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(A).isEmpty());
        assertThat(application.subscribe(B).get(B)).isInstanceOf(Unavailable.class);
        assertThat(result).isNotDone();
        setReachable(storeOf(application), true);
        assertThat(result).succeedsWithin(WAIT).isEqualTo(APPLIED);
        await().atMost(WAIT).until(() -> application.recorder().changesOf(A).size() == 2);
        assertThat(application.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(A)).satisfiesExactly(
                        first -> assertThat(first).isInstanceOf(Unavailable.class),
                        second -> assertThat(second).isEqualTo(ONE)),
                recorder -> assertThat(recorder.changesOf(B)).containsExactly(ABSENT));
    }

    @Test
    @DisplayName("A transaction held while the database cannot be reached is rejected as closed on close")
    void whenClosedWhileUnreachableThenHeldTransactionRejectedAsClosed() {
        val application = application(ContractRecorder.recording());
        setReachable(storeOf(application), false);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, put(A, ONE)), result::complete);
        application.repository().close();
        assertThat(result).succeedsWithin(WAIT).isEqualTo(new Rejected(CLOSED));
    }

    @Test
    @DisplayName("Every transaction before a new subscription reaches the addresses subscribed before, in order")
    void whenManyQuietTransactionsBeforeSubscriptionThenEarlierSubscriberSeesEach() {
        val reader = application(ContractRecorder.recording(), USUAL_CAPACITY, Duration.ofHours(1));
        reader.subscribe(A);
        val expected = new ArrayList<AttributeValue>();
        for (var i = 1; i <= QUIET_TRANSACTIONS; i++) {
            commitWithoutHint(PDP_ID, put(A, present(i)));
            expected.add(present(i));
        }
        reader.subscribe(B);
        assertThat(reader.recorder().changesOf(A)).isEqualTo(expected);
    }

    @Test
    @DisplayName("A published transaction is reported to its subscribed address before it is answered")
    void whenPublishedAfterQuietTransactionsThenReportedBeforeAnswer() {
        val application = application(ContractRecorder.recording(), USUAL_CAPACITY, Duration.ofHours(1));
        application.subscribe(A);
        for (var i = 1; i <= QUIET_TRANSACTIONS; i++) {
            commitWithoutHint(PDP_ID, put(A, present(i)));
        }
        val seenAtAnswer = new CompletableFuture<List<AttributeValue>>();
        application.repository().publish(Transaction.of(PDP_ID, put(A, present(100))),
                ignored -> seenAtAnswer.complete(List.copyOf(application.recorder().changesOf(A))));
        assertThat(seenAtAnswer).succeedsWithin(WAIT).asInstanceOf(InstanceOfAssertFactories.LIST)
                .endsWith(present(100));
    }

    @Test
    @DisplayName("A transaction committed without a hint reaches a subscriber by looking at the interval")
    void whenCommittedWithoutHintThenPollingFindsIt() {
        val reader = application(ContractRecorder.recording(), USUAL_CAPACITY, Duration.ofMillis(100));
        reader.subscribe(A);
        commitWithoutHint(PDP_ID, put(A, ONE));
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().changesOf(A)).containsExactly(ONE);
    }

    @Test
    @DisplayName("A subscriber that was busy for longer than one answer of the database holds still sees every transaction")
    void whenManyTransactionsWhileBusyThenAllSeenInOrder() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.holdingOn(HELD));
        reader.subscribe(A, HELD);
        writer.publish(put(HELD, ONE));
        reader.recorder().awaitHeld();
        val expected = new ArrayList<Present>();
        for (var i = 0; i < MANY; i++) {
            expected.add(present(i));
            writer.publish(put(A, present(i)));
        }
        reader.recorder().release();
        await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).size() >= MANY);
        assertThat(reader.recorder().changesOf(A)).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("A read that cannot reach the database is unavailable and makes subscribed addresses unavailable, and afterwards reads work again")
    void whenDatabaseUnreachableThenReadsUnavailableAndAfterwardsRecovered() {
        val application = application(ContractRecorder.recording());
        application.publish(put(A, ONE));
        application.subscribe(B);
        val reader = application.repository();
        setReachable(storeOf(application), false);
        assertThat(reader.get(PDP_ID, A)).isInstanceOf(Unavailable.class);
        assertThat(application.recorder().changesOf(B)).singleElement().isInstanceOf(Unavailable.class);
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.list(PDP_ID, ALL, 0, 1));
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.count(PDP_ID, ALL));
        setReachable(storeOf(application), true);
        await().atMost(WAIT).until(() -> ONE.equals(reader.get(PDP_ID, A)));
        assertThat(reader.count(PDP_ID, ALL)).isOne();
    }

    @Test
    @DisplayName("A list that cannot reach the database keeps the failure of the worker as its cause, so its stack shows where the read failed")
    void whenDatabaseUnreachableThenListingFailureKeepsTheFailureOfTheWorker() {
        val application = application(ContractRecorder.recording());
        val reader      = application.repository();
        setReachable(storeOf(application), false);
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.list(PDP_ID, ALL, 0, 1))
                .withMessage(PersistentAttributeRepository.ERROR_DATABASE_UNREACHABLE)
                .withCauseInstanceOf(AttributeRepositoryUnavailableException.class);
    }
}
