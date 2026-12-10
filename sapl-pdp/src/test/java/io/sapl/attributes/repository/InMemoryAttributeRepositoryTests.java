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
import static io.sapl.attributes.repository.AttributeFilter.ALL;
import static io.sapl.attributes.repository.AttributeOperation.Put.MAX_MEMBER_NAME_LENGTH;
import static io.sapl.attributes.repository.AttributeOperation.Put.MAX_TEXT_LENGTH;
import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.FailingNumber.failingValue;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.RecordingListener.failingOn;
import static io.sapl.attributes.repository.RecordingListener.holdingOn;
import static io.sapl.attributes.repository.RecordingListener.recording;
import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.B;
import static io.sapl.attributes.repository.RepositoryTestSupport.C;
import static io.sapl.attributes.repository.RepositoryTestSupport.DEEPER_THAN_A_STACK;
import static io.sapl.attributes.repository.RepositoryTestSupport.HELD;
import static io.sapl.attributes.repository.RepositoryTestSupport.OTHER_PDP_ID;
import static io.sapl.attributes.repository.RepositoryTestSupport.PDP_ID;
import static io.sapl.attributes.repository.RepositoryTestSupport.WAIT;
import static io.sapl.attributes.repository.RepositoryTestSupport.address;
import static io.sapl.attributes.repository.RepositoryTestSupport.nested;
import static io.sapl.attributes.repository.RepositoryTestSupport.present;
import static io.sapl.attributes.repository.RepositoryTestSupport.publishAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.putAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.removeAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.subscribeAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.Serial;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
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

import io.sapl.api.SaplVersion;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RecordingListener.Received;
import io.sapl.attributes.repository.TimeToLive.Limited;
import lombok.SneakyThrows;
import lombok.val;

/**
 * The guarantees of the in-memory attribute repository, one group per concern.
 * Where timing matters, a test holds the worker in the listener on a change of
 * {@code HELD}, queues what it needs and then releases the worker, so that
 * the outcome does not depend on how fast the test thread runs.
 */
@DisplayName("InMemoryAttributeRepository")
class InMemoryAttributeRepositoryTests {

    private static final Duration TIME_TO_LIVE      = Duration.ofSeconds(1);
    private static final Duration LONG_TIME_TO_LIVE = Duration.ofSeconds(10);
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

    private AttributeRepository openWithValueLimit(int maxValueBytes) {
        val opening = new InMemoryAttributeRepository(1, maxValueBytes);
        opened.add(opening);
        return opening;
    }

    /** Holds the worker in the listener until {@link RecordingListener#release()}. */
    private void holdWorker() {
        subscribeAndWait(repository, HELD);
        repository.put(PDP_ID, HELD, Value.of(1));
        listener.awaitHeld();
    }

    /** Waits until the time to live of a fresh value at C has passed. */
    private void letTimeToLivePass() {
        subscribeAndWait(repository, C);
        repository.put(PDP_ID, C, Value.of(1), new Limited(TIME_TO_LIVE));
        await().atMost(WAIT).until(() -> listener.valuesOf(C).contains(ABSENT));
    }

    /**
     * Waits until the repository has stopped: a subscription is then answered
     * at once on the caller. Returns that answer.
     */
    private static Map<AttributeAddress, AttributeValue> awaitStopped(AttributeRepository stopping) {
        val answeredOnCaller = new AtomicReference<Map<AttributeAddress, AttributeValue>>();
        await().atMost(WAIT).until(() -> {
            val caller = Thread.currentThread();
            val answer = new AtomicReference<Map<AttributeAddress, AttributeValue>>();
            val thread = new AtomicReference<Thread>();
            stopping.subscribe(PDP_ID, Set.of(A, B), a -> {
                thread.set(Thread.currentThread());
                answer.set(a);
            });
            answeredOnCaller.set(answer.get());
            return thread.get() == caller;
        });
        return answeredOnCaller.get();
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

            repository.put(PDP_ID, A, Value.of(1),
                    result -> changesSeenByCallback.complete(listener.received().size()));

            assertThat(changesSeenByCallback).succeedsWithin(WAIT).isEqualTo(1);
        }

        @Test
        @DisplayName("every publish gets exactly one result and every subscription exactly one answer")
        void whenPublishedAndSubscribedThenEachToldExactlyOnce() {
            val results = Stream.generate(AtomicInteger::new).limit(10).toList();
            val answers = Stream.generate(AtomicInteger::new).limit(10).toList();

            for (var i = 0; i < 10; i++) {
                val result = results.get(i);
                val answer = answers.get(i);
                repository.put(PDP_ID, A, Value.of(i), r -> result.incrementAndGet());
                repository.subscribe(PDP_ID, Set.of(A, B), a -> answer.incrementAndGet());
            }
            putAndWait(repository, C, 1);
            pause();

            assertThat(results).allSatisfy(count -> assertThat(count).hasValue(1));
            assertThat(answers).allSatisfy(count -> assertThat(count).hasValue(1));
        }

