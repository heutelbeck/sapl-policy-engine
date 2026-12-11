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

import static io.sapl.api.model.ValueJsonMarshaller.MAX_DEPTH;
import static io.sapl.api.shared.NameValidator.MAX_NAME_LENGTH;
import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static io.sapl.pdp.configuration.source.PdpIdValidator.MAX_PDP_ID_LENGTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeFilter.EntityCondition;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.ContractRecorder.Answer;
import io.sapl.attributes.repository.ContractRecorder.Change;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import lombok.SneakyThrows;
import lombok.val;

/**
 * The guarantees of an attribute repository at its interface, for every
 * repository. Each test plays one or several applications that see the same
 * values. A subclass provides the repositories of the applications.
 *
 * @param <R> the repository
 */
public abstract class AttributeRepositoryInterfaceContractTests<R extends AttributeRepository & AttributeRepositoryReader> {

    /** The longest a test waits. Generous for slow CI. */
    protected static final Duration WAIT = Duration.ofSeconds(30);

    protected static final String PDP_ID       = "alpha";
    protected static final String OTHER_PDP_ID = "beta";

    /** So many levels of nesting that a check recursing through all of them overflows the stack. */
    private static final int DEEPER_THAN_A_STACK = 100_000;

    private static final String TEXT_WITH_NUL = "a\u0000b";

    protected static final AttributeAddress A    = address("test.a");
    protected static final AttributeAddress B    = address("test.b");
    protected static final AttributeAddress HELD = address("test.held");

    protected static final Duration TIME_TO_LIVE          = Duration.ofSeconds(1);
    private static final int        SMALL_CAPACITY        = 2;
    protected static final int      USUAL_CAPACITY        = 64;
    private static final int        SMALL_MAX_VALUE_BYTES = 1024;
    protected static final Present  ONE                   = present(1);
    protected static final Present  TWO                   = present(2);

    private static final List<AttributeAddress> FILTERED = List.of(new AttributeAddress(null, "site.mode", List.of()),
            new AttributeAddress(null, "site.mode", List.of(object("zone", Value.of(1), "floor", Value.of(2)))),
            new AttributeAddress(Value.of("alice"), "user.role", List.of()),
            new AttributeAddress(Value.of("alice"), "user.clearance",
                    List.of(Value.of(new BigDecimal("42.0")), Value.of("eu"))),
            new AttributeAddress(Value.of("bob"), "user.clearance", List.of(Value.of(42), Value.of("us"))),
            new AttributeAddress(Value.NULL, "user.role", List.of()),
            new AttributeAddress(object("id", Value.of(1), "type", Value.of("doc")), "doc.owner", List.of()));

    private final List<R>             applications = new ArrayList<>();
    private final List<AtomicInteger> callbacks    = new CopyOnWriteArrayList<>();

    /**
     * Gives the repository of a further application on the values of the
     * test, with the listener registered. Where the applications share a
     * database, every application has a repository of its own. A repository
     * that keeps its values itself is the repository of every application of
     * a test, with the limits of the first one.
     *
     * @param listener the listener of the application
     * @param capacity the most transactions that wait
     * @param maxValueBytes the most bytes of a value
     * @return the repository
     */
    protected abstract R repositoryOfNewApplication(RepositoryListener listener, int capacity, int maxValueBytes);

    /**
     * Removes everything the test left behind and releases what the test
     * opened, so that the next test starts as the first did. Called once
     * every application is closed.
     */
    protected abstract void removeWhatTheTestLeft();

    /**
     * Closes every application and waits until each has done all it was
     * asked before, so that a second answer to a publication or subscription
     * of the test, also one only closing gives, fails the test. Then removes
     * what the test left, also when the test or this check failed.
     */
    @AfterEach
    void closeApplicationsAndCheckEveryCallbackCalledOnce() {
        try {
            applications.forEach(AttributeRepository::close);
            for (val application : applications) {
                val done = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
                application.subscribe(PDP_ID, Set.of(A), done::complete);
                assertThat(done).succeedsWithin(WAIT);
            }
            assertThat(callbacks).allSatisfy(count -> assertThat(count).hasValue(1));
        } finally {
            removeWhatTheTestLeft();
        }
    }

    protected static AttributeAddress address(String name) {
        return new AttributeAddress(null, name, List.of());
    }

    protected static Present present(long number) {
        return new Present(Value.of(number));
    }

    /**
     * A number inside the given levels of nesting, which are arrays and objects
     * in turn.
     */
    private static Value nested(int levels) {
        Value value = Value.of(1);
        for (var level = 0; level < levels; level++) {
            value = level % 2 == 0 ? Value.ofArray(value) : ObjectValue.builder().put("nested", value).build();
        }
        return value;
    }

