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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.valfirst.slf4jtest.LoggingEvent;
import com.github.valfirst.slf4jtest.TestLoggerFactory;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.ContractRecorder;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TIMED_OUT;
import static io.sapl.extensions.attributerepository.FailingNumber.failingValue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Persistent attribute repository on a database in memory")
class FakeDatabaseRepositoryTests extends AttributeRepositoryContractTests {

    private static final Duration NO_POLLING    = Duration.ofHours(1);
    private static final Duration SHORT_TIMEOUT = Duration.ofMillis(300);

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

    @Override
    protected void removeWhatTheTestLeft() {
        // The database lives in the memory of this test alone and opens no clients.
    }

    @Test
    @DisplayName("A repository whose refusal of a waiting subscription fails on the worker still stops, so that a read after it is answered")
    void whenRefusingAWaitingJobFailsOnWorkerThenReadAfterItIsStillAnswered() {
        val application = application(ContractRecorder.holdingOn(HELD));
        val repository  = application.repository();
        // One element, so that handing it over hashes nothing before the worker does.
        val failingToHash = Set.of(new AttributeAddress(failingValue(), "test.failing", List.of()));
        application.subscribe(HELD);
        repository.publish(Transaction.of(PDP_ID, new Put(HELD, Value.of(1))));
        application.recorder().awaitHeld();
        repository.close();
        repository.subscribe(PDP_ID, failingToHash, answer -> {});
        application.recorder().release();

        val read = CompletableFuture.supplyAsync(() -> repository.get(PDP_ID, A), Thread::startVirtualThread);

        assertThat(read).succeedsWithin(WAIT).isInstanceOf(Unavailable.class);
    }

    @Test
    @DisplayName("A transaction whose commit answer was lost takes effect once")
    void whenCommitAnswerLostThenTransactionTakesEffectOnce() throws InterruptedException {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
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
        val application = application(ContractRecorder.recording());
        val closed      = ((FakeDatabase.Store) storeOf(application)).closed;
        application.repository().close();
        await().atMost(WAIT).until(closed::get);
    }

