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

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive.Limited;
import lombok.SneakyThrows;
import lombok.val;

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static io.sapl.attributes.repository.RecordingListener.failingOn;
import static io.sapl.attributes.repository.RecordingListener.holdingOn;
import static io.sapl.attributes.repository.RecordingListener.recording;
import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.B;
import static io.sapl.attributes.repository.RepositoryTestSupport.C;
import static io.sapl.attributes.repository.RepositoryTestSupport.HELD;
import static io.sapl.attributes.repository.RepositoryTestSupport.WAIT;
import static io.sapl.attributes.repository.RepositoryTestSupport.address;
import static io.sapl.attributes.repository.RepositoryTestSupport.present;
import static io.sapl.attributes.repository.RepositoryTestSupport.publishAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.putAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.subscribeAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The guarantees of the in-memory attribute repository, one group per concern.
 * Where timing matters, a test holds the worker in the listener on a change of
 * {@code HELD}, queues what it needs and then releases the worker, so that
 * the outcome does not depend on how fast the test thread runs.
 */
@DisplayName("InMemoryAttributeRepository")
class InMemoryAttributeRepositoryTests {

    private static final Duration TIME_TO_LIVE      = Duration.ofSeconds(1);
    private static final Duration LONG_TIME_TO_LIVE = Duration.ofSeconds(3);
    private static final Duration HALF_A_SECOND     = Duration.ofMillis(500);
    private static final int      PUBLISHERS        = 8;
    private static final int      VALUES_EACH       = 100;

    private final List<AttributeRepository> opened = new ArrayList<>();

    private AttributeRepository repository;
    private RecordingListener   listener;