    /**
     * An application on the values of the test. Counts the calls of every
     * callback it hands over.
     *
     * @param <R> the repository
     */
    protected record Application<R extends AttributeRepository & AttributeRepositoryReader>(
            R repository,
            ContractRecorder recorder,
            List<AtomicInteger> callbacks) {

        /** Publishes a transaction under {@link #PDP_ID} and waits for its result. */
        public PublishResult publish(AttributeOperation... operations) {
            return publish(PDP_ID, operations);
        }

        /** Publishes a transaction under a PDP id and waits for its result. */
        public PublishResult publish(String pdpId, AttributeOperation... operations) {
            val count = new AtomicInteger();
            callbacks.add(count);
            return publishAndWait(repository, Transaction.of(pdpId, operations), count);
        }

        /** Subscribes addresses under {@link #PDP_ID} and waits for the answer. */
        public Map<AttributeAddress, AttributeValue> subscribe(AttributeAddress... addresses) {
            return subscribe(PDP_ID, addresses);
        }

        /** Subscribes addresses under a PDP id and waits for the answer. */
        public Map<AttributeAddress, AttributeValue> subscribe(String pdpId, AttributeAddress... addresses) {
            val count = new AtomicInteger();
            callbacks.add(count);
            return subscribeAndWait(repository, recorder, count, pdpId, addresses);
        }
    }

    protected Application<R> application(ContractRecorder recorder) {
        return application(recorder, USUAL_CAPACITY);
    }

    protected Application<R> application(ContractRecorder recorder, int capacity) {
        return application(recorder, capacity, AttributeRepository.DEFAULT_MAX_VALUE_BYTES);
    }

    protected Application<R> applicationWithMaxValueBytes(ContractRecorder recorder, int maxValueBytes) {
        return application(recorder, USUAL_CAPACITY, maxValueBytes);
    }

    private Application<R> application(ContractRecorder recorder, int capacity, int maxValueBytes) {
        return applicationOn(repositoryOfNewApplication(recorder, capacity, maxValueBytes), recorder);
    }

    /**
     * Makes a repository an application of the test, which the test closes
     * at its end and whose callbacks it counts.
     *
     * @param repository the repository, with the recorder registered
     * @param recorder the recorder
     * @return the application
     */
    protected Application<R> applicationOn(R repository, ContractRecorder recorder) {
        applications.add(repository);
        return new Application<>(repository, recorder, callbacks);
    }

    @SneakyThrows
    private static PublishResult publishAndWait(AttributeRepository repository, Transaction transaction,
            AtomicInteger calls) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(transaction, outcome -> {
            calls.incrementAndGet();
            result.complete(outcome);
        });
        return result.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Subscribes and waits for the answer, which the recorder also records. */
    @SneakyThrows
    private static Map<AttributeAddress, AttributeValue> subscribeAndWait(AttributeRepository repository,
            ContractRecorder recorder, AtomicInteger calls, String pdpId, AttributeAddress... addresses) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        repository.subscribe(pdpId, Set.of(addresses), values -> {
            calls.incrementAndGet();
            recorder.answer().accept(values);
            answer.complete(values);
        });
        return answer.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    protected static Put put(AttributeAddress address, Present value) {
        return new Put(address, value.value());
    }

    protected static Put putLimited(AttributeAddress address, Present value, Duration timeToLive) {
        return new Put(address, value.value(), new TimeToLive.Limited(timeToLive));
    }