    @Test
    @DisplayName("After one lost record in the middle a subscriber gets the current values")
    void whenRecordInTheMiddleLostThenCurrentValuesReported() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.holdingOn(HELD));
        reader.subscribe(A, HELD);
        writer.publish(new Put(HELD, Value.of(1)));
        reader.recorder().awaitHeld();
        val lost = database.commitOutside(PDP_ID, new Put(A, Value.of(1)));
        writer.publish(new Put(A, Value.of(2)));
        writer.publish(new Put(A, Value.of(3)));
        database.loseRecord(PDP_ID, lost);
        reader.recorder().release();
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().changesOf(A)).containsExactly(present(3));
    }

    @Test
    @DisplayName("Records lost after every read do not make a subscription unavailable, and subscribers before see the current values")
    void whenRecordsLostAfterEveryReadThenSubscriptionStillAnswered() {
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A);
        database.commitQuietly(PDP_ID, new Put(A, Value.of(1)));
        val written = new AtomicInteger();
        ((FakeDatabase.Store) storeOf(reader)).afterRead.set(() -> {
            database.commitQuietly(PDP_ID, new Put(HELD, Value.of(written.incrementAndGet())));
            database.loseRecords(PDP_ID);
        });
        assertThat(reader.subscribe(B)).isEqualTo(Map.of(B, ABSENT));
        assertThat(reader.recorder().changesOf(A)).containsExactly(present(1));
    }

    @Test
    @DisplayName("A callback that clears the interrupt flag of the caller does not change it for the caller")
    void whenRejectedOnCallerThenInterruptFlagOfCallerKept() {
        val application = application(ContractRecorder.recording());
        application.repository().close();
        Thread.currentThread().interrupt();
        try {
            application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))),
                    result -> Thread.interrupted());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @MethodSource("invalidTimings")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A repository refuses timings that would make it spin")
    void whenTimingInvalidThenRefused(String description, Duration poll, Duration firstRetry, Duration maxRetry) {
        val store = database.store();
        assertThatThrownBy(() -> new PersistentAttributeRepository(store, 1, poll, firstRetry, maxRetry))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ValueSource(ints = { 0, -1 })
    @ParameterizedTest(name = "{0} bytes")
    @DisplayName("A repository refuses a largest value of less than one byte")
    void whenMaxValueBytesNotPositiveThenRefused(int maxValueBytes) {
        val store  = database.store();
        val second = Duration.ofSeconds(1);
        assertThatThrownBy(
                () -> new PersistentAttributeRepository(store, 1, second, second, second, second, maxValueBytes))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(PersistentAttributeRepository.ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(maxValueBytes));
    }

    static Stream<Arguments> invalidTimings() {
        val second = Duration.ofSeconds(1);
        return Stream.of(arguments("zero poll interval", Duration.ZERO, second, second),
                arguments("negative first retry delay", second, Duration.ofMillis(-1), second),
                arguments("zero longest retry delay", second, Duration.ZERO, Duration.ZERO),
                arguments("first retry delay longer than the longest", second, second.multipliedBy(2), second));
    }

    @Test
    @DisplayName("A transaction takes its place until it is answered, also while it is committed again")
    void whenHeldTransactionRetriedThenItKeepsItsPlaceUntilAnswered() throws InterruptedException {
        val application = application(ContractRecorder.recording(), 1);
        val store       = (FakeDatabase.Store) storeOf(application);
        val gate        = new CountDownLatch(1);
        application.subscribe(B);
        store.unreachable.set(true);
        val first = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), first::complete);
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(B).isEmpty());
        store.commitGate.set(gate);
        store.unreachable.set(false);
        assertThat(store.commitEntered.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
        val second = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(B, Value.of(2))), second::complete);
        assertThat(second).isCompletedWithValue(new Rejected(QUEUE_FULL));
        gate.countDown();
        assertThat(first).succeedsWithin(WAIT).isEqualTo(APPLIED);
        val third = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(B, Value.of(3))), third::complete);
        assertThat(third).succeedsWithin(WAIT).isEqualTo(APPLIED);
    }

    @Test
    @DisplayName("A held transaction whose retry fails with an error is answered once a later retry succeeds")
    void whenRetryFailsWithErrorThenTransactionStillAnswered() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        application.subscribe(B);
        store.unreachable.set(true);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), result::complete);
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(B).isEmpty());
        store.commitError.set(new AssertionError("The test failed the commit with an error."));
        store.unreachable.set(false);
        assertThat(result).succeedsWithin(WAIT).isEqualTo(APPLIED);
    }

    @Test
    @DisplayName("A transaction whose first commit fails with an error is held, and a later one is not mistaken for it")
    void whenFirstCommitFailsWithErrorThenEachTransactionAnsweredForItself() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        store.commitError.set(new AssertionError("The test failed the commit with an error."));
        val first  = new CompletableFuture<PublishResult>();
        val second = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), first::complete);
        application.repository().publish(Transaction.of(PDP_ID, new Put(B, Value.of(2))), second::complete);
        assertThat(first).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(second).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(A, B))
                .isEqualTo(Map.of(A, present(1), B, present(2)));
    }

    @Test
    @DisplayName("The log names the reason a store gives for its failure")
    void whenStoreTellsWhyItFailedThenLogNamesTheReason() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        TestLoggerFactory.clearAll();
        store.unreachable.set(true);
        application.subscribe(A);
        await().atMost(WAIT).untilAsserted(() -> assertThat(logged())
                .anySatisfy(text -> assertThat(text).contains(FakeDatabase.ERROR_UNREACHABLE)));
    }

    @Test
    @DisplayName("The log names only the type of a failure the store did not word, since its message may quote attribute values")
    void whenFailureIsNotWordedByStoreThenLogNamesOnlyItsType() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        val quoting     = new AssertionError("A message that quotes an attribute value.");
        TestLoggerFactory.clearAll();
        store.commitError.set(quoting);
        assertThat(application.publish(new Put(A, Value.of(1)))).isEqualTo(APPLIED);
        assertThat(logged()).anySatisfy(text -> assertThat(text).contains(AssertionError.class.getName()))
                .noneSatisfy(text -> assertThat(text).contains(quoting.getMessage()));
    }

    private static List<String> logged() {
        return TestLoggerFactory.getAllLoggingEvents().stream().map(LoggingEvent::getFormattedMessage).toList();
    }

    @Test
    @DisplayName("A transaction the database refuses is rejected at once and the database stays available")
    void whenDatabaseRefusesTransactionThenRejectedAndStillAvailable() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        application.subscribe(B);
        store.refuseNext.set(true);

        assertThat(application.publish(new Put(A, Value.of(1)))).isEqualTo(new Rejected(REFUSED));
        assertThat(application.publish(new Put(B, Value.of(2)))).isEqualTo(APPLIED);
        assertThat(application.recorder().changesOf(B)).containsExactly(present(2));
    }

    @Test
    @DisplayName("A held transaction the database refuses after an outage is rejected and the ones after it take effect")
    void whenHeldTransactionRefusedAfterOutageThenRejectedAndLaterOnesApplied() {
        val application = application(ContractRecorder.recording());
        val store       = (FakeDatabase.Store) storeOf(application);
        application.subscribe(B);
        store.unreachable.set(true);
        val first  = new CompletableFuture<PublishResult>();
        val second = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), first::complete);
        application.repository().publish(Transaction.of(PDP_ID, new Put(B, Value.of(2))), second::complete);
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(B).isEmpty());
        store.refuseNext.set(true);
        store.unreachable.set(false);

        assertThat(first).succeedsWithin(WAIT).isEqualTo(new Rejected(REFUSED));
        assertThat(second).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(A, B))
                .isEqualTo(Map.of(A, ABSENT, B, present(2)));
    }

    @Test
    @DisplayName("A transaction that waits for an unreachable database longer than its timeout is rejected and never takes effect")
    void whenOutageOutlastsTimeoutThenTimedOutAndNeverApplied() {
        val application = application(ContractRecorder.recording(), USUAL_CAPACITY, NO_POLLING, SHORT_TIMEOUT);
        val store       = (FakeDatabase.Store) storeOf(application);
        application.subscribe(B);
        store.unreachable.set(true);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), result::complete);

        assertThat(result).succeedsWithin(WAIT).isEqualTo(new Rejected(TIMED_OUT));
        store.unreachable.set(false);
        assertThat(application.publish(new Put(B, Value.of(2)))).isEqualTo(APPLIED);
        assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, ABSENT));
    }

    @Test
    @DisplayName("A transaction whose commit answer was lost is not committed again once its timeout has passed")
    void whenCommitAnswerLostAndTimeoutPassedThenNotCommittedAgain() {
        val application = application(ContractRecorder.recording(), USUAL_CAPACITY, NO_POLLING, SHORT_TIMEOUT);
        val store       = (FakeDatabase.Store) storeOf(application);
        application.subscribe(B);
        store.loseNextAnswer.set(true);
        val result = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, new Put(A, Value.of(1))), result::complete);

        assertThat(result).succeedsWithin(WAIT).isEqualTo(new Rejected(TIMED_OUT));
        store.unreachable.set(false);
        assertThat(application.publish(new Put(B, Value.of(2)))).isEqualTo(APPLIED);
        assertThat(store.commitsReceived).hasValue(2);
    }

    @Test
    @DisplayName("A value whose time to live has passed is answered absent although the database has not ended it yet")
    void whenValueDueButNotEndedThenAnsweredAbsent() {
        val writer = application(ContractRecorder.recording());
        writer.publish(new Put(A, Value.of(1), new TimeToLive.Limited(Duration.ofMillis(1))));
        val reader = application(ContractRecorder.recording());
        ((FakeDatabase.Store) storeOf(reader)).endingDelayed.set(true);
        await().pollDelay(Duration.ofMillis(20)).atMost(WAIT).until(() -> true);
        assertThat(reader.subscribe(A)).isEqualTo(Map.of(A, ABSENT));
    }

    @Test
    @DisplayName("A PDP id whose transactions never stop coming does not keep close waiting")
    void whenWritesNeverStopThenCloseStillHappens() {
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A);
        val writing = new AtomicBoolean(true);
        val writer  = Thread.ofVirtual().start(() -> {
                        for (var i = 0; writing.get(); i++) {
                            database.commitOutside(PDP_ID, new Put(A, Value.of(i)));
                        }
                    });
        try {
            await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).size() > 100);
            val closed = ((FakeDatabase.Store) storeOf(reader)).closed;
            reader.repository().close();
            await().atMost(WAIT).until(closed::get);
        } finally {
            writing.set(false);
            writer.interrupt();
        }
    }

    @Test
    @DisplayName("A page with a negative offset names the offset and the limit it was asked with")
    void whenPageInvalidThenTheRefusalNamesOffsetAndLimit() {
        val reader = application(ContractRecorder.recording()).repository();
        assertThatIllegalArgumentException().isThrownBy(() -> reader.list(PDP_ID, ALL, -1, 1))
                .withMessage(PersistentAttributeRepository.ERROR_INVALID_PAGE.formatted(-1, 1));
    }

    @Test
    @DisplayName("A list after close says that the repository is closed")
    void whenListedAfterCloseThenTheFailureSaysClosed() {
        val reader = application(ContractRecorder.recording()).repository();
        reader.close();
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.list(PDP_ID, ALL, 0, 1))
                .withMessage(PersistentAttributeRepository.ERROR_CLOSED);
    }
}