        @ValueSource(ints = { 1, DEEPER_THAN_A_STACK })
        @ParameterizedTest(name = "{0} levels beyond the limit")
        @DisplayName("a put whose value is nested deeper than a value on a wire is refused at the attempt and changes nothing")
        void whenPutValueNestedBeyondLimitThenRefusedAtAttemptAndNothingChanged(int levelsBeyond) {
            val beyond = nested(MAX_DEPTH + levelsBeyond);

            assertThatThrownBy(() -> repository.put(PDP_ID, A, beyond, result -> {}))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(Put.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH));
            assertThat(((AttributeRepositoryReader) repository).get(PDP_ID, A)).isEqualTo(ABSENT);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("putsBeyondTextLimits")
        @DisplayName("a put with a text or a member name longer than a repository reads back is refused at the attempt and changes nothing")
        void whenPutHoldsTextBeyondReadLimitThenRefusedAtAttemptAndNothingChanged(String description,
                AttributeAddress address, Value value) {
            assertThatThrownBy(() -> repository.put(PDP_ID, address, value, result -> {}))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(Put.ERROR_TEXT_TOO_LONG.formatted(MAX_TEXT_LENGTH, MAX_MEMBER_NAME_LENGTH));
            assertThat(((AttributeRepositoryReader) repository).get(PDP_ID, address)).isEqualTo(ABSENT);
        }

        static Stream<Arguments> putsBeyondTextLimits() {
            val longText = "a".repeat(MAX_TEXT_LENGTH + 1);
            val longName = "n".repeat(MAX_MEMBER_NAME_LENGTH + 1);
            return Stream.of(arguments("a text of the value", A, Value.of(longText)),
                    arguments("a text in an array of the value", A, Value.ofArray(Value.of(longText))),
                    arguments("a member name of the value", A, Value.ofObject(Map.of(longName, Value.of(1)))),
                    arguments("a text of the entity", new AttributeAddress(Value.of(longText), "test.a", List.of()),
                            Value.of(1)),
                    arguments("a member name of an argument", new AttributeAddress(null, "test.a",
                            List.of(Value.ofObject(Map.of(longName, Value.of(1))))), Value.of(1)));
        }

        @Test
        @DisplayName("a put with texts and member names as long as a repository reads back is applied and read, if the value limit lets it in")
        void whenPutHoldsTextsAtReadLimitThenAppliedAndRead() {
            val value   = Value
                    .ofObject(Map.of("n".repeat(MAX_MEMBER_NAME_LENGTH), Value.of("a".repeat(MAX_TEXT_LENGTH))));
            val address = new AttributeAddress(value, "test.long", List.of(value));
            val roomy   = new InMemoryAttributeRepository(InMemoryAttributeRepository.DEFAULT_CAPACITY,
                    Integer.MAX_VALUE);
            opened.add(roomy);
            roomy.registerListener(recording());
            subscribeAndWait(roomy, address);

            val put = publishAndWait(roomy, Transaction.of(PDP_ID, new Put(address, value)));

            assertThat(put).isEqualTo(APPLIED);
            assertThat(roomy.get(PDP_ID, address)).isEqualTo(new Present(value));
        }

        @Test
        @DisplayName("an address and a value nested to the limit are put, compared with an equal value and read")
        void whenAddressAndValueNestedToLimitThenPutComparedAndRead() {
            val address = new AttributeAddress(nested(MAX_DEPTH), "test.nested", List.of(nested(MAX_DEPTH)));
            val equal   = new AttributeAddress(nested(MAX_DEPTH), "test.nested", List.of(nested(MAX_DEPTH)));
            subscribeAndWait(repository, address);
            publishAndWait(repository, Transaction.of(PDP_ID, new Put(address, nested(MAX_DEPTH))));

            val putAgain = publishAndWait(repository, Transaction.of(PDP_ID, new Put(equal, nested(MAX_DEPTH))));

            assertThat(putAgain).isEqualTo(APPLIED);
            assertThat(((AttributeRepositoryReader) repository).get(PDP_ID, equal))
                    .isEqualTo(new Present(nested(MAX_DEPTH)));
        }

        @Test
        @DisplayName("removing a value makes the address absent")
        void whenValueRemovedThenAddressAbsent() {
            subscribeAndWait(repository, A);
            putAndWait(repository, A, 1);

            val result = publishAndWait(repository, Transaction.of(PDP_ID, new Remove(A)));

            assertThat(result).isEqualTo(APPLIED);
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
        }