    @Test
    @DisplayName("A value one application publishes is in the answer to a subscription at another")
    void whenPublishedAtOneApplicationThenAnotherAnswersIt() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.recording());
        assertThat(writer.publish(put(A, ONE))).isEqualTo(APPLIED);
        assertThat(reader.subscribe(A, B)).isEqualTo(Map.of(A, ONE, B, ABSENT));
    }

    @Test
    @DisplayName("A value whose text for the database has as many bytes as the limit takes effect, one with a byte more is rejected as too large and changes nothing")
    void whenValueOneByteOverLimitThenRejectedAsTooLargeAndNothingChanged() {
        val application = applicationWithMaxValueBytes(ContractRecorder.recording(), SMALL_MAX_VALUE_BYTES);
        // The same number of characters, but one of two bytes in UTF-8.
        val atLimit   = new Present(Value.of("x".repeat(SMALL_MAX_VALUE_BYTES - 3)));
        val overLimit = new Present(Value.of("\u00e4" + "x".repeat(SMALL_MAX_VALUE_BYTES - 4)));
        assertThat(List.of(bytesOf(atLimit), bytesOf(overLimit))).containsExactly(SMALL_MAX_VALUE_BYTES,
                SMALL_MAX_VALUE_BYTES + 1);

        assertThat(List.of(application.publish(put(A, atLimit)), application.publish(put(B, overLimit))))
                .containsExactly(APPLIED, new ValueTooLarge(SMALL_MAX_VALUE_BYTES));
        assertThat(application.subscribe(A, B)).isEqualTo(Map.of(A, atLimit, B, ABSENT));
    }

    private static int bytesOf(Present value) {
        return AttributeEncoding.valueText(value.value()).getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    @DisplayName("A subscriber sees every transaction of another application, in order, also when it was busy")
    void whenSubscriberWasBusyThenItStillSeesEveryTransactionInOrder() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.holdingOn(HELD));
        reader.subscribe(A, HELD);
        // The results come after the held listener where both applications are one repository.
        writer.repository().publish(Transaction.of(PDP_ID, put(HELD, ONE)));
        reader.recorder().awaitHeld();
        writer.repository().publish(Transaction.of(PDP_ID, put(A, ONE)));
        writer.repository().publish(Transaction.of(PDP_ID, put(A, TWO)));
        writer.repository().publish(Transaction.of(PDP_ID, put(A, ONE)));
        reader.recorder().release();
        await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).size() >= 3);
        assertThat(reader.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(A)).containsExactly(ONE, TWO, ONE),
                recorder -> assertThat(recorder.overlapped()).isFalse());
    }

    @Test
    @DisplayName("A transaction over several subscribed addresses is one change")
    void whenTransactionChangesSeveralSubscribedAddressesThenOneChange() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A, B);
        writer.publish(put(A, ONE), put(B, TWO));
        await().atMost(WAIT).until(() -> !reader.recorder().changesOf(A).isEmpty());
        assertThat(reader.recorder().told()).containsExactly(new Answer(Map.of(A, ABSENT, B, ABSENT)),
                new Change(PDP_ID, Map.of(A, ONE, B, TWO)));
    }

    @Test
    @DisplayName("A later operation on an address in one transaction decides its value")
    void whenAddressChangedTwiceInOneTransactionThenLastOperationDecides() {
        val writer = application(ContractRecorder.recording());
        writer.publish(put(A, ONE), new Remove(A), put(B, ONE), put(B, TWO));
        assertThat(application(ContractRecorder.recording()).subscribe(A, B)).isEqualTo(Map.of(A, ABSENT, B, TWO));
    }

    @Test
    @DisplayName("Putting an equal value again is not reported")
    void whenEqualValuePutAgainThenNotReported() {
        val writer = application(ContractRecorder.recording());
        writer.subscribe(A);
        writer.publish(put(A, ONE));
        writer.publish(put(A, ONE));
        writer.publish(put(A, TWO));
        assertThat(writer.recorder().changesOf(A)).containsExactly(ONE, TWO);
    }

    @Test
    @DisplayName("A value under the longest name and the longest PDP id is stored and answered")
    void whenNameAndPdpIdAreTheLongestThenValueStoredAndAnswered() {
        val writer       = application(ContractRecorder.recording());
        val reader       = application(ContractRecorder.recording());
        val longest      = new AttributeAddress(null, "a." + "b".repeat(MAX_NAME_LENGTH - 2), List.of());
        val longestPdpId = "p".repeat(MAX_PDP_ID_LENGTH);
        assertThat(writer.publish(longestPdpId, put(longest, ONE))).isEqualTo(APPLIED);
        assertThat(reader.subscribe(longestPdpId, longest)).isEqualTo(Map.of(longest, ONE));
    }

    @Test
    @DisplayName("The same address under two PDP ids is two values: each PDP id is told, answered and reads its own, at every application")
    void whenTheSameAddressIsWrittenUnderTwoPdpIdsThenEachIsToldAnsweredAndReadsItsOwnValue() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.recording());
        assertThat(List.of(reader.subscribe(PDP_ID, A), reader.subscribe(OTHER_PDP_ID, A)))
                .containsOnly(Map.of(A, ABSENT));

        assertThat(List.of(writer.publish(PDP_ID, put(A, ONE)), writer.publish(OTHER_PDP_ID, put(A, ONE)),
                writer.publish(OTHER_PDP_ID, put(A, TWO)))).containsOnly(APPLIED);

        await().atMost(WAIT).until(() -> reader.recorder().changesOf(OTHER_PDP_ID, A).contains(TWO));
        val later = application(ContractRecorder.recording());
        assertThat(reader.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(PDP_ID, A)).containsExactly(ONE),
                recorder -> assertThat(recorder.changesOf(OTHER_PDP_ID, A)).containsExactly(ONE, TWO));
        assertThat(List.of(reader.repository().get(PDP_ID, A), reader.repository().get(OTHER_PDP_ID, A),
                later.subscribe(PDP_ID, A).get(A), later.subscribe(OTHER_PDP_ID, A).get(A)))
                .containsExactly(ONE, TWO, ONE, TWO);
    }

    @Test
    @DisplayName("A subscription under one PDP id is told nothing of a value written to the same address under another")
    void whenSubscribedUnderOnePdpIdThenAValueUnderAnotherIsNotTold() {
        val application = application(ContractRecorder.recording());
        application.publish(OTHER_PDP_ID, put(A, ONE));

        assertThat(application.subscribe(PDP_ID, A)).isEqualTo(Map.of(A, ABSENT));
        application.publish(OTHER_PDP_ID, put(A, TWO));
        application.publish(PDP_ID, put(B, ONE));

        assertThat(application.recorder().told()).containsExactly(new Answer(Map.of(A, ABSENT)));
        assertThat(application.repository().get(PDP_ID, A)).isEqualTo(ABSENT);
    }

    @Test
    @DisplayName("A value removed under one PDP id stays under another at the same address, which is told nothing")
    void whenRemovedUnderOnePdpIdThenTheValueOfTheOtherStays() {
        val application = application(ContractRecorder.recording());
        application.subscribe(PDP_ID, A);
        application.subscribe(OTHER_PDP_ID, A);
        application.publish(PDP_ID, put(A, ONE));
        application.publish(OTHER_PDP_ID, put(A, ONE));

        assertThat(application.publish(PDP_ID, new Remove(A))).isEqualTo(APPLIED);

        assertThat(application.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(PDP_ID, A)).containsExactly(ONE, ABSENT),
                recorder -> assertThat(recorder.changesOf(OTHER_PDP_ID, A)).containsExactly(ONE));
        assertThat(List.of(application.repository().get(PDP_ID, A), application.repository().get(OTHER_PDP_ID, A)))
                .containsExactly(ABSENT, ONE);
    }

    @Test
    @DisplayName("An address unsubscribed under one PDP id stays subscribed under another, and only that one is told further changes")
    void whenUnsubscribedUnderOnePdpIdThenOnlyTheOtherIsToldFurtherChanges() {
        val application = application(ContractRecorder.recording());
        application.subscribe(PDP_ID, A);
        application.subscribe(OTHER_PDP_ID, A);

        application.repository().unsubscribe(PDP_ID, Set.of(A));
        application.publish(PDP_ID, put(A, ONE));
        application.publish(OTHER_PDP_ID, put(A, ONE));

        assertThat(application.recorder()).satisfies(recorder -> assertThat(recorder.changesOf(PDP_ID, A)).isEmpty(),
                recorder -> assertThat(recorder.changesOf(OTHER_PDP_ID, A)).containsExactly(ONE));
    }

    @Test
    @DisplayName("The end of a time to live under one PDP id is told to it, while the value without limit at the same address under another stays")
    void whenTimeToLiveEndsUnderOnePdpIdThenTheValueOfTheOtherStays() {
        val application = application(ContractRecorder.recording());
        application.subscribe(PDP_ID, A);
        application.subscribe(OTHER_PDP_ID, A);
        application.publish(PDP_ID, putLimited(A, ONE, TIME_TO_LIVE));
        application.publish(OTHER_PDP_ID, put(A, TWO));

        await().atMost(WAIT).until(() -> application.recorder().changesOf(PDP_ID, A).contains(ABSENT));

        assertThat(application.recorder()).satisfies(
                recorder -> assertThat(recorder.changesOf(PDP_ID, A)).containsExactly(ONE, ABSENT),
                recorder -> assertThat(recorder.changesOf(OTHER_PDP_ID, A)).containsExactly(TWO));
        assertThat(application.repository().get(OTHER_PDP_ID, A)).isEqualTo(TWO);
    }

    @Test
    @DisplayName("Closing tells every PDP id its own subscribed addresses unavailable, also the same address under two PDP ids")
    void whenClosedThenEveryPdpIdIsToldItsOwnAddressesUnavailable() {
        val application = application(ContractRecorder.recording());
        application.subscribe(PDP_ID, A, B);
        application.subscribe(OTHER_PDP_ID, A);

        application.repository().close();

        await().atMost(WAIT).until(() -> application.recorder().told().size() == 4);
        assertThat(application.recorder().told()).filteredOn(Change.class::isInstance).map(Change.class::cast)
                .allSatisfy(change -> assertThat(change.values().values())
                        .allSatisfy(value -> assertThat(value).isInstanceOf(Unavailable.class)))
                .extracting(Change::pdpId, change -> change.values().keySet())
                .containsExactlyInAnyOrder(tuple(PDP_ID, Set.of(A, B)), tuple(OTHER_PDP_ID, Set.of(A)));
    }

    @Test
    @DisplayName("A subscription, an unsubscription and a read under a PDP id the configuration would reject are refused")
    void whenPdpIdInvalidThenSubscriptionUnsubscriptionAndReadRefused() {
        val repository = application(ContractRecorder.recording()).repository();
        val addresses  = Set.of(A);
        assertThat(Arrays.asList(catchThrowable(() -> repository.subscribe("a:b", addresses, answer -> {})),
                catchThrowable(() -> repository.unsubscribe("a:b", addresses)),
                catchThrowable(() -> repository.get("a:b", A)))).isNotEmpty()
                .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
    }

    @Test
    @DisplayName("Addresses with equal entity and arguments in another notation are the same address")
    void whenEntityAndArgumentsEqualInOtherNotationThenSameAddress() {
        val written = new AttributeAddress(Value.ofJson("""
                {"a": 1, "b": [1.0, "x"]}"""), "test.structured", List.of(Value.ofJson("1.50")));
        val read    = new AttributeAddress(Value.ofJson("""
                {"b": [1, "x"], "a": 1.00}"""), "test.structured", List.of(Value.ofJson("1.5")));
        val writer  = application(ContractRecorder.recording());
        writer.publish(put(written, ONE));
        assertThat(application(ContractRecorder.recording()).subscribe(read)).isEqualTo(Map.of(read, ONE));
    }

    @Test
    @DisplayName("An environment attribute, a null entity, SAPL null and UNDEFINED stay distinct")
    void whenEnvironmentAttributeAndNullEntityThenDistinctAndValuesKept() {
        val environment = new AttributeAddress(null, "test.distinct", List.of());
        val nullEntity  = new AttributeAddress(Value.NULL, "test.distinct", List.of());
        val writer      = application(ContractRecorder.recording());
        writer.publish(new Put(environment, Value.NULL), new Put(nullEntity, Value.UNDEFINED));
        assertThat(application(ContractRecorder.recording()).subscribe(environment, nullEntity))
                .isEqualTo(Map.of(environment, new Present(Value.NULL), nullEntity, new Present(Value.UNDEFINED)));
    }

    @Test
    @DisplayName("The end of a time to live reaches a subscriber at another application")
    void whenTimeToLivePassedThenSubscriberAtAnotherApplicationSeesTheEnd() {
        val writer = application(ContractRecorder.recording());
        val reader = application(ContractRecorder.recording());
        reader.subscribe(A);
        writer.publish(putLimited(A, ONE, TIME_TO_LIVE));
        await().atMost(WAIT).until(() -> reader.recorder().changesOf(A).size() == 2);
        assertThat(reader.recorder().changesOf(A)).containsExactly(ONE, ABSENT);
    }

    @Test
    @DisplayName("Putting an equal value again starts its time to live anew")
    void whenEqualValuePutAgainThenTimeToLiveRestarts() {
        val writer = application(ContractRecorder.recording());
        writer.subscribe(A);
        writer.publish(putLimited(A, ONE, TIME_TO_LIVE));
        await().pollDelay(Duration.ofMillis(600)).atMost(WAIT).until(() -> true);
        writer.publish(putLimited(A, ONE, TIME_TO_LIVE));
        await().pollDelay(Duration.ofMillis(600)).atMost(WAIT).until(() -> true);
        assertThat(writer.recorder().changesOf(A)).containsExactly(ONE);
        await().atMost(WAIT).until(() -> writer.recorder().changesOf(A).size() == 2);
        assertThat(writer.recorder().changesOf(A)).containsExactly(ONE, ABSENT);
    }

    @Test
    @DisplayName("A value put without limit over a limited one stays")
    void whenUnlimitedValuePutOverLimitedThenItStays() {
        val writer = application(ContractRecorder.recording());
        writer.subscribe(A);
        writer.publish(putLimited(A, ONE, Duration.ofMillis(300)));
        writer.publish(put(A, TWO));
        await().pollDelay(Duration.ofMillis(900)).atMost(WAIT).until(() -> true);
        assertThat(writer.recorder().changesOf(A)).containsExactly(ONE, TWO);
        assertThat(application(ContractRecorder.recording()).subscribe(A)).isEqualTo(Map.of(A, TWO));
    }

    @Test
    @DisplayName("Closing makes every subscribed address unavailable and rejects later transactions")
    void whenClosedThenLastChangeUnavailableAndPublishRejected() {
        val application = application(ContractRecorder.recording());
        application.subscribe(A);
        application.repository().close();
        await().atMost(WAIT).until(() -> !application.recorder().changesOf(A).isEmpty());
        assertThat(application.recorder().changesOf(A)).singleElement().isInstanceOf(Unavailable.class);
        assertThat(application.publish(put(A, ONE))).isEqualTo(new Rejected(CLOSED));
    }

    @Test
    @DisplayName("When as many transactions wait as the repository accepts, the next is rejected and never applied")
    void whenQueueFullThenRejectedAndNeverApplied() {
        val held   = application(ContractRecorder.holdingOn(HELD), SMALL_CAPACITY);
        val writer = application(ContractRecorder.recording());
        held.subscribe(HELD);
        // The result comes after the held listener where both applications are one repository.
        writer.repository().publish(Transaction.of(PDP_ID, put(HELD, ONE)));
        held.recorder().awaitHeld();
        val results = new ArrayList<CompletableFuture<PublishResult>>();
        for (var i = 0; i <= SMALL_CAPACITY; i++) {
            val result = new CompletableFuture<PublishResult>();
            held.repository().publish(Transaction.of(PDP_ID, put(B, present(i))), result::complete);
            results.add(result);
        }
        assertThat(results.getLast()).isCompletedWithValue(new Rejected(QUEUE_FULL));
        held.recorder().release();
        assertThat(results.subList(0, SMALL_CAPACITY))
                .allSatisfy(result -> assertThat(result).succeedsWithin(WAIT).isEqualTo(APPLIED));
        assertThat(application(ContractRecorder.recording()).subscribe(B))
                .isEqualTo(Map.of(B, present(SMALL_CAPACITY - 1)));
    }

    @Test
    @DisplayName("Values JSON cannot write exactly keep their value, alone and inside arrays and objects")
    void whenValuesBeyondJsonPublishedThenSubscribersAtAnotherApplicationGetThemExactly() {
        val values    = List.of(Value.of(new BigDecimal("1E+1000")), Value.ofArray(Value.of(1), Value.UNDEFINED),
                ObjectValue.builder().put("unknown", Value.UNDEFINED).build(), Value.of("a\u0000b"),
                Value.of("a\uD800b"));
        val writer    = application(ContractRecorder.recording());
        val reader    = application(ContractRecorder.recording());
        val addresses = new ArrayList<AttributeAddress>();
        val puts      = new ArrayList<AttributeOperation>();
        for (var index = 0; index < values.size(); index++) {
            addresses.add(address("test.exact" + index));
            puts.add(new Put(addresses.getLast(), values.get(index)));
        }
        reader.subscribe(addresses.toArray(AttributeAddress[]::new));
        writer.publish(puts.toArray(AttributeOperation[]::new));
        val expected = new HashMap<AttributeAddress, AttributeValue>();
        for (var index = 0; index < values.size(); index++) {
            expected.put(addresses.get(index), new Present(values.get(index)));
        }
        await().atMost(WAIT).until(() -> reader.recorder().told().size() == 2);
        assertThat(reader.recorder().told()).last().isEqualTo(new Change(PDP_ID, expected));
        assertThat(application(ContractRecorder.recording()).subscribe(addresses.toArray(AttributeAddress[]::new)))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("An address with a large entity and arguments beyond JSON is kept and found")
    void whenAddressLargeAndBeyondJsonThenKeptAndFound() {
        val large  = new AttributeAddress(Value.of("x".repeat(20_000) + "\uD800"), "test.large",
                List.of(Value.ofArray(Value.UNDEFINED), Value.of(new BigDecimal("1E+1000"))));
        val writer = application(ContractRecorder.recording());
        writer.publish(put(large, ONE));
        assertThat(application(ContractRecorder.recording()).subscribe(large)).isEqualTo(Map.of(large, ONE));
    }

    @Test
    @DisplayName("A transaction published by the callback of another finds room, since only waiting ones count")
    void whenCallbackPublishesAtCapacityOneThenAccepted() {
        val application = application(ContractRecorder.recording(), 1);
        val second      = new CompletableFuture<PublishResult>();
        val first       = new CompletableFuture<PublishResult>();
        application.repository().publish(Transaction.of(PDP_ID, put(A, ONE)), result -> {
            application.repository().publish(Transaction.of(PDP_ID, put(B, TWO)), second::complete);
            first.complete(result);
        });
        assertThat(first).succeedsWithin(WAIT).isEqualTo(APPLIED);
        assertThat(second).succeedsWithin(WAIT).isEqualTo(APPLIED);
    }

    @Test
    @DisplayName("A value nested as deep as SAPL allows is kept, also with UNDEFINED at its bottom")
    void whenValueNestedToTheLimitThenKept() {
        var plain     = (Value) Value.of(1);
        var undefined = (Value) Value.UNDEFINED;
        for (var level = 1; level < ValueJsonMarshaller.MAX_DEPTH; level++) {
            plain     = Value.ofArray(plain);
            undefined = Value.ofArray(undefined);
        }
        val writer = application(ContractRecorder.recording());
        writer.publish(new Put(A, plain), new Put(B, undefined));
        assertThat(application(ContractRecorder.recording()).subscribe(A, B))
                .isEqualTo(Map.of(A, new Present(plain), B, new Present(undefined)));
    }

    @Test
    @DisplayName("An address and a value nested to the limit are kept, read and found by a filter that compares with them")
    void whenAddressAndValueNestedToTheLimitThenKeptReadAndFound() {
        val address = new AttributeAddress(nested(MAX_DEPTH), "test.nested", List.of(nested(MAX_DEPTH)));
        val equal   = new AttributeAddress(nested(MAX_DEPTH), "test.nested", List.of(nested(MAX_DEPTH)));
        val value   = new Present(nested(MAX_DEPTH));
        val filter  = ALL.withEntity(new EntityCondition.EqualTo(nested(MAX_DEPTH))).withArgument(0, nested(MAX_DEPTH));
        application(ContractRecorder.recording()).publish(new Put(address, nested(MAX_DEPTH)));
        val reader = application(ContractRecorder.recording());
        assertThat(List.of(reader.subscribe(equal), reader.repository().get(PDP_ID, equal),
                reader.repository().list(PDP_ID, filter, 0, 10)))
                .containsExactly(Map.of(address, value), value, Map.of(address, value.value()));
    }

    @ValueSource(ints = { 1, DEEPER_THAN_A_STACK })
    @ParameterizedTest(name = "{0} levels beyond the limit")
    @DisplayName("A put whose value is nested deeper than the limit is refused at the attempt and changes nothing")
    void whenPutValueNestedBeyondTheLimitThenRefusedAtAttemptAndNothingChanged(int levelsBeyond) {
        val beyond     = nested(MAX_DEPTH + levelsBeyond);
        val repository = application(ContractRecorder.recording()).repository();
        assertThatIllegalArgumentException().isThrownBy(() -> repository.put(PDP_ID, A, beyond, result -> {}));
        assertThat(repository.get(PDP_ID, A)).isEqualTo(ABSENT);
    }

    @Test
    @DisplayName("An address nested deeper than a stack reaches is refused before it is subscribed, and the next subscription is answered")
    void whenAddressNestedDeeperThanStackThenRefusedBeforeSubscribedAndNextAnswered() {
        val deep        = nested(DEEPER_THAN_A_STACK);
        val application = application(ContractRecorder.recording());
        assertThatIllegalArgumentException()
                .isThrownBy(() -> application.subscribe(new AttributeAddress(deep, "test.nested", List.of())));
        assertThat(application.subscribe(A)).isEqualTo(Map.of(A, ABSENT));
    }

    @Test
    @DisplayName("A read finds the value another application published, and absent where there is none")
    void whenReadThenValueOfAnotherApplicationOrAbsent() {
        application(ContractRecorder.recording()).publish(put(A, ONE));
        val reader = application(ContractRecorder.recording()).repository();
        assertThat(List.of(reader.get(PDP_ID, A), reader.get(PDP_ID, B))).containsExactly(ONE, ABSENT);
    }

    @Test
    @DisplayName("The values of a PDP id are listed page by page in one order, each once, counted, and without those of another PDP id")
    void whenListedThenEveryValueOncePageByPageInOneOrder() {
        val writer    = application(ContractRecorder.recording());
        val addresses = new ArrayList<AttributeAddress>();
        for (var index = 0; index < 5; index++) {
            addresses.add(address("test.listed" + index));
            writer.publish(put(addresses.getLast(), present(index)));
        }
        writer.publish(OTHER_PDP_ID, put(addresses.getFirst(), ONE));
        val reader = application(ContractRecorder.recording()).repository();
        val pages  = List.of(reader.list(PDP_ID, ALL, 0, 2), reader.list(PDP_ID, ALL, 2, 2),
                reader.list(PDP_ID, ALL, 4, 2));
        val listed = new ArrayList<AttributeAddress>();
        val values = new HashMap<AttributeAddress, Value>();
        pages.forEach(page -> {
            listed.addAll(page.keySet());
            values.putAll(page);
        });
        assertThat(pages).extracting(Map::size).containsExactly(2, 2, 1);
        assertThat(listed).containsExactlyElementsOf(reader.list(PDP_ID, ALL, 0, 5).keySet())
                .containsExactlyInAnyOrderElementsOf(addresses);
        assertThat(values)
                .allSatisfy((address, value) -> assertThat(value).isEqualTo(Value.of(addresses.indexOf(address))));
        assertThat(List.of(reader.count(PDP_ID, ALL), reader.count(OTHER_PDP_ID, ALL))).containsExactly(5L, 1L);
    }

    @MethodSource("filters")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A filter lists page by page and counts exactly the values whose addresses meet all of its conditions, comparing values as SAPL does")
    void whenFilteredThenExactlyTheSelectedValues(String description, AttributeFilter filter, int selected) {
        val writer = application(ContractRecorder.recording());
        for (val address : FILTERED) {
            writer.publish(put(address, ONE));
        }
        writer.publish(OTHER_PDP_ID, put(new AttributeAddress(Value.of("alice"), "user.role", List.of()), ONE));
        val reader   = application(ContractRecorder.recording()).repository();
        val expected = FILTERED.stream().filter(filter::matches).toList();
        val paged    = new ArrayList<AttributeAddress>();
        for (var offset = 0; offset <= FILTERED.size(); offset += 2) {
            paged.addAll(reader.list(PDP_ID, filter, offset, 2).keySet());
        }
        assertThat(expected).hasSize(selected);
        assertThat(paged).containsExactlyInAnyOrderElementsOf(expected)
                .containsExactlyElementsOf(reader.list(PDP_ID, filter, 0, FILTERED.size()).keySet());
        assertThat(reader.count(PDP_ID, filter)).isEqualTo(selected);
    }

    static Stream<Arguments> filters() {
        return Stream.of(arguments("no condition", ALL, 7), arguments("a name", ALL.withName("user.clearance"), 2),
                arguments("a library", ALL.withLibrary("user"), 4),
                arguments("a prefix of a library is no library", ALL.withLibrary("use"), 0),
                arguments("environment attributes", ALL.withEntity(EntityCondition.ENVIRONMENT), 2),
                arguments("a text entity", ALL.withEntity(new EntityCondition.EqualTo(Value.of("alice"))), 2),
                arguments("the entity null is an entity", ALL.withEntity(new EntityCondition.EqualTo(Value.NULL)), 1),
                arguments("an object entity with its members in another order",
                        ALL.withEntity(new EntityCondition.EqualTo(object("type", Value.of("doc"), "id", Value.of(1)))),
                        1),
                arguments("a number argument written otherwise", ALL.withArgument(0, Value.of(42)), 2),
                arguments("a text argument is no number argument", ALL.withArgument(0, Value.of("42")), 0),
                arguments("a text argument at a later position", ALL.withArgument(1, Value.of("eu")), 1),
                arguments("an object argument with its members in another order",
                        ALL.withArgument(0, object("floor", Value.of(new BigDecimal("2.00")), "zone", Value.of(1))), 1),
                arguments("a position beyond the arguments", ALL.withArgument(2, Value.of(42)), 0),
                arguments("a number of arguments", ALL.withArgumentCount(0), 4),
                arguments(
                        "several conditions together", ALL.withName("user.clearance")
                                .withEntity(new EntityCondition.EqualTo(Value.of("bob"))).withArgument(0, Value.of(42)),
                        1));
    }

    private static Value object(String firstName, Value first, String secondName, Value second) {
        val members = new LinkedHashMap<String, Value>();
        members.put(firstName, first);
        members.put(secondName, second);
        return Value.ofObject(members);
    }

    @MethodSource("readings")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A value whose time to live passed is neither read, listed nor counted, also when nobody subscribed it")
    void whenTimeToLivePassedThenNeitherReadListedNorCounted(String reading,
            Consumer<AttributeRepositoryReader> seesOnlyB) {
        val application = application(ContractRecorder.recording());
        application.publish(putLimited(A, ONE, Duration.ofMillis(300)), put(B, TWO));
        await().pollDelay(Duration.ofMillis(600)).atMost(WAIT).until(() -> true);
        seesOnlyB.accept(application.repository());
    }

    static Stream<Arguments> readings() {
        return Stream.of(
                arguments("read",
                        (Consumer<AttributeRepositoryReader>) reader -> assertThat(reader.get(PDP_ID, A))
                                .isEqualTo(ABSENT)),
                arguments("listed",
                        (Consumer<AttributeRepositoryReader>) reader -> assertThat(reader.list(PDP_ID, ALL, 0, 1))
                                .containsOnlyKeys(B)),
                arguments("counted",
                        (Consumer<AttributeRepositoryReader>) reader -> assertThat(reader.count(PDP_ID, ALL)).isOne()));
    }

    @Test
    @DisplayName("A page with a negative offset or a limit below one is a programming error")
    void whenPageInvalidThenThrows() {
        val reader = application(ContractRecorder.recording()).repository();
        assertThatIllegalArgumentException().isThrownBy(() -> reader.list(PDP_ID, ALL, -1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> reader.list(PDP_ID, ALL, 0, 0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readsWithInputNoDatabaseHolds")
    @DisplayName("A list or count with input no database can hold is refused at the call and every subscriber stays served")
    void whenReadWithInputNoDatabaseHoldsThenRefusedAndSubscribersStayServed(String description,
            Consumer<AttributeRepositoryReader> read) {
        val application = application(ContractRecorder.recording());
        application.publish(put(A, ONE));
        application.subscribe(A);
        val reader = application.repository();

        val refusal = catchThrowable(() -> read.accept(reader));
        application.publish(put(A, TWO));
        await().atMost(WAIT).until(() -> application.recorder().changesOf(A).contains(TWO));

        assertThat(application.recorder().changesOf(A)).as("changes the subscriber observes").containsExactly(TWO);
        assertThat(refusal).isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Arguments> readsWithInputNoDatabaseHolds() {
        return Stream.of(
                arguments("a list with an entity holding U+0000",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.list(PDP_ID,
                                ALL.withEntity(new EntityCondition.EqualTo(Value.of(TEXT_WITH_NUL))), 0, 1)),
                arguments("a count with an argument holding U+0000",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.count(PDP_ID,
                                ALL.withArgument(0, Value.of(TEXT_WITH_NUL)))),
                arguments("a count with a member name holding U+0000",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.count(PDP_ID,
                                ALL.withEntity(new EntityCondition.EqualTo(
                                        ObjectValue.builder().put(TEXT_WITH_NUL, ONE.value()).build())))),
                arguments("a list of a library holding U+0000",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.list(PDP_ID,
                                ALL.withLibrary(TEXT_WITH_NUL), 0, 1)),
                arguments("a list of a PDP id holding U+0000",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.list(TEXT_WITH_NUL, ALL, 0, 1)),
                arguments("a count of a PDP id beyond its longest",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.count("p".repeat(MAX_PDP_ID_LENGTH + 1),
                                ALL)),
                arguments("a count of an empty PDP id",
                        (Consumer<AttributeRepositoryReader>) reader -> reader.count("", ALL)));
    }

    @Test
    @Timeout(value = 10, threadMode = SEPARATE_THREAD)
    @DisplayName("After close a read is unavailable and listing and counting fail as unavailable")
    void whenClosedThenReadsUnavailable() {
        val application = application(ContractRecorder.recording());
        application.publish(put(A, ONE));
        val reader = application.repository();
        reader.close();
        assertThat(reader.get(PDP_ID, A)).isInstanceOf(Unavailable.class);
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.list(PDP_ID, ALL, 0, 1));
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> reader.count(PDP_ID, ALL));
    }
}
