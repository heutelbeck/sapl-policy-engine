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
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.ContractRecorder.Answer;
import io.sapl.extensions.attributerepository.ContractRecorder.Change;
import lombok.SneakyThrows;
import lombok.val;

@DisplayName("MultiplexingAttributeRepository")
class MultiplexingAttributeRepositoryTests {

    private static final Duration WAIT = Duration.ofSeconds(20);

    private static final String ALPHA = "alpha";
    private static final String BETA  = "beta";
    private static final String GAMMA = "gamma";

    /** The one address of these tests. Every PDP id uses it, so only the PDP id tells their values apart. */
    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of());

    private static final Present ONE   = present(1);
    private static final Present TWO   = present(2);
    private static final Present THREE = present(3);

    private InMemoryAttributeRepository     shared;
    private InMemoryAttributeRepository     own;
    private InMemoryAttributeRepository     second;
    private AttributeRepositoryInstance     sharedInstance;
    private AttributeRepositoryInstance     ownInstance;
    private AttributeRepositoryInstance     secondInstance;
    private MultiplexingAttributeRepository multiplexer;
    private ContractRecorder                recorder;

    @BeforeEach
    void setUp() {
        create(ValueLimit.DEFAULT_MAX_VALUE_BYTES);
    }

    /**
     * A multiplexer on new instances, the default one volatile with the given
     * largest value. The PDP ids alpha and beta use the default instance.
     */
    private void create(int volatileMaxValueBytes) {
        shared         = new InMemoryAttributeRepository();
        own            = new InMemoryAttributeRepository();
        second         = new InMemoryAttributeRepository();
        sharedInstance = new AttributeRepositoryInstance(AttributeRepositoryInstances.VOLATILE, shared, PdpIds.ALL);
        ownInstance    = new AttributeRepositoryInstance("own", own, PdpIds.ALL);
        secondInstance = new AttributeRepositoryInstance("second", second, PdpIds.ALL);
        multiplexer    = new MultiplexingAttributeRepository(
                new AttributeRepositoryInstances(List.of(sharedInstance, ownInstance, secondInstance),
                        AttributeRepositoryInstances.VOLATILE, volatileMaxValueBytes));
        recorder       = ContractRecorder.recording();
        multiplexer.registerListener(recorder);
        multiplexer.use(ALPHA, sharedInstance);
        multiplexer.use(BETA, sharedInstance);
    }

    @AfterEach
    void tearDown() {
        multiplexer.close();
    }

    @Test
    @DisplayName("Every PDP id is answered from the instance it uses")
    void whenPdpIdUsesInstanceThenAnsweredFromIt() {
        assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);

        multiplexer.use(ALPHA, ownInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(TWO, ONE);
    }

    @Test
    @DisplayName("A read, a page and a count go to the instance the PDP id uses")
    void whenReadThenFromTheInstanceThePdpIdUses() {
        assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);

        multiplexer.use(ALPHA, ownInstance);

        assertThat(List.of(multiplexer.get(ALPHA, ADDRESS), multiplexer.get(BETA, ADDRESS))).containsExactly(TWO, ONE);
        assertThat(multiplexer.list(ALPHA, ALL, 0, 10)).containsExactly(entry(ADDRESS, TWO.value()));
        assertThat(List.of(multiplexer.count(ALPHA, ALL), multiplexer.count(BETA, ALL))).containsExactly(1L, 1L);
    }

    @Test
    @DisplayName("A PDP id that no address can hold, and an instance of no multiplexer, are refused")
    void whenPdpIdOrInstanceInvalidThenRefused() {
        try (val stranger = new InMemoryAttributeRepository()) {
            val strangerInstance = new AttributeRepositoryInstance("stranger", stranger, PdpIds.ALL);
            assertThat(Arrays.asList(catchThrowable(() -> multiplexer.use("a\u0000b", ownInstance)),
                    catchThrowable(() -> multiplexer.remove("")),
                    catchThrowable(() -> multiplexer.use(ALPHA, strangerInstance)))).isNotEmpty()
                    .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
        }
    }

    @Test
    @DisplayName("A PDP id whose instance cannot be read finds its attributes unavailable for a read and for a count")
    void whenInstanceCannotBeReadThenReadsUnavailable() {
        val instance  = new AttributeRepositoryInstance(AttributeRepositoryInstances.VOLATILE,
                new WriteOnly(new InMemoryAttributeRepository()), PdpIds.ALL);
        val instances = new AttributeRepositoryInstances(List.of(instance), AttributeRepositoryInstances.VOLATILE,
                ValueLimit.DEFAULT_MAX_VALUE_BYTES);
        val message   = MultiplexingAttributeRepository.ERROR_NOT_READABLE.formatted(ALPHA);
        try (val writeOnly = new MultiplexingAttributeRepository(instances)) {
            writeOnly.use(ALPHA, instance);

            assertThat(writeOnly.get(ALPHA, ADDRESS)).isEqualTo(new Unavailable(Value.error(message)));
            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> writeOnly.count(ALPHA, ALL)).withMessage(message);
        }
    }

    /** A repository that takes transactions and subscriptions but offers no read. */
    private record WriteOnly(AttributeRepository repository) implements AttributeRepository {

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            repository.publish(transaction, callback);
        }

        @Override
        public void publish(Transaction transaction) {
            repository.publish(transaction);
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            repository.registerListener(listener);
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            repository.subscribe(pdpId, addresses, answer);
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            repository.unsubscribe(pdpId, addresses);
        }

        @Override
        public void close() {
            repository.close();
        }
    }

    @Test
    @DisplayName("A transaction reaches the instance of its PDP id and no other")
    void whenPublishedThenOnlyTheInstanceOfItsPdpIdHoldsIt() {
        multiplexer.use(ALPHA, ownInstance);

        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO))).containsOnly(APPLIED);
        multiplexer.use(ALPHA, sharedInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(ABSENT, TWO);
    }

    @Test
    @DisplayName("Two PDP ids share an instance, and each reads only its own values")
    void whenTwoPdpIdsShareAnInstanceThenEachReadsItsOwnValues() {
        multiplexer.use(ALPHA, ownInstance);
        multiplexer.use(BETA, ownInstance);

        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO))).containsOnly(APPLIED);
        multiplexer.use(BETA, secondInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA), own.get(BETA, ADDRESS))).containsExactly(ONE, ABSENT, TWO);
    }

    @Test
    @DisplayName("The largest value of the instance volatile applies to every PDP id that uses it and to no other")
    void whenLargestValueOfVolatileThenAppliedToItsPdpIdsOnly() {
        val small = 64;
        multiplexer.close();
        create(small);
        multiplexer.use(BETA, ownInstance);

        assertThat(List.of(publish(multiplexer, ALPHA, new Present(textOfBytes(small))),
                publish(multiplexer, ALPHA, new Present(textOfBytes(small + 1))),
                publish(multiplexer, BETA, new Present(textOfBytes(small + 1)))))
                .containsExactly(APPLIED, new ValueTooLarge(small), APPLIED);
    }

    @Test
    @DisplayName("A value over the largest value of the instance volatile published without a callback changes nothing")
    void whenValueOverLargestPublishedWithoutCallbackThenNothingChanged() {
        val small = 64;
        multiplexer.close();
        create(small);

        multiplexer.publish(Transaction.of(ALPHA, new Put(ADDRESS, textOfBytes(small + 1))));

        assertThat(answerOf(ALPHA)).isEqualTo(ABSENT);
    }

    @Test
    @DisplayName("A PDP id without an accepted configuration finds its attributes unavailable and its transactions rejected, and no instance gets anything of it")
    void whenNoAcceptedConfigurationThenUnavailableAndNoInstanceGetsAnything() {
        assertThat(List.of(answerOf(GAMMA), multiplexer.get(GAMMA, ADDRESS))).hasSize(2)
                .allSatisfy(value -> assertThat(value).isInstanceOf(Unavailable.class));
        assertThat(publish(multiplexer, GAMMA, ONE)).isEqualTo(new Rejected(CLOSED));
        assertThat(List.of(shared.get(GAMMA, ADDRESS), own.get(GAMMA, ADDRESS), second.get(GAMMA, ADDRESS)))
                .containsOnly(ABSENT);
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> multiplexer.count(GAMMA, ALL));

        multiplexer.use(GAMMA, ownInstance);

        assertThat(publish(multiplexer, GAMMA, TWO)).isEqualTo(APPLIED);
        assertThat(answerOf(GAMMA)).isEqualTo(TWO);
    }

    @Test
    @DisplayName("A PDP id whose configuration was removed finds its subscribed attributes unavailable and its transactions rejected, and its values stay in the instance it used")
    void whenConfigurationRemovedThenUnavailableAndValuesStay() {
        multiplexer.use(ALPHA, ownInstance);
        assertThat(publish(multiplexer, ALPHA, TWO)).isEqualTo(APPLIED);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);

        multiplexer.remove(ALPHA);

        await().atMost(WAIT).untilAsserted(
                () -> assertThat(recorder.changesOf(ALPHA, ADDRESS)).last().isInstanceOf(Unavailable.class));
        assertThat(publish(multiplexer, ALPHA, ONE)).isEqualTo(new Rejected(CLOSED));
        assertThat(List.of(own.get(ALPHA, ADDRESS), shared.get(ALPHA, ADDRESS))).containsExactly(TWO, ABSENT);
    }

    @Test
    @DisplayName("A new instance of a PDP id tells its values as a change, and the instance before tells nothing any more about it")
    void whenInstanceChangedThenItsValuesAreAChangeAndTheInstanceBeforeIsSilent() {
        publish(shared, ALPHA, ONE);
        publish(own, ALPHA, TWO);
        publish(second, ALPHA, THREE);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);

        multiplexer.use(ALPHA, ownInstance);
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);
        multiplexer.use(ALPHA, secondInstance);
        publish(shared, ALPHA, TWO);
        publish(own, ALPHA, ONE);

        val expected = List.of(new Answer(Map.of(ADDRESS, ONE)), new Change(ALPHA, Map.of(ADDRESS, TWO)),
                new Change(ALPHA, Map.of(ADDRESS, THREE)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(expected));
    }

    @Test
    @DisplayName("A subscription the instance before had not answered yet is answered once, from the new one")
    void whenChangedBeforeAnsweringThenAnsweredOnceFromTheNewInstance() throws InterruptedException {
        publish(own, ALPHA, TWO);
        val released = hold(shared, ALPHA, ONE);

        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.use(ALPHA, ownInstance);
        released.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ADDRESS, TWO)), new Change(ALPHA, Map.of(ADDRESS, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("A subscription is never answered by the instance before, also when it answers before the new one")
    void whenInstanceBeforeAnswersFirstThenItsAnswerIsDropped() throws InterruptedException {
        val sharedHeld = hold(shared, ALPHA, ONE);
        val ownHeld    = hold(own, ALPHA, TWO);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.use(ALPHA, ownInstance);

        sharedHeld.countDown();
        await().during(Duration.ofMillis(300)).atMost(WAIT).until(() -> recorder.told().isEmpty());
        ownHeld.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ADDRESS, TWO)), new Change(ALPHA, Map.of(ADDRESS, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("An instance a PDP id left tells nothing about it any more, also when it answers after the PDP id changed again with nothing subscribed")
    void whenLeftInstanceAnswersAfterAnotherChangeThenNothingIsTold() throws InterruptedException {
        publish(own, ALPHA, TWO);
        publish(second, ALPHA, THREE);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);
        val ownHeld = hold(own, BETA, ONE);

        multiplexer.use(ALPHA, ownInstance);
        multiplexer.unsubscribe(ALPHA, Set.of(ADDRESS));
        multiplexer.use(ALPHA, secondInstance);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);
        ownHeld.countDown();

        val onlyAnswers = List.of(new Answer(Map.of(ADDRESS, ABSENT)), new Answer(Map.of(ADDRESS, THREE)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(onlyAnswers));
    }

    @Test
    @DisplayName("A subscription that was unsubscribed before its answer is answered once from the new instance, which keeps nothing subscribed for it")
    void whenUnsubscribedBeforeAnsweringThenAnsweredFromTheNewInstanceOnly() throws InterruptedException {
        publish(own, ALPHA, TWO);
        val sharedHeld = hold(shared, ALPHA, ONE);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.unsubscribe(ALPHA, Set.of(ADDRESS));

        multiplexer.use(ALPHA, ownInstance);
        sharedHeld.countDown();
        await().atMost(WAIT).until(() -> !recorder.told().isEmpty());
        publish(own, ALPHA, THREE);

        val answeredOnce = List.of(new Answer(Map.of(ADDRESS, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("No instance is closed when a PDP id changes to another, and its values stay there")
    void whenInstanceChangedThenNoInstanceClosedAndValuesStay() {
        multiplexer.use(ALPHA, ownInstance);
        assertThat(publish(multiplexer, ALPHA, ONE)).isEqualTo(APPLIED);

        multiplexer.use(ALPHA, secondInstance);
        multiplexer.remove(ALPHA);

        assertThat(List.of(publish(own, BETA, ONE), publish(second, BETA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);
        assertThat(own.get(ALPHA, ADDRESS)).isEqualTo(ONE);
    }

    @Test
    @DisplayName("An address subscribed twice stays subscribed at a new repository until it is unsubscribed twice")
    void whenSubscribedTwiceThenStaysSubscribedAtTheNewRepositoryUntilUnsubscribedTwice() {
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.use(ALPHA, ownInstance);

        multiplexer.unsubscribe(ALPHA, Set.of(ADDRESS));
        publish(multiplexer, ALPHA, ONE);
        multiplexer.unsubscribe(ALPHA, Set.of(ADDRESS));
        publish(multiplexer, ALPHA, TWO);

        assertThat(recorder.changesOf(ALPHA, ADDRESS)).containsExactly(ABSENT, ONE);
    }

    @Test
    @DisplayName("Closing closes every instance and makes the addresses unavailable, and a later change of an instance changes nothing")
    void whenClosedThenEveryInstanceClosedAndAddressesUnavailable() {
        multiplexer.use(ALPHA, ownInstance);
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.subscribe(BETA, Set.of(ADDRESS), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);

        multiplexer.close();
        multiplexer.use(BETA, secondInstance);

        await().atMost(WAIT).untilAsserted(() -> assertThat(List.of(ALPHA, BETA)).allSatisfy(
                pdpId -> assertThat(recorder.changesOf(pdpId, ADDRESS)).last().isInstanceOf(Unavailable.class)));
        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, ONE),
                publish(shared, BETA, ONE), publish(own, BETA, ONE), publish(second, BETA, ONE)))
                .containsOnly(new Rejected(CLOSED));
    }

    @Test
    @DisplayName("Closing tells the last changes and then ends the thread that tells")
    void whenClosedThenLastChangesAreToldAndTheTellingThreadEnds() {
        val telling = new CompletableFuture<Thread>();
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), answer -> telling.complete(Thread.currentThread()));
        val thread = telling.orTimeout(WAIT.toSeconds(), SECONDS).join();

        multiplexer.close();

        await().atMost(WAIT).until(() -> !thread.isAlive());
        assertThat(recorder.changesOf(ALPHA, ADDRESS)).last().isInstanceOf(Unavailable.class);
    }

    @Test
    @DisplayName("Closing ends the thread that tells also if no PDP id subscribed an address")
    void whenClosedWithoutSubscriptionsThenTheTellingThreadEnds() {
        val telling = new CompletableFuture<Thread>();
        multiplexer.put(ALPHA, ADDRESS, ONE.value(), result -> telling.complete(Thread.currentThread()));
        val thread = telling.orTimeout(WAIT.toSeconds(), SECONDS).join();

        multiplexer.close();

        await().atMost(WAIT).until(() -> !thread.isAlive());
    }

    @Test
    @DisplayName("Closing ends the thread that tells also if no PDP id uses an instance")
    void whenClosedWithoutPdpIdsThenTheTellingThreadEnds() {
        val instance  = new AttributeRepositoryInstance(AttributeRepositoryInstances.VOLATILE,
                new InMemoryAttributeRepository(), PdpIds.ALL);
        val instances = new AttributeRepositoryInstances(List.of(instance), AttributeRepositoryInstances.VOLATILE,
                ValueLimit.DEFAULT_MAX_VALUE_BYTES);
        val telling   = new CompletableFuture<Thread>();
        try (val unused = new MultiplexingAttributeRepository(instances)) {
            unused.put(GAMMA, ADDRESS, ONE.value(), result -> telling.complete(Thread.currentThread()));
            val thread = telling.orTimeout(WAIT.toSeconds(), SECONDS).join();

            unused.close();

            await().atMost(WAIT).until(() -> !thread.isAlive());
        }
    }

    @Test
    @DisplayName("A subscription after closing is answered with unavailable values")
    void whenSubscribedAfterCloseThenAnsweredUnavailable() {
        multiplexer.close();

        assertThat(answerOf(ALPHA)).isInstanceOf(Unavailable.class);
    }

    @Test
    @DisplayName("A subscription, an unsubscription and a read under a PDP id the configuration would reject are refused")
    void whenPdpIdInvalidThenSubscriptionUnsubscriptionAndReadRefused() {
        val addresses = Set.of(ADDRESS);

        assertThat(Arrays.asList(catchThrowable(() -> multiplexer.subscribe("a:b", addresses, answer -> {})),
                catchThrowable(() -> multiplexer.unsubscribe("a:b", addresses)),
                catchThrowable(() -> multiplexer.get("a:b", ADDRESS)))).isNotEmpty()
                .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
    }

    @Test
    @DisplayName("Two PDP ids that subscribe the same address at one instance are each told only their own changes, also once one of them uses another instance")
    void whenTwoPdpIdsSubscribeTheSameAddressThenEachIsToldOnlyItsOwnChanges() {
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.subscribe(BETA, Set.of(ADDRESS), recorder.answer());
        publish(multiplexer, ALPHA, ONE);
        publish(multiplexer, BETA, TWO);

        multiplexer.use(ALPHA, ownInstance);
        publish(multiplexer, ALPHA, THREE);
        publish(shared, ALPHA, TWO);
        assertThat(remove(multiplexer, BETA)).isEqualTo(APPLIED);

        assertThat(recorder.told()).containsExactly(new Answer(Map.of(ADDRESS, ABSENT)),
                new Answer(Map.of(ADDRESS, ABSENT)), new Change(ALPHA, Map.of(ADDRESS, ONE)),
                new Change(BETA, Map.of(ADDRESS, TWO)), new Change(ALPHA, Map.of(ADDRESS, ABSENT)),
                new Change(ALPHA, Map.of(ADDRESS, THREE)), new Change(BETA, Map.of(ADDRESS, ABSENT)));
        assertThat(List.of(multiplexer.get(ALPHA, ADDRESS), multiplexer.get(BETA, ADDRESS), shared.get(ALPHA, ADDRESS),
                shared.get(BETA, ADDRESS))).containsExactly(THREE, ABSENT, TWO, ABSENT);
    }

    @Test
    @DisplayName("A PDP id that unsubscribes an address leaves the subscription of another PDP id to the same address at the same instance")
    void whenOnePdpIdUnsubscribesThenTheOtherStaysSubscribedToTheSameAddress() {
        multiplexer.subscribe(ALPHA, Set.of(ADDRESS), recorder.answer());
        multiplexer.subscribe(BETA, Set.of(ADDRESS), recorder.answer());

        multiplexer.unsubscribe(ALPHA, Set.of(ADDRESS));
        publish(multiplexer, ALPHA, ONE);
        publish(multiplexer, BETA, TWO);

        assertThat(List.of(recorder.changesOf(ALPHA, ADDRESS), recorder.changesOf(BETA, ADDRESS)))
                .containsExactly(List.of(), List.of(TWO));
    }

    private AttributeValue answerOf(String pdpId) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        multiplexer.subscribe(pdpId, Set.of(ADDRESS), answer::complete);
        return answer.orTimeout(WAIT.toSeconds(), SECONDS).join().get(ADDRESS);
    }

    private static PublishResult publish(AttributeRepository repository, String pdpId, Present value) {
        val result = new CompletableFuture<PublishResult>();
        repository.put(pdpId, ADDRESS, value.value(), result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    private static PublishResult remove(AttributeRepository repository, String pdpId) {
        val result = new CompletableFuture<PublishResult>();
        repository.remove(pdpId, ADDRESS, result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    /**
     * Puts a value and holds the worker of the repository in the callback,
     * until the returned latch is counted down.
     */
    private static CountDownLatch hold(AttributeRepository repository, String pdpId, Present value)
            throws InterruptedException {
        val held     = new CountDownLatch(1);
        val released = new CountDownLatch(1);
        repository.put(pdpId, ADDRESS, value.value(), result -> {
            held.countDown();
            awaitQuietly(released);
        });
        assertThat(held.await(WAIT.toSeconds(), SECONDS)).isTrue();
        return released;
    }

    @SneakyThrows
    private static void awaitQuietly(CountDownLatch latch) {
        latch.await(WAIT.toSeconds(), SECONDS);
    }

    /** A text value whose text for the database has so many bytes: its tag, two quotes and the text. */
    static Value textOfBytes(int bytes) {
        return Value.of("x".repeat(bytes - 3));
    }

    private static Present present(long number) {
        return new Present(Value.of(number));
    }
}
