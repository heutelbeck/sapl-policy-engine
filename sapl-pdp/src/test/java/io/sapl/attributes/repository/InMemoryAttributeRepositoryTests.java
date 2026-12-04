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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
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

@DisplayName("InMemoryAttributeRepository")
class InMemoryAttributeRepositoryTests {

    private static final Duration TIME_TO_LIVE      = Duration.ofSeconds(1);
    private static final Duration LONG_TIME_TO_LIVE = Duration.ofSeconds(3);
    private static final Duration HALF_A_SECOND     = Duration.ofMillis(500);
    private static final int      PUBLISHERS        = 8;
    private static final int      VALUES_EACH       = 200;

    private final List<AttributeRepository> opened = new ArrayList<>();

    private AttributeRepository repository;
    private RecordingListener   listener;

    @BeforeEach
    void setUp() {
        listener   = recording();
        repository = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, listener);
    }

    @AfterEach
    void tearDown() {
        opened.forEach(AttributeRepository::close);
    }

    private AttributeRepository open(int capacity, RepositoryListener withListener) {
        val opening = new InMemoryAttributeRepository(capacity);
        opened.add(opening);
        opening.registerListener(withListener);
        return opening;
    }

    /** Waits until the time to live of a fresh value at C has passed. */
    private void letTimeToLivePass() {
        subscribeAndWait(repository, C);
        repository.put(C, Value.of(1), new Limited(TIME_TO_LIVE));
        await().atMost(WAIT).until(() -> listener.valuesOf(C).contains(ABSENT));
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

        @Test
        @DisplayName("a publish callback that throws does not stop the repository")
        void whenPublishCallbackThrowsThenRepositoryGoesOn() {
            subscribeAndWait(repository, A);

            repository.put(B, Value.of(1), result -> {
                throw new IllegalStateException("Failure injected by the test.");
            });

            assertThat(putAndWait(repository, A, 1)).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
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
    @DisplayName("a full queue")
    class FullQueue {

        private static final AttributeAddress HELD = address("test.held");

        private final RecordingListener holding = holdingOn(HELD);
        private AttributeRepository     small;

        /**
         * Holds the worker in the listener on a change of HELD and then fills
         * the one place of the queue with a put of 1 at A.
         */
        @BeforeEach
        void fillQueue() {
            small = open(1, holding);
            subscribeAndWait(small, HELD, A, B);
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
        @DisplayName("publish without callback returns at once and the transaction never takes effect")
        void whenQueueFullAndNoCallbackThenReturnsAndNeverApplied() {
            assertThatCode(() -> small.put(B, Value.of(2))).doesNotThrowAnyException();

            holding.release();
            assertThat(subscribeAndWait(small, B)).isEqualTo(Map.of(B, ABSENT));
        }

        @Test
        @DisplayName("still accepts subscribe and unsubscribe")
        void whenQueueFullThenSubscribeAndUnsubscribeAccepted() {
            val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();

            small.subscribe(Set.of(C), answer::complete);
            small.unsubscribe(Set.of(C));
            holding.release();

            assertThat(answer).succeedsWithin(WAIT).isEqualTo(Map.of(C, ABSENT));
        }

        @Test
        @DisplayName("close applies what was accepted before, then reports every subscribed address unavailable")
        void whenClosedWithAcceptedTransactionThenAppliedBeforeLastChange() {
            small.close();
            holding.release();

            await().atMost(WAIT).until(() -> holding.valuesOf(A).size() == 2);
            assertThat(holding.valuesOf(A)).first().isEqualTo(present(1));
            assertThat(holding.valuesOf(A)).last().isInstanceOf(Unavailable.class);
        }

        @Test
        @DisplayName("after close a transaction is rejected as closed at once")
        void whenClosedWhileWorkerHeldThenPublishRejectedClosed() {
            small.close();
            val result = new AtomicReference<PublishResult>();

            small.put(B, Value.of(2), result::set);

            assertThat(result.get()).isEqualTo(new Rejected(CLOSED));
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

                await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(present(last)));
                val first = answer instanceof Present(NumberValue(var number)) ? number.longValueExact() + 1 : 1L;
                assertThat(listener.valuesOf(A)).containsExactlyElementsOf(
                        LongStream.rangeClosed(first, last).mapToObj(RepositoryTestSupport::present).toList());
            }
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
        @DisplayName("an answer callback that throws does not stop the repository")
        void whenAnswerCallbackThrowsThenRepositoryGoesOn() {
            repository.subscribe(Set.of(A), answer -> {
                throw new IllegalStateException("Failure injected by the test.");
            });

            putAndWait(repository, A, 1);

            assertThat(listener.valuesOf(A)).containsExactly(present(1));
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

            assertThat(listener.overlapped()).isFalse();
        }

        @Test
        @DisplayName("a listener that throws does not stop the repository")
        void whenListenerThrowsThenRepositoryGoesOn() {
            val failing    = failingOn(A);
            val withFailer = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, failing);
            subscribeAndWait(withFailer, A, B);

            putAndWait(withFailer, A, 1);
            putAndWait(withFailer, B, 2);

            assertThat(failing.valuesOf(B)).containsExactly(present(2));
        }

        /**
         * Each publisher puts the values 1 to VALUES_EACH at its own address
         * and waits for every result before the next put.
         */
        private List<AttributeAddress> publishConcurrently() {
            val addresses = new ArrayList<AttributeAddress>();
            for (var i = 0; i < PUBLISHERS; i++) {
                addresses.add(address("test.publisher" + i));
            }
            subscribeAndWait(repository, addresses.toArray(AttributeAddress[]::new));
            try (val publishers = Executors.newFixedThreadPool(PUBLISHERS)) {
                for (val publisherAddress : addresses) {
                    publishers.submit(() -> LongStream.rangeClosed(1, VALUES_EACH)
                            .forEach(n -> putAndWait(repository, publisherAddress, n)));
                }
            }
            return addresses;
        }
    }

    @Nested
    @DisplayName("time to live")
    class TimeToLiveOfValues {

        @Test
        @DisplayName("a value ends once its time to live has passed")
        void whenTimeToLivePassedThenAddressAbsent() {
            subscribeAndWait(repository, A);
            val before = System.nanoTime();

            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.absentSince(A) - before).isGreaterThanOrEqualTo(TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("putting an equal value again silently starts the time to live anew")
        void whenEqualValuePutAgainThenTimeToLiveRestarts() {
            subscribeAndWait(repository, A);
            repository.put(A, Value.of(1), new Limited(LONG_TIME_TO_LIVE));
            await().pollDelay(HALF_A_SECOND).atMost(WAIT).until(() -> true);
            val beforeSecondPut = System.nanoTime();

            repository.put(A, Value.of(1), new Limited(LONG_TIME_TO_LIVE));

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
            assertThat(listener.absentSince(A) - beforeSecondPut).isGreaterThanOrEqualTo(LONG_TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("a value put later without a limit is not ended by the time to live of the value before")
        void whenOtherValuePutThenOldTimeToLiveEndsNothing() {
            subscribeAndWait(repository, A);
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            putAndWait(repository, A, 2);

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
            repository.put(A, Value.of(1), new Limited(TIME_TO_LIVE));
            publishAndWait(repository, Transaction.of(new Remove(A)));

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
        @DisplayName("a subscription after close is answered at once on the caller with unavailable")
        void whenClosedThenSubscriptionAnsweredUnavailableOnCaller() {
            repository.close();
            val answer       = new AtomicReference<Map<AttributeAddress, AttributeValue>>();
            val answerThread = new AtomicReference<Thread>();

            repository.subscribe(Set.of(A, B), a -> {
                answer.set(a);
                answerThread.set(Thread.currentThread());
            });

            assertThat(answerThread.get()).isSameAs(Thread.currentThread());
            assertThat(answer.get()).containsOnlyKeys(A, B)
                    .allSatisfy((a, v) -> assertThat(v).isInstanceOf(Unavailable.class));
        }

        @Test
        @DisplayName("unsubscribing after close does nothing")
        void whenClosedThenUnsubscribeDoesNothing() {
            subscribeAndWait(repository, A);
            repository.close();

            assertThatCode(() -> repository.unsubscribe(Set.of(A))).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("closing twice has no further effect")
        void whenClosedTwiceThenSecondHasNoEffect() {
            subscribeAndWait(repository, A);
            repository.close();
            await().atMost(WAIT).until(() -> !listener.received().isEmpty());

            assertThatCode(repository::close).doesNotThrowAnyException();
            await().pollDelay(HALF_A_SECOND).atMost(WAIT).until(() -> true);
            assertThat(listener.received()).hasSize(1);
        }
    }
}