    @BeforeEach
    void setUp() {
        listener   = holdingOn(HELD);
        repository = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, listener);
    }

    @AfterEach
    void tearDown() {
        listener.release();
        opened.forEach(AttributeRepository::close);
    }

    private AttributeRepository open(int capacity, RepositoryListener withListener) {
        val opening = new InMemoryAttributeRepository(capacity);
        opened.add(opening);
        opening.registerListener(withListener);
        return opening;
    }

    /** Holds the worker in the listener until {@link RecordingListener#release()}. */
    private void holdWorker() {
        subscribeAndWait(repository, HELD);
        repository.put(HELD, Value.of(1));
        listener.awaitHeld();
    }

    /** Waits until the time to live of a fresh value at C has passed. */
    private void letTimeToLivePass() {
        subscribeAndWait(repository, C);
        repository.put(C, Value.of(1), new Limited(TIME_TO_LIVE));
        await().atMost(WAIT).until(() -> listener.valuesOf(C).contains(ABSENT));
    }

    /** Waits a moment in which nothing is expected to happen. */
    private static void pause() {
        await().pollDelay(HALF_A_SECOND).atMost(WAIT).until(() -> true);
    }

    @Nested
    @DisplayName("publishing")
    class Publishing {

        @Test
        @DisplayName("a value put is in the answer of a later subscription")
        void whenValuePutThenLaterSubscriptionAnswersIt() {
            putAndWait(repository, A, 1);

            assertThat(subscribeAndWait(repository, A)).isEqualTo(Map.of(A, present(1)));
        }

        @Test
        @DisplayName("the listener is told the change before the publisher gets the result")
        void whenTransactionAppliedThenChangeArrivesBeforeResult() {
            subscribeAndWait(repository, A);
            val changesSeenByCallback = new CompletableFuture<Integer>();

            repository.put(A, Value.of(1), result -> changesSeenByCallback.complete(listener.received().size()));

            assertThat(changesSeenByCallback).succeedsWithin(WAIT).isEqualTo(1);
        }

        @Test
        @DisplayName("every publish gets exactly one result and every subscription exactly one answer")
        void whenPublishedAndSubscribedThenEachToldExactlyOnce() {
            val results = new AtomicInteger();
            val answers = new AtomicInteger();

            for (var i = 0; i < 10; i++) {
                repository.put(A, Value.of(i), result -> results.incrementAndGet());
                repository.subscribe(Set.of(A, B), answer -> answers.incrementAndGet());
            }
            putAndWait(repository, C, 1);
            pause();

            assertThat(results).hasValue(10);
            assertThat(answers).hasValue(10);
        }

        @Test
        @DisplayName("removing a value makes the address absent")
        void whenValueRemovedThenAddressAbsent() {
            subscribeAndWait(repository, A);
            putAndWait(repository, A, 1);

            val result = publishAndWait(repository, Transaction.of(new Remove(A)));

            assertThat(result).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
        }

        @Test
        @DisplayName("all operations of a transaction are reported in one change")
        void whenTransactionChangesSeveralAddressesThenOneChange() {
            subscribeAndWait(repository, A, B);

            publishAndWait(repository, Transaction.of(new Put(A, Value.of(1)), new Put(B, Value.of(2))));

            assertThat(listener.received()).singleElement()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, present(1), B, present(2))));
        }

        static Stream<Arguments> transactionsAndTheirNetChange() {
            return Stream.of(arguments("a later put on the same address wins",
                    Transaction.of(new Put(A, Value.of(1)), new Put(A, Value.of(2))), List.of(Map.of(A, present(2)))),
                    arguments("a put removed in the same transaction changes nothing",
                            Transaction.of(new Put(A, Value.of(1)), new Remove(A)), List.of()),
                    arguments("removing an absent value changes nothing", Transaction.of(new Remove(A)), List.of()),
                    arguments("an empty transaction changes nothing", Transaction.of(), List.of()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("transactionsAndTheirNetChange")
        @DisplayName("only the net change of a transaction is reported")
        void whenTransactionAppliedThenOnlyNetChangeReported(String scenario, Transaction transaction,
                List<Map<AttributeAddress, AttributeValue>> expectedChanges) {
            subscribeAndWait(repository, A);

            val result = publishAndWait(repository, transaction);

            assertThat(result).isEqualTo(APPLIED);
            assertThat(listener.received()).extracting(RecordingListener.Received::changes).isEqualTo(expectedChanges);
        }

        static Stream<Arguments> callsWithNull() {
            final Consumer<Map<AttributeAddress, AttributeValue>> ignoreAnswer = answer -> {};
            return Stream.of(
                    arguments("publish without transaction", (Consumer<AttributeRepository>) r -> r.publish(null)),
                    arguments("publish without callback",
                            (Consumer<AttributeRepository>) r -> r.publish(Transaction.of(), null)),
                    arguments("put without address", (Consumer<AttributeRepository>) r -> r.put(null, Value.of(1))),
                    arguments("put without value", (Consumer<AttributeRepository>) r -> r.put(A, null)),
                    arguments("put without time to live",
                            (Consumer<AttributeRepository>) r -> r.put(A, Value.of(1), (TimeToLive) null)),
                    arguments("put without callback",
                            (Consumer<AttributeRepository>) r -> r.put(A, Value.of(1), (Consumer<PublishResult>) null)),
                    arguments("remove without address",
                            (Consumer<AttributeRepository>) r -> r.remove((AttributeAddress) null)),
                    arguments("remove without callback", (Consumer<AttributeRepository>) r -> r.remove(A, null)),
                    arguments("subscribe without addresses",
                            (Consumer<AttributeRepository>) r -> r.subscribe(null, ignoreAnswer)),
                    arguments("subscribe without answer",
                            (Consumer<AttributeRepository>) r -> r.subscribe(Set.of(A), null)),
                    arguments("unsubscribe without addresses",
                            (Consumer<AttributeRepository>) r -> r.unsubscribe(null)),
                    arguments("register without listener",
                            (Consumer<AttributeRepository>) r -> r.registerListener(null)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("callsWithNull")
        @DisplayName("a null argument is a programming error")
        void whenArgumentNullThenThrows(String call, Consumer<AttributeRepository> invocation) {
            val fresh = new InMemoryAttributeRepository();
            opened.add(fresh);

            assertThatThrownBy(() -> invocation.accept(fresh)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("foreign code on the worker")
    class ForeignCode {

        /** Ways a callback or the listener can misbehave. */
        static Stream<Arguments> misbehaviours() {
            return Stream.of(arguments("throws a runtime exception", (Runnable) () -> {
                throw new IllegalStateException("Failure injected by the test.");
            }), arguments("throws an error", (Runnable) () -> {
                throw new AssertionError("Failure injected by the test.");
            }), arguments("throws a checked exception", (Runnable) InMemoryAttributeRepositoryTests::throwChecked),
                    arguments("throws an exception whose message fails", (Runnable) () -> {
                        throw new MessageFailingException();
                    }),
                    arguments("leaves the interrupt flag set", (Runnable) () -> Thread.currentThread().interrupt()));
        }

        @ParameterizedTest(name = "a publish callback that {0}")
        @MethodSource("misbehaviours")
        @DisplayName("a misbehaving publish callback does not stop the repository")
        void whenPublishCallbackMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            subscribeAndWait(repository, A);

            repository.put(B, Value.of(1), result -> failure.run());

            assertThat(putAndWait(repository, A, 1)).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @ParameterizedTest(name = "an answer callback that {0}")
        @MethodSource("misbehaviours")
        @DisplayName("a misbehaving answer callback does not stop the repository")
        void whenAnswerCallbackMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            repository.subscribe(Set.of(A), answer -> failure.run());

            assertThat(putAndWait(repository, A, 1)).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @ParameterizedTest(name = "a listener that {0}")
        @MethodSource("misbehaviours")
        @DisplayName("a misbehaving listener does not stop the repository and the publisher still gets its result")
        void whenListenerMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            val failing    = failingOn(A, failure);
            val withFailer = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, failing);
            subscribeAndWait(withFailer, A, B);

            val resultOfFailingChange = putAndWait(withFailer, A, 1);
            putAndWait(withFailer, B, 2);

            assertThat(resultOfFailingChange).isEqualTo(APPLIED);
            assertThat(failing.valuesOf(B)).containsExactly(present(2));
        }

        @ParameterizedTest(name = "a rejection callback that {0}")
        @MethodSource("misbehaviours")
        @DisplayName("a misbehaving callback told on the caller does not escape publish")
        void whenCallbackOnCallerMisbehavesThenPublishDoesNotThrow(String misbehaviour, Runnable failure) {
            repository.close();

            assertThatCode(() -> repository.put(A, Value.of(1), result -> failure.run())).doesNotThrowAnyException();
            Thread.interrupted();
        }
    }

    @SneakyThrows
    private static void throwChecked() {
        throw new IOException("Failure injected by the test.");
    }

    /** An exception whose message cannot be read. */
    private static final class MessageFailingException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            throw new IllegalStateException("Failure injected by the test.");
        }
    }

    @Nested
    @DisplayName("a full queue")
    class FullQueue {

        private final RecordingListener holding = holdingOn(HELD);
        private AttributeRepository     small;

        /**
         * Holds the worker in the listener on a change of HELD and then fills
         * the one place of the queue with a put of 1 at A.
         */
        @BeforeEach
        void fillQueue() {
            small = open(1, holding);
            subscribeAndWait(small, HELD, A, B, C);
            small.put(HELD, Value.of(1));
            holding.awaitHeld();
            small.put(A, Value.of(1));
        }

        @AfterEach
        void release() {
            holding.release();
        }

        @Test
        @DisplayName("rejects a transaction on the caller before publish returns, and it never takes effect")
        void whenQueueFullThenRejectedOnCallerAndNeverApplied() {
            val result       = new AtomicReference<PublishResult>();
            val resultThread = new AtomicReference<Thread>();

            small.put(B, Value.of(2), r -> {
                result.set(r);
                resultThread.set(Thread.currentThread());
            });

            assertThat(result.get()).isEqualTo(new Rejected(QUEUE_FULL));
            assertThat(resultThread.get()).isSameAs(Thread.currentThread());
            holding.release();
            assertThat(subscribeAndWait(small, A, B)).isEqualTo(Map.of(A, present(1), B, ABSENT));
        }

        @Test
        @DisplayName("publish without callback returns while the worker is still held, and the transaction never takes effect")
        void whenQueueFullAndNoCallbackThenReturnsAndNeverApplied() {
            small.put(B, Value.of(2));

            assertThat(holding.isHeld()).isTrue();
            holding.release();
            assertThat(subscribeAndWait(small, B)).isEqualTo(Map.of(B, ABSENT));
        }

        @Test
        @DisplayName("still accepts subscribe and unsubscribe, and both take effect")
        void whenQueueFullThenSubscribeAndUnsubscribeTakeEffect() {
            val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();

            small.subscribe(Set.of(B), answer::complete);
            small.unsubscribe(Set.of(C));
            holding.release();

            assertThat(answer).succeedsWithin(WAIT).isEqualTo(Map.of(B, ABSENT));
            assertThat(putAndWait(small, B, 1)).isEqualTo(APPLIED);
            assertThat(putAndWait(small, C, 1)).isEqualTo(APPLIED);
            assertThat(holding.valuesOf(B)).containsExactly(present(1));
            assertThat(holding.valuesOf(C)).isEmpty();
        }

        @Test
        @DisplayName("close applies what was accepted before, then reports every subscribed address unavailable")
        void whenClosedWithAcceptedTransactionThenAppliedBeforeLastChange() {
            small.close();
            holding.release();

            await().atMost(WAIT).until(() -> holding.valuesOf(A).size() == 2);
            assertThat(holding.valuesOf(A)).first().isEqualTo(present(1));
            assertThat(holding.received()).last().satisfies(r -> assertThat(r.changes()).containsOnlyKeys(HELD, A, B, C)
                    .allSatisfy((a, v) -> assertThat(v).isInstanceOf(Unavailable.class)));
        }

        @Test
        @DisplayName("after close a transaction is rejected as closed at once")
        void whenClosedWhileWorkerHeldThenPublishRejectedClosed() {
            small.close();
            val result = new AtomicReference<PublishResult>();

            small.put(B, Value.of(2), result::set);

            assertThat(result.get()).isEqualTo(new Rejected(CLOSED));
        }

        @Test
        @DisplayName("a subscription after close is answered in order, after the changes accepted before close")
        void whenSubscribedAfterCloseWhileWorkerBusyThenAnswerKeepsItsPlace() {
            small.close();
            val answer              = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
            val changesBeforeAnswer = new AtomicReference<List<AttributeValue>>();

            small.subscribe(Set.of(A), a -> {
                changesBeforeAnswer.set(holding.valuesOf(A));
                answer.complete(a);
            });

            assertThat(answer).isNotDone();
            holding.release();
            assertThat(answer).succeedsWithin(WAIT)
                    .satisfies(a -> assertThat(a.get(A)).isInstanceOf(Unavailable.class));
            assertThat(changesBeforeAnswer.get()).hasSize(2).last().isInstanceOf(Unavailable.class);
        }
    }

    @Nested
    @DisplayName("subscribing")
    class Subscribing {

        @Test
        @DisplayName("the answer contains every given address, also one without a value")
        void whenSubscribedThenAnswerHasEveryAddress() {
            putAndWait(repository, A, 1);

            assertThat(subscribeAndWait(repository, A, B)).isEqualTo(Map.of(A, present(1), B, ABSENT));
        }

        @Test
        @DisplayName("answer and later changes form the gapless sequence of values without duplicates")
        void whenSubscribedDuringPublishingThenAnswerAndChangesAreGapless() {
            val last = 500L;
            try (val publisher = Executors.newSingleThreadExecutor()) {
                publisher.submit(() -> LongStream.rangeClosed(1, last).forEach(n -> repository.put(A, Value.of(n))));

                val answer = subscribeAndWait(repository, A).get(A);

                val expected = new ArrayList<AttributeValue>();
                expected.add(answer);
                expected.addAll(listenerValuesUntil(A, present(last), answer));
                assertThat(expected).containsExactlyElementsOf(sequenceFrom(answer, last));
            }
        }

        /** The values reported for an address once the last one arrived, none if the answer already had it. */
        private List<AttributeValue> listenerValuesUntil(AttributeAddress address, AttributeValue lastValue,
                AttributeValue answer) {
            if (!answer.equals(lastValue)) {
                await().atMost(WAIT).until(() -> listener.valuesOf(address).contains(lastValue));
            }
            return listener.valuesOf(address);
        }

        private static List<AttributeValue> sequenceFrom(AttributeValue answer, long last) {
            val first    = answer instanceof Present(NumberValue(var number)) ? number.longValueExact() : 0L;
            val sequence = new ArrayList<AttributeValue>();
            sequence.add(answer);
            LongStream.rangeClosed(first + 1, last).mapToObj(RepositoryTestSupport::present).forEach(sequence::add);
            return sequence;
        }

        @Test
        @DisplayName("subscribing twice answers twice and still reports a change once")
        void whenSubscribedTwiceThenChangeReportedOnce() {
            subscribeAndWait(repository, A);
            subscribeAndWait(repository, A);

            putAndWait(repository, A, 1);

            assertThat(listener.received()).hasSize(1);
        }

        @ParameterizedTest(name = "unsubscribed {0} of 2 times")
        @ValueSource(ints = { 1, 2 })
        @DisplayName("an address stays subscribed until unsubscribed as often as subscribed")
        void whenUnsubscribedThenReportedOnlyWhileSubscriptionsRemain(int unsubscriptions) {
            subscribeAndWait(repository, A);
            subscribeAndWait(repository, A);
            for (var i = 0; i < unsubscriptions; i++) {
                repository.unsubscribe(Set.of(A));
            }

            putAndWait(repository, A, 1);

            assertThat(listener.received()).hasSize(unsubscriptions == 1 ? 1 : 0);
        }

        @Test
        @DisplayName("a value under one PDP id is absent under another")
        void whenValueUnderOnePdpIdThenAbsentUnderAnother() {
            val first  = new AttributeAddress(null, "test.a", List.of(), "first");
            val second = new AttributeAddress(null, "test.a", List.of(), "second");
            publishAndWait(repository, Transaction.of(new Put(first, Value.of(1))));

            assertThat(subscribeAndWait(repository, second)).isEqualTo(Map.of(second, ABSENT));
        }

        static Stream<Arguments> subscriptionCalls() {
            return Stream.of(
                    arguments("subscribe", (Consumer<AttributeRepository>) r -> r.subscribe(Set.of(A), answer -> {})),
                    arguments("unsubscribe", (Consumer<AttributeRepository>) r -> r.unsubscribe(Set.of(A))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("subscriptionCalls")
        @DisplayName("without a registered listener is a programming error")
        void whenNoListenerThenThrows(String call, Consumer<AttributeRepository> invocation) {
            val withoutListener = new InMemoryAttributeRepository();
            opened.add(withoutListener);

            assertThatThrownBy(() -> invocation.accept(withoutListener)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(InMemoryAttributeRepository.ERROR_NO_LISTENER);
        }

        @Test
        @DisplayName("a second listener is a programming error")
        void whenSecondListenerRegisteredThenThrows() {
            val second = recording();

            assertThatThrownBy(() -> repository.registerListener(second)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(InMemoryAttributeRepository.ERROR_LISTENER_ALREADY_REGISTERED);
        }

        @Test
        @DisplayName("unsubscribing an address never subscribed has no effect")
        void whenUnsubscribedWithoutSubscriptionThenNoEffect() {
            repository.unsubscribe(Set.of(A));
            subscribeAndWait(repository, A);

            putAndWait(repository, A, 1);

            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }
    }

    @Nested
    @DisplayName("the stream to the listener")
    class ListenerStream {

        @Test
        @DisplayName("an equal value put again is not reported")
        void whenEqualValuePutAgainThenNotReported() {
            subscribeAndWait(repository, A);
            putAndWait(repository, A, 1);

            val result = putAndWait(repository, A, 1);

            assertThat(result).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @Test
        @DisplayName("a change contains only subscribed addresses")
        void whenTransactionChangesUnsubscribedAddressThenItIsLeftOut() {
            subscribeAndWait(repository, A);

            publishAndWait(repository, Transaction.of(new Put(A, Value.of(1)), new Put(B, Value.of(2))));

            assertThat(listener.received()).singleElement()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, present(1))));
        }

        @Test
        @DisplayName("a transaction without a subscribed change is not reported, never as an empty change")
        void whenOnlyUnsubscribedAddressChangesThenNothingReported() {
            subscribeAndWait(repository, A);

            putAndWait(repository, B, 1);

            assertThat(listener.received()).isEmpty();
        }

        @Test
        @DisplayName("a transaction over addresses subscribed at different times is one change")
        void whenAddressesSubscribedSeparatelyThenTransactionIsOneChange() {
            subscribeAndWait(repository, A);
            subscribeAndWait(repository, B);

            publishAndWait(repository, Transaction.of(new Put(A, Value.of(1)), new Put(B, Value.of(2))));

            assertThat(listener.received()).singleElement()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, present(1), B, present(2))));
        }

        @Test
        @DisplayName("with concurrent publishers every address reports its values in the order they were published")
        void whenPublishedConcurrentlyThenOrderPerAddressKept() {
            val addresses = publishConcurrently();

            for (val publisherAddress : addresses) {
                assertThat(listener.valuesOf(publisherAddress)).containsExactlyElementsOf(
                        LongStream.rangeClosed(1, VALUES_EACH).mapToObj(RepositoryTestSupport::present).toList());
            }
        }

        @Test
        @DisplayName("with concurrent publishers the listener is never called concurrently")
        void whenPublishedConcurrentlyThenListenerCallsNeverOverlap() {
            publishConcurrently();

            assertThat(listener.received()).hasSize(PUBLISHERS * VALUES_EACH);
            assertThat(listener.overlapped()).isFalse();
        }

        /**
         * Each publisher puts the values 1 to VALUES_EACH at its own address
         * without waiting in between, so several puts to one address wait in
         * the queue together. Returns once every put is applied.
         */
        private List<AttributeAddress> publishConcurrently() {
            val addresses = new ArrayList<AttributeAddress>();
            for (var i = 0; i < PUBLISHERS; i++) {
                addresses.add(address("test.publisher" + i));
            }
            subscribeAndWait(repository, addresses.toArray(AttributeAddress[]::new));
            val results = new ConcurrentLinkedQueue<PublishResult>();
            try (val publishers = Executors.newFixedThreadPool(PUBLISHERS)) {
                for (val publisherAddress : addresses) {
                    publishers.submit(() -> LongStream.rangeClosed(1, VALUES_EACH)
                            .forEach(n -> repository.put(publisherAddress, Value.of(n), results::add)));
                }
            }
            await().atMost(WAIT).until(() -> results.size() == PUBLISHERS * VALUES_EACH);
            assertThat(results).containsOnly(APPLIED);
            return addresses;
        }
    }

    @Nested
    @DisplayName("time to live")
    class TimeToLiveOfValues {

        @Test
        @DisplayName("a value ends once its time to live has passed since the transaction took effect")
        void whenTimeToLivePassedSinceEffectThenAddressAbsent() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            await().pollDelay(TIME_TO_LIVE).atMost(WAIT).until(() -> true);
            val beforeEffect = System.nanoTime();

            listener.release();

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
            assertThat(listener.absentSince(A) - beforeEffect).isGreaterThanOrEqualTo(TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("putting an equal value again silently starts the time to live anew")
        void whenEqualValuePutAgainThenTimeToLiveRestarts() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            repository.put(A, Value.of(1), new Limited(LONG_TIME_TO_LIVE));
            val beforeEffect = System.nanoTime();

            listener.release();

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
            assertThat(listener.absentSince(A) - beforeEffect).isGreaterThanOrEqualTo(LONG_TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("a value put later without a limit is not ended by the time to live of the value before")
        void whenOtherValuePutThenOldTimeToLiveEndsNothing() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            repository.put(A, Value.of(2));
            listener.release();

            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1), present(2));
        }

        @Test
        @DisplayName("a later put without a limit in the same transaction decides the time to live")
        void whenLaterPutInSameTransactionUnlimitedThenValueStays() {
            subscribeAndWait(repository, A);

            publishAndWait(repository,
                    Transaction.of(new Put(A, Value.of(1), new Limited(TIME_TO_LIVE)), new Put(A, Value.of(2))));
            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(2));
        }

        @Test
        @DisplayName("a value removed before its time to live passed is not reported absent again")
        void whenRemovedBeforeTimeToLiveThenNoSecondAbsent() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            repository.remove(A);
            listener.release();
            putAndWait(repository, B, 1);
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);

            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
        }

        @Test
        @DisplayName("a value without a limit lives on")
        void whenUnlimitedThenValueStays() {
            subscribeAndWait(repository, A);
            putAndWait(repository, A, 1);

            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @Test
        @DisplayName("values of one transaction with the same time to live end in one change")
        void whenSameTimeToLiveInOneTransactionThenEndInOneChange() {
            subscribeAndWait(repository, A, B);
            val limited = new Limited(TIME_TO_LIVE);

            publishAndWait(repository,
                    Transaction.of(new Put(A, Value.of(1), limited), new Put(B, Value.of(2), limited)));

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.received()).last()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, ABSENT, B, ABSENT)));
        }

        @Test
        @DisplayName("the longest time to live does not end a value early, beside a short one")
        void whenLongestTimeToLiveThenValueStays() {
            subscribeAndWait(repository, A);

            publishAndWait(repository, Transaction.of(new Put(A, Value.of(1), new Limited(TimeToLive.Limited.MAX))));
            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }
    }

    @Nested
    @DisplayName("closing")
    class Closing {

        @Test
        @DisplayName("the last change makes every subscribed address unavailable")
        void whenClosedThenLastChangeMakesSubscribedUnavailable() {
            subscribeAndWait(repository, A, B);

            repository.close();

            await().atMost(WAIT).until(() -> !listener.received().isEmpty());
            assertThat(listener.received()).singleElement().satisfies(r -> assertThat(r.changes())
                    .containsOnlyKeys(A, B).allSatisfy((a, v) -> assertThat(v).isInstanceOf(Unavailable.class)));
        }

        @Test
        @DisplayName("a transaction after close is rejected as closed")
        void whenClosedThenPublishRejected() {
            repository.close();

            assertThat(publishAndWait(repository, Transaction.of(new Put(A, Value.of(1)))))
                    .isEqualTo(new Rejected(CLOSED));
        }

        @Test
        @DisplayName("once the repository has stopped, a subscription is answered at once on the caller with unavailable")
        void whenStoppedThenSubscriptionAnsweredUnavailableOnCaller() {
            repository.close();
            val answer = new AtomicReference<Map<AttributeAddress, AttributeValue>>();

            await().atMost(WAIT).until(() -> {
                answer.set(null);
                repository.subscribe(Set.of(A, B), answer::set);
                return answer.get() != null;
            });

            assertThat(answer.get()).containsOnlyKeys(A, B)
                    .allSatisfy((a, v) -> assertThat(v).isInstanceOf(Unavailable.class));
        }

        @Test
        @DisplayName("unsubscribing after close does not take the address out of the last change")
        void whenUnsubscribedAfterCloseThenLastChangeStillHasAddress() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.close();

            repository.unsubscribe(Set.of(A));
            listener.release();

            await().atMost(WAIT).until(() -> listener.valuesOf(A).size() == 1);
            assertThat(listener.valuesOf(A)).singleElement().isInstanceOf(Unavailable.class);
        }

        @Test
        @DisplayName("closing twice has no further effect")
        void whenClosedTwiceThenSecondHasNoEffect() {
            subscribeAndWait(repository, A);
            repository.close();
            await().atMost(WAIT).until(() -> !listener.received().isEmpty());

            assertThatCode(repository::close).doesNotThrowAnyException();
            pause();
            assertThat(listener.received()).hasSize(1);
        }
    }
}