        @Test
        @DisplayName("all operations of a transaction are reported in one change")
        void whenTransactionChangesSeveralAddressesThenOneChange() {
            subscribeAndWait(repository, A, B);

            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1)), new Put(B, Value.of(2))));

            assertThat(listener.received()).singleElement()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, present(1), B, present(2))));
        }

        static Stream<Arguments> transactionsAndTheirNetChange() {
            return Stream.of(
                    arguments("a later put on the same address wins",
                            Transaction.of(PDP_ID, new Put(A, Value.of(1)), new Put(A, Value.of(2))),
                            List.of(Map.of(A, present(2)))),
                    arguments("a put removed in the same transaction changes nothing",
                            Transaction.of(PDP_ID, new Put(A, Value.of(1)), new Remove(A)), List.of()),
                    arguments("removing an absent value changes nothing", Transaction.of(PDP_ID, new Remove(A)),
                            List.of()),
                    arguments("an empty transaction changes nothing", Transaction.of(PDP_ID), List.of()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("transactionsAndTheirNetChange")
        @DisplayName("only the net change of a transaction is reported")
        void whenTransactionAppliedThenOnlyNetChangeReported(String scenario, Transaction transaction,
                List<Map<AttributeAddress, AttributeValue>> expectedChanges) {
            subscribeAndWait(repository, A);

            val result = publishAndWait(repository, transaction);

            assertThat(result).isEqualTo(APPLIED);
            assertThat(listener.received()).extracting(Received::changes).isEqualTo(expectedChanges);
        }

        static Stream<Arguments> callsWithNull() {
            final Consumer<Map<AttributeAddress, AttributeValue>> ignoreAnswer = answer -> {};
            return Stream.of(
                    arguments("publish without transaction", (Consumer<AttributeRepository>) r -> r.publish(null)),
                    arguments("publish without callback",
                            (Consumer<AttributeRepository>) r -> r.publish(Transaction.of(PDP_ID), null)),
                    arguments("put without PDP id", (Consumer<AttributeRepository>) r -> r.put(null, A, Value.of(1))),
                    arguments("put without address",
                            (Consumer<AttributeRepository>) r -> r.put(PDP_ID, null, Value.of(1))),
                    arguments("put without value", (Consumer<AttributeRepository>) r -> r.put(PDP_ID, A, null)),
                    arguments("put without time to live",
                            (Consumer<AttributeRepository>) r -> r.put(PDP_ID, A, Value.of(1), (TimeToLive) null)),
                    arguments("put without callback",
                            (Consumer<AttributeRepository>) r -> r.put(PDP_ID, A, Value.of(1),
                                    (Consumer<PublishResult>) null)),
                    arguments("remove without address",
                            (Consumer<AttributeRepository>) r -> r.remove(PDP_ID, (AttributeAddress) null)),
                    arguments("remove without callback",
                            (Consumer<AttributeRepository>) r -> r.remove(PDP_ID, A, null)),
                    arguments("subscribe without PDP id",
                            (Consumer<AttributeRepository>) r -> r.subscribe(null, Set.of(A), ignoreAnswer)),
                    arguments("unsubscribe without PDP id",
                            (Consumer<AttributeRepository>) r -> r.unsubscribe(null, Set.of(A))),
                    arguments("subscribe without addresses",
                            (Consumer<AttributeRepository>) r -> r.subscribe(PDP_ID, null, ignoreAnswer)),
                    arguments("subscribe without answer",
                            (Consumer<AttributeRepository>) r -> r.subscribe(PDP_ID, Set.of(A), null)),
                    arguments("unsubscribe without addresses",
                            (Consumer<AttributeRepository>) r -> r.unsubscribe(PDP_ID, null)),
                    arguments("register without listener",
                            (Consumer<AttributeRepository>) r -> r.registerListener(null)));
        }

        @MethodSource("callsWithNull")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a null argument is a programming error")
        void whenArgumentNullThenThrows(String call, Consumer<AttributeRepository> invocation) {
            val fresh = new InMemoryAttributeRepository();
            opened.add(fresh);

            assertThatThrownBy(() -> invocation.accept(fresh)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("the value limit")
    class TheValueLimit {

        private static final int SMALL_MAX_VALUE_BYTES = 64;

        @MethodSource("valueLimits")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a value whose text has as many bytes as the value limit is applied, and a transaction with a value of a byte more is rejected as too large and changes nothing")
        void whenValueOneByteOverLimitThenTransactionRejectedAsTooLargeAndNothingChanged(String limit,
                Supplier<AttributeRepository> opening, int maxValueBytes) {
            val limited = opening.get();
            opened.add(limited);
            limited.registerListener(recording());
            // The text of a text value is its tag, two quotes and the text.
            val atLimit = Value.of("x".repeat(maxValueBytes - 3));
            // The same number of characters, but one of two bytes in UTF-8.
            val overLimit = Value.of("\u00e4" + "x".repeat(maxValueBytes - 4));

            assertThat(List.of(publishAndWait(limited, Transaction.of(PDP_ID, new Put(A, atLimit))),
                    publishAndWait(limited, Transaction.of(PDP_ID, new Put(C, Value.of(1)), new Put(B, overLimit)))))
                    .containsExactly(APPLIED, new ValueTooLarge(maxValueBytes));
            assertThat(subscribeAndWait(limited, A, B, C))
                    .isEqualTo(Map.of(A, new Present(atLimit), B, ABSENT, C, ABSENT));
        }

        static Stream<Arguments> valueLimits() {
            return Stream.of(
                    arguments("the value limit given to a repository",
                            (Supplier<AttributeRepository>) () -> new InMemoryAttributeRepository(
                                    InMemoryAttributeRepository.DEFAULT_CAPACITY, SMALL_MAX_VALUE_BYTES),
                            SMALL_MAX_VALUE_BYTES),
                    arguments("the default value limit of a repository that is given none",
                            (Supplier<AttributeRepository>) InMemoryAttributeRepository::new,
                            AttributeRepository.DEFAULT_MAX_VALUE_BYTES));
        }

        @ValueSource(ints = { 0, -1 })
        @ParameterizedTest(name = "a value limit of {0}")
        @DisplayName("a value limit of less than one is a programming error")
        void whenValueLimitLessThanOneThenThrows(int maxValueBytes) {
            assertThatThrownBy(() -> openWithValueLimit(maxValueBytes)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(
                            InMemoryAttributeRepository.ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(maxValueBytes));
        }
    }

    @Nested
    @DisplayName("foreign code on the worker")
    class ForeignCode {

        @Test
        @DisplayName("a transaction whose effect fails to be worked out on the worker changes nothing, is rejected as refused, and the next one applies")
        void whenWorkingOutTheEffectFailsOnWorkerThenNothingChangedRejectedAsRefusedAndNextApplied() {
            subscribeAndWait(repository, A);
            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1))));
            // Comparing the new value at A with the one before fails.
            val failing = Transaction.of(PDP_ID, new Put(B, Value.of(2)), new Put(A, failingValue()));

            val refused   = publishAndWait(repository, failing);
            val unchanged = ((AttributeRepositoryReader) repository).get(PDP_ID, B);
            val next      = publishAndWait(repository, Transaction.of(PDP_ID, new Put(B, Value.of(3))));

            assertThat(List.of(refused, unchanged, next)).containsExactly(new Rejected(REFUSED), ABSENT, APPLIED);
        }

        /** Ways a callback or the listener can misbehave. */
        static Stream<Arguments> misbehaviours() {
            return Stream.of(arguments("throws a runtime exception", (Runnable) () -> {
                throw new IllegalStateException("Failure injected by the test.");
            }), arguments("throws an error", (Runnable) () -> {
                throw new AssertionError("Failure injected by the test.");
            }), arguments("throws a checked exception", (Runnable) InMemoryAttributeRepositoryTests::throwChecked),
                    arguments("throws an exception whose message cannot be read", (Runnable) () -> {
                        throw new MessageFailingException();
                    }),
                    arguments("leaves the interrupt flag set", (Runnable) () -> Thread.currentThread().interrupt()));
        }

        @MethodSource("misbehaviours")
        @ParameterizedTest(name = "a publish callback that {0}")
        @DisplayName("a misbehaving publish callback does not stop the repository")
        void whenPublishCallbackMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            val runs = new AtomicInteger();
            subscribeAndWait(repository, A);

            repository.put(PDP_ID, B, Value.of(1), result -> counted(runs, failure));

            assertThat(putAndWait(repository, A, 1)).isEqualTo(APPLIED);
            assertThat(runs).hasValue(1);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @MethodSource("misbehaviours")
        @ParameterizedTest(name = "an answer callback that {0}")
        @DisplayName("a misbehaving answer callback does not stop the repository")
        void whenAnswerCallbackMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            val runs = new AtomicInteger();

            repository.subscribe(PDP_ID, Set.of(A), answer -> counted(runs, failure));

            assertThat(putAndWait(repository, A, 1)).isEqualTo(APPLIED);
            assertThat(runs).hasValue(1);
            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }

        @MethodSource("misbehaviours")
        @ParameterizedTest(name = "a listener that {0}")
        @DisplayName("a misbehaving listener does not stop the repository and the publisher still gets its result")
        void whenListenerMisbehavesThenRepositoryGoesOn(String misbehaviour, Runnable failure) {
            val runs       = new AtomicInteger();
            val failing    = failingOn(A, () -> counted(runs, failure));
            val withFailer = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, failing);
            subscribeAndWait(withFailer, A, B);

            val resultOfFailingChange = putAndWait(withFailer, A, 1);
            putAndWait(withFailer, B, 2);

            assertThat(resultOfFailingChange).isEqualTo(APPLIED);
            assertThat(runs).hasValue(1);
            assertThat(failing.valuesOf(B)).containsExactly(present(2));
        }

        @MethodSource("misbehaviours")
        @ParameterizedTest(name = "a rejection callback that {0}")
        @DisplayName("a misbehaving callback told on the caller does not escape publish and leaves no interrupt behind")
        void whenCallbackOnCallerMisbehavesThenPublishDoesNotThrow(String misbehaviour, Runnable failure) {
            val runs = new AtomicInteger();
            repository.close();

            assertThatCode(() -> repository.put(PDP_ID, A, Value.of(1), result -> counted(runs, failure)))
                    .doesNotThrowAnyException();
            val callerLeftInterrupted = Thread.interrupted();

            assertThat(runs).hasValue(1);
            assertThat(callerLeftInterrupted).isFalse();
        }

        @MethodSource("callbacksOnInterruptedCaller")
        @ParameterizedTest(name = "a callback that {0}")
        @DisplayName("an interrupt the caller had set before is kept when a result is told on the caller")
        void whenCallerInterruptedBeforeThenFlagKept(String behaviour, Consumer<PublishResult> callback) {
            repository.close();
            Thread.currentThread().interrupt();

            repository.put(PDP_ID, A, Value.of(1), callback);

            assertThat(Thread.interrupted()).isTrue();
        }

        static Stream<Arguments> callbacksOnInterruptedCaller() {
            return Stream.of(arguments("does nothing", (Consumer<PublishResult>) result -> {}),
                    arguments("clears the interrupt flag", (Consumer<PublishResult>) result -> Thread.interrupted()));
        }

        @Test
        @DisplayName("an interrupt the listener leaves set is not seen by the publish callback of the same transaction")
        void whenListenerLeavesInterruptThenPublishCallbackDoesNotSeeIt() {
            val interrupting = failingOn(A, () -> Thread.currentThread().interrupt());
            val withFailer   = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, interrupting);
            subscribeAndWait(withFailer, A);
            val callbackSawInterrupt = new CompletableFuture<Boolean>();

            withFailer.put(PDP_ID, A, Value.of(1),
                    result -> callbackSawInterrupt.complete(Thread.currentThread().isInterrupted()));

            assertThat(callbackSawInterrupt).succeedsWithin(WAIT).isEqualTo(false);
        }

        private static void counted(AtomicInteger runs, Runnable failure) {
            runs.incrementAndGet();
            failure.run();
        }
    }

    @SneakyThrows
    private static void throwChecked() {
        throw new IOException("Failure injected by the test.");
    }

    /**
     * An exception whose message cannot be read. The repository logs it
     * without reading the message.
     */
    private static final class MessageFailingException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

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
            small.put(PDP_ID, HELD, Value.of(1));
            holding.awaitHeld();
            small.put(PDP_ID, A, Value.of(1));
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

            small.put(PDP_ID, B, Value.of(2), r -> {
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
            small.put(PDP_ID, B, Value.of(2));

            assertThat(holding.isHeld()).isTrue();
            holding.release();
            assertThat(subscribeAndWait(small, B)).isEqualTo(Map.of(B, ABSENT));
        }

        @Test
        @DisplayName("still accepts subscribe and unsubscribe, and both take effect and count")
        void whenQueueFullThenSubscribeAndUnsubscribeTakeEffect() {
            val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();

            small.subscribe(PDP_ID, Set.of(B), answer::complete);
            small.unsubscribe(PDP_ID, Set.of(C));
            holding.release();

            assertThat(answer).succeedsWithin(WAIT).isEqualTo(Map.of(B, ABSENT));
            small.unsubscribe(PDP_ID, Set.of(B));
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

            small.put(PDP_ID, B, Value.of(2), result::set);

            assertThat(result.get()).isEqualTo(new Rejected(CLOSED));
        }

        @Test
        @DisplayName("a subscription after close is answered in order, after the changes accepted before close")
        void whenSubscribedAfterCloseWhileWorkerBusyThenAnswerKeepsItsPlace() {
            small.close();
            val answer              = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
            val changesBeforeAnswer = new AtomicReference<List<AttributeValue>>();

            small.subscribe(PDP_ID, Set.of(A), a -> {
                changesBeforeAnswer.set(holding.valuesOf(A));
                answer.complete(a);
            });

            assertThat(answer).isNotDone();
            holding.release();
            assertThat(answer).succeedsWithin(WAIT)
                    .satisfies(a -> assertThat(a.get(A)).isInstanceOf(Unavailable.class));
            assertThat(changesBeforeAnswer.get()).hasSize(2).last().isInstanceOf(Unavailable.class);
        }

        @Test
        @DisplayName("a subscription after close made while an answer is told keeps its place behind those waiting")
        void whenSubscribedWhileAnswerToldAfterCloseThenOrderKept() {
            small.close();
            val answered = new ConcurrentLinkedQueue<String>();

            small.subscribe(PDP_ID, Set.of(A), a -> {
                answered.add("first");
                small.subscribe(PDP_ID, Set.of(A), later -> answered.add("third"));
            });
            small.subscribe(PDP_ID, Set.of(B), b -> answered.add("second"));
            holding.release();

            await().atMost(WAIT).until(() -> answered.size() == 3);
            assertThat(answered).containsExactly("first", "second", "third");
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
        @DisplayName("an address nested deeper than a stack reaches is refused before it is subscribed, and the next subscription is answered")
        void whenAddressNestedDeeperThanStackThenRefusedBeforeSubscribedAndNextAnswered() {
            val deep = nested(DEEPER_THAN_A_STACK);

            assertThatThrownBy(() -> new AttributeAddress(deep, "test.nested", List.of()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(AttributeAddress.ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH));
            assertThat(subscribeAndWait(repository, A)).isEqualTo(Map.of(A, ABSENT));
        }

        @Test
        @DisplayName("answer and later changes form the gapless sequence of values without duplicates")
        void whenSubscribedDuringPublishingThenAnswerAndChangesAreGapless() {
            val last     = present(500);
            val timeline = new ConcurrentLinkedQueue<Told>();
            val watched  = open(InMemoryAttributeRepository.DEFAULT_CAPACITY, (pdpId, changes) -> {
                             val change = changes.get(A);
                             if (change != null) {
                                 timeline.add(new Told(false, change));
                             }
                         });
            try (val publisher = Executors.newSingleThreadExecutor()) {
                publisher
                        .submit(() -> LongStream.rangeClosed(1, 500).forEach(n -> watched.put(PDP_ID, A, Value.of(n))));

                watched.subscribe(PDP_ID, Set.of(A), answer -> timeline.add(new Told(true, answer.get(A))));

                await().atMost(WAIT).until(() -> timeline.stream().anyMatch(told -> told.value().equals(last)));
                val told = List.copyOf(timeline);
                assertThat(told).satisfies(t -> assertThat(t.getFirst().isAnswer()).isTrue()).map(Told::value)
                        .containsExactlyElementsOf(sequenceFrom(told.getFirst().value(), 500));
            }
        }

        /** One value at A in the order the repository told it, by the answer or by a change. */
        private record Told(boolean isAnswer, AttributeValue value) {}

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

        @ValueSource(ints = { 1, 2 })
        @ParameterizedTest(name = "unsubscribed {0} of 2 times")
        @DisplayName("an address stays subscribed until unsubscribed as often as subscribed")
        void whenUnsubscribedThenReportedOnlyWhileSubscriptionsRemain(int unsubscriptions) {
            subscribeAndWait(repository, A);
            subscribeAndWait(repository, A);
            for (var i = 0; i < unsubscriptions; i++) {
                repository.unsubscribe(PDP_ID, Set.of(A));
            }

            putAndWait(repository, A, 1);

            assertThat(listener.received()).hasSize(unsubscriptions == 1 ? 1 : 0);
        }

        static Stream<Arguments> subscriptionCalls() {
            return Stream.of(
                    arguments("subscribe",
                            (Consumer<AttributeRepository>) r -> r.subscribe(PDP_ID, Set.of(A), answer -> {})),
                    arguments("unsubscribe", (Consumer<AttributeRepository>) r -> r.unsubscribe(PDP_ID, Set.of(A))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("subscriptionCalls")
        @DisplayName("without a registered listener is a programming error")
        void whenNoListenerThenThrows(String call, Consumer<AttributeRepository> invocation) {
            val withoutListener = new InMemoryAttributeRepository();
            opened.add(withoutListener);

            assertThatThrownBy(() -> invocation.accept(withoutListener)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RepositoryCallbacks.ERROR_NO_LISTENER);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("subscriptionCallsWithInvalidPdpId")
        @DisplayName("a PDP id the configuration would reject is a programming error")
        void whenPdpIdInvalidThenThrows(String call, Consumer<AttributeRepository> invocation) {
            assertThatThrownBy(() -> invocation.accept(repository)).isInstanceOf(IllegalArgumentException.class);
        }

        static Stream<Arguments> subscriptionCallsWithInvalidPdpId() {
            return Stream.of(
                    arguments("subscribe",
                            (Consumer<AttributeRepository>) r -> r.subscribe("a:b", Set.of(A), answer -> {})),
                    arguments("unsubscribe", (Consumer<AttributeRepository>) r -> r.unsubscribe("a:b", Set.of(A))));
        }

        @Test
        @DisplayName("a second listener is a programming error")
        void whenSecondListenerRegisteredThenThrows() {
            val second = recording();

            assertThatThrownBy(() -> repository.registerListener(second)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(RepositoryCallbacks.ERROR_LISTENER_ALREADY_REGISTERED);
        }

        @Test
        @DisplayName("unsubscribing an address never subscribed has no effect")
        void whenUnsubscribedWithoutSubscriptionThenNoEffect() {
            repository.unsubscribe(PDP_ID, Set.of(A));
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
            assertThat(listener.received()).singleElement()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, present(1))));
        }

        @Test
        @DisplayName("a change contains only subscribed addresses")
        void whenTransactionChangesUnsubscribedAddressThenItIsLeftOut() {
            subscribeAndWait(repository, A);

            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1)), new Put(B, Value.of(2))));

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

            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1)), new Put(B, Value.of(2))));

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
                            .forEach(n -> repository.put(PDP_ID, publisherAddress, Value.of(n), results::add)));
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
            repository.put(PDP_ID, A, Value.of(1), new Limited(TIME_TO_LIVE));
            await().pollDelay(TIME_TO_LIVE).atMost(WAIT).until(() -> true);
            val beforeEffect = System.nanoTime();

            listener.release();

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
            assertThat(listener.absentSince(A) - beforeEffect).isGreaterThanOrEqualTo(TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("putting an equal value again silently starts its time to live anew from that put")
        void whenEqualValuePutAgainThenTimeToLiveRestarts() {
            subscribeAndWait(repository, A);
            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1), new Limited(LONG_TIME_TO_LIVE))));
            pause();
            val beforeSecondPut = System.nanoTime();

            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1), new Limited(TIME_TO_LIVE))));

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.valuesOf(A)).containsExactly(present(1), ABSENT);
            assertThat(listener.absentSince(A) - beforeSecondPut).isGreaterThanOrEqualTo(TIME_TO_LIVE.toNanos());
        }

        @Test
        @DisplayName("a value put later without a limit is not ended by the time to live of the value before")
        void whenOtherValuePutThenOldTimeToLiveEndsNothing() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(PDP_ID, A, Value.of(1), new Limited(TIME_TO_LIVE));
            repository.put(PDP_ID, A, Value.of(2));
            listener.release();

            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1), present(2));
        }

        @Test
        @DisplayName("a later put without a limit in the same transaction decides the time to live")
        void whenLaterPutInSameTransactionUnlimitedThenValueStays() {
            subscribeAndWait(repository, A);

            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1), new Limited(TIME_TO_LIVE)),
                    new Put(A, Value.of(2))));
            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(2));
        }

        @Test
        @DisplayName("a value removed before its time to live passed is not reported absent again")
        void whenRemovedBeforeTimeToLiveThenNoSecondAbsent() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.put(PDP_ID, A, Value.of(1), new Limited(TIME_TO_LIVE));
            repository.remove(PDP_ID, A);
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
                    Transaction.of(PDP_ID, new Put(A, Value.of(1), limited), new Put(B, Value.of(2), limited)));

            await().atMost(WAIT).until(() -> listener.valuesOf(A).contains(ABSENT));
            assertThat(listener.received()).last()
                    .satisfies(r -> assertThat(r.changes()).isEqualTo(Map.of(A, ABSENT, B, ABSENT)));
        }

        @Test
        @DisplayName("the longest time to live does not end a value early, beside a short one")
        void whenLongestTimeToLiveThenValueStays() {
            subscribeAndWait(repository, A);

            publishAndWait(repository,
                    Transaction.of(PDP_ID, new Put(A, Value.of(1), new Limited(TimeToLive.Limited.MAX))));
            letTimeToLivePass();

            assertThat(listener.valuesOf(A)).containsExactly(present(1));
        }
    }

    @Nested
    @DisplayName("closing")
    class Closing {

        @Test
        @DisplayName("a repository whose refusal of a waiting subscription fails on the worker still stops, so that a read after it is answered")
        void whenRefusingAWaitingJobFailsOnWorkerThenReadAfterItIsStillAnswered() {
            // One element, so that handing it over hashes nothing before the worker does.
            val failingToHash = Set.of(new AttributeAddress(failingValue(), "test.failing", List.of()));
            holdWorker();
            repository.close();
            repository.subscribe(PDP_ID, failingToHash, answer -> {});
            listener.release();

            val read = CompletableFuture.supplyAsync(() -> ((AttributeRepositoryReader) repository).get(PDP_ID, A),
                    Thread::startVirtualThread);

            assertThat(read).succeedsWithin(WAIT).isInstanceOf(Unavailable.class);
        }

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

            assertThat(publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1)))))
                    .isEqualTo(new Rejected(CLOSED));
        }

        @Test
        @DisplayName("once the repository has stopped, a subscription is answered at once on the caller with unavailable")
        void whenStoppedThenSubscriptionAnsweredUnavailableOnCaller() {
            repository.close();

            val answer = awaitStopped(repository);

            assertThat(answer).containsOnlyKeys(A, B)
                    .allSatisfy((a, v) -> assertThat(v).isInstanceOf(Unavailable.class));
        }

        @Test
        @DisplayName("unsubscribing after close does not take the address out of the last change")
        void whenUnsubscribedAfterCloseThenLastChangeStillHasAddress() {
            subscribeAndWait(repository, A);
            holdWorker();
            repository.close();

            repository.unsubscribe(PDP_ID, Set.of(A));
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
            awaitStopped(repository);
            assertThat(listener.received()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("two PDP ids with the same address")
    class TwoPdpIdsWithTheSameAddress {

        private AttributeRepositoryReader reader() {
            return (AttributeRepositoryReader) repository;
        }

        @Test
        @DisplayName("a value written under one PDP id is absent under the other, when read and when subscribed")
        void whenWrittenUnderOnePdpIdThenAbsentUnderTheOther() {
            putAndWait(repository, PDP_ID, A, 1);

            assertThat(List.of(reader().get(PDP_ID, A), reader().get(OTHER_PDP_ID, A))).containsExactly(present(1),
                    ABSENT);
            assertThat(subscribeAndWait(repository, OTHER_PDP_ID, A)).isEqualTo(Map.of(A, ABSENT));
        }

        @Test
        @DisplayName("each PDP id holds its own value and is told its own change")
        void whenWrittenUnderBothPdpIdsThenEachIsToldItsOwnChange() {
            subscribeAndWait(repository, PDP_ID, A);
            subscribeAndWait(repository, OTHER_PDP_ID, A);

            putAndWait(repository, PDP_ID, A, 1);
            putAndWait(repository, OTHER_PDP_ID, A, 2);

            assertThat(listener.received()).extracting(Received::pdpId, Received::changes)
                    .containsExactly(tuple(PDP_ID, Map.of(A, present(1))), tuple(OTHER_PDP_ID, Map.of(A, present(2))));
            assertThat(List.of(reader().get(PDP_ID, A), reader().get(OTHER_PDP_ID, A))).containsExactly(present(1),
                    present(2));
        }

        @Test
        @DisplayName("a subscription under one PDP id is told nothing of a change under the other")
        void whenSubscribedUnderOnePdpIdThenChangeUnderTheOtherIsNotTold() {
            subscribeAndWait(repository, PDP_ID, A);

            putAndWait(repository, OTHER_PDP_ID, A, 2);

            assertThat(listener.received()).isEmpty();
        }

        @Test
        @DisplayName("removing under one PDP id leaves the value of the other and tells it nothing")
        void whenRemovedUnderOnePdpIdThenValueOfTheOtherStays() {
            subscribeAndWait(repository, PDP_ID, A);
            subscribeAndWait(repository, OTHER_PDP_ID, A);
            putAndWait(repository, PDP_ID, A, 1);
            putAndWait(repository, OTHER_PDP_ID, A, 2);

            removeAndWait(repository, PDP_ID, A);

            assertThat(List.of(reader().get(PDP_ID, A), reader().get(OTHER_PDP_ID, A))).containsExactly(ABSENT,
                    present(2));
            assertThat(List.of(listener.valuesOf(PDP_ID, A), listener.valuesOf(OTHER_PDP_ID, A)))
                    .containsExactly(List.of(present(1), ABSENT), List.of(present(2)));
        }

        @Test
        @DisplayName("unsubscribing under one PDP id leaves the subscription of the other")
        void whenUnsubscribedUnderOnePdpIdThenTheOtherStaysSubscribed() {
            subscribeAndWait(repository, PDP_ID, A);
            subscribeAndWait(repository, OTHER_PDP_ID, A);

            repository.unsubscribe(PDP_ID, Set.of(A));
            putAndWait(repository, PDP_ID, A, 1);
            putAndWait(repository, OTHER_PDP_ID, A, 2);

            assertThat(listener.received()).extracting(Received::pdpId, Received::changes)
                    .containsExactly(tuple(OTHER_PDP_ID, Map.of(A, present(2))));
        }

        @Test
        @DisplayName("the end of a time to live under one PDP id leaves the value of the other")
        void whenTimeToLiveEndsUnderOnePdpIdThenValueOfTheOtherStays() {
            subscribeAndWait(repository, PDP_ID, A);
            subscribeAndWait(repository, OTHER_PDP_ID, A);
            publishAndWait(repository, Transaction.of(PDP_ID, new Put(A, Value.of(1), new Limited(TIME_TO_LIVE))));
            putAndWait(repository, OTHER_PDP_ID, A, 2);

            await().atMost(WAIT).until(() -> listener.valuesOf(PDP_ID, A).contains(ABSENT));

            assertThat(reader().get(OTHER_PDP_ID, A)).isEqualTo(present(2));
            assertThat(listener.valuesOf(OTHER_PDP_ID, A)).containsExactly(present(2));
        }

        @Test
        @DisplayName("close tells each PDP id its own subscribed addresses unavailable")
        void whenClosedThenEachPdpIdIsToldItsOwnAddressesUnavailable() {
            subscribeAndWait(repository, PDP_ID, A);
            subscribeAndWait(repository, OTHER_PDP_ID, B);

            repository.close();

            await().atMost(WAIT).until(() -> listener.received().size() == 2);
            assertThat(List.of(listener.changesOf(PDP_ID), listener.changesOf(OTHER_PDP_ID))).allSatisfy(
                    changes -> assertThat(changes).singleElement().satisfies(change -> assertThat(change).hasSize(1)
                            .allSatisfy((address, value) -> assertThat(value).isInstanceOf(Unavailable.class))));
            assertThat(List.of(listener.changesOf(PDP_ID).getFirst().keySet(),
                    listener.changesOf(OTHER_PDP_ID).getFirst().keySet())).containsExactly(Set.of(A), Set.of(B));
        }
    }

    @Nested
    @DisplayName("reading")
    class Reading {

        private AttributeRepositoryReader reader() {
            return (AttributeRepositoryReader) repository;
        }

        @Test
        @DisplayName("an address with a value reads as present, one without as absent")
        void whenReadThenPresentOrAbsent() {
            putAndWait(repository, A, 1);

            assertThat(List.of(reader().get(PDP_ID, A), reader().get(PDP_ID, B))).containsExactly(present(1), ABSENT);
        }

        @Test
        @DisplayName("a read reflects every transaction published before it, also one still waiting")
        void whenTransactionWaitingThenReadReflectsIt() {
            holdWorker();
            repository.put(PDP_ID, A, Value.of(1));

            val read = CompletableFuture.supplyAsync(() -> reader().get(PDP_ID, A),
                    Executors.newVirtualThreadPerTaskExecutor());
            pause();
            listener.release();

            assertThat(read).succeedsWithin(WAIT).isEqualTo(present(1));
        }

        @Test
        @DisplayName("the values of a PDP id are listed page by page in a fixed order and counted, without those of another PDP id")
        void whenListedThenPagesInOrderOfOnePdpId() {
            for (val address : List.of(C, A, B)) {
                putAndWait(repository, address, 1);
            }
            putAndWait(repository, OTHER_PDP_ID, A, 2);

            assertThat(List.<Map<AttributeAddress, Value>>of(reader().list(PDP_ID, ALL, 0, 2),
                    reader().list(PDP_ID, ALL, 2, 2)))
                    .containsExactly(Map.of(A, Value.of(1), B, Value.of(1)), Map.of(C, Value.of(1)));
            assertThat(List.copyOf(reader().list(PDP_ID, ALL, 0, 3).keySet())).containsExactly(A, B, C);
            assertThat(List.of(reader().count(PDP_ID, ALL), reader().count(OTHER_PDP_ID, ALL))).containsExactly(3L, 1L);
        }

        @Test
        @DisplayName("a filter selects the listed and counted values, and its pages list every selected value once")
        void whenFilteredThenOnlySelectedValuesListedAndCounted() {
            for (val address : List.of(C, A, B)) {
                putAndWait(repository, address, 1);
            }
            putAndWait(repository, OTHER_PDP_ID, A, 2);
            val onlyB = ALL.withName(B.name());
            val all   = ALL.withLibrary("test");

            assertThat(List.<Map<AttributeAddress, Value>>of(reader().list(PDP_ID, all, 0, 2),
                    reader().list(PDP_ID, all, 2, 2), reader().list(PDP_ID, onlyB, 0, 5))).containsExactly(
                            Map.of(A, Value.of(1), B, Value.of(1)), Map.of(C, Value.of(1)), Map.of(B, Value.of(1)));
            assertThat(List.of(reader().count(PDP_ID, onlyB), reader().count(OTHER_PDP_ID, onlyB))).containsExactly(1L,
                    0L);
        }

        @MethodSource("invalidPages")
        @ParameterizedTest(name = "offset {0} and limit {1}")
        @DisplayName("a page with a negative offset or a limit below one is a programming error")
        void whenPageInvalidThenThrows(int offset, int limit) {
            val pdpId  = PDP_ID;
            val reader = reader();

            assertThatThrownBy(() -> reader.list(pdpId, ALL, offset, limit))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(InMemoryAttributeRepository.ERROR_INVALID_PAGE.formatted(offset, limit));
        }

        static Stream<Arguments> invalidPages() {
            return Stream.of(arguments(-1, 1), arguments(0, 0));
        }

        @ParameterizedTest(name = "\"{0}\"")
        @ValueSource(strings = { "", "a\u0000b", "a:b" })
        @DisplayName("reading, listing and counting under a PDP id the configuration would reject are refused")
        void whenPdpIdInvalidThenReadingListingAndCountingRefused(String pdpId) {
            val reader = reader();

            assertThat(Arrays.asList(catchThrowable(() -> reader.get(pdpId, A)),
                    catchThrowable(() -> reader.list(pdpId, ALL, 0, 1)),
                    catchThrowable(() -> reader.count(pdpId, ALL)))).isNotEmpty()
                    .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
        }

        @Test
        @DisplayName("after close an address reads as unavailable, and listing and counting fail as unavailable")
        void whenClosedThenReadsUnavailable() {
            putAndWait(repository, A, 1);
            repository.close();
            awaitStopped(repository);
            val pdpId  = PDP_ID;
            val reader = reader();

            assertThat(reader.get(PDP_ID, A)).isInstanceOf(Unavailable.class);
            assertThatThrownBy(() -> reader.list(pdpId, ALL, 0, 1))
                    .isInstanceOf(AttributeRepositoryUnavailableException.class)
                    .hasMessage(InMemoryAttributeRepository.ERROR_CLOSED);
            assertThatThrownBy(() -> reader.count(pdpId, ALL))
                    .isInstanceOf(AttributeRepositoryUnavailableException.class);
        }

        @Test
        @DisplayName("a read handed over after close, while the worker is still busy, is answered as unavailable and does not wait forever")
        void whenReadAfterCloseWhileWorkerBusyThenAnsweredUnavailable() {
            putAndWait(repository, A, 1);
            holdWorker();
            repository.close();

            val read = CompletableFuture.supplyAsync(() -> reader().get(PDP_ID, A),
                    Executors.newVirtualThreadPerTaskExecutor());
            pause();
            listener.release();

            assertThat(read).succeedsWithin(WAIT).isInstanceOf(Unavailable.class);
        }
    }
}
