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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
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

    private static final AttributeAddress ALPHA = address("alpha");
    private static final AttributeAddress BETA  = address("beta");
    private static final AttributeAddress GAMMA = address("gamma");
    private static final Present          ONE   = present(1);
    private static final Present          TWO   = present(2);
    private static final Present          THREE = present(3);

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
        multiplexer.use("alpha", sharedInstance);
        multiplexer.use("beta", sharedInstance);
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

        multiplexer.use("alpha", ownInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(TWO, ONE);
    }

    @Test
    @DisplayName("A read, a page and a count go to the instance the PDP id uses")
    void whenReadThenFromTheInstanceThePdpIdUses() {
        assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);

        multiplexer.use("alpha", ownInstance);

        assertThat(List.of(multiplexer.get(ALPHA), multiplexer.get(BETA))).containsExactly(TWO, ONE);
        assertThat(multiplexer.list("alpha", ALL, 0, 10)).containsExactly(entry(ALPHA, TWO.value()));
        assertThat(List.of(multiplexer.count("alpha", ALL), multiplexer.count("beta", ALL))).containsExactly(1L, 1L);
    }

    @Test
    @DisplayName("A PDP id that no address can hold, and an instance of no multiplexer, are refused")
    void whenPdpIdOrInstanceInvalidThenRefused() {
        try (val stranger = new InMemoryAttributeRepository()) {
            val strangerInstance = new AttributeRepositoryInstance("stranger", stranger, PdpIds.ALL);
            assertThat(Arrays.asList(catchThrowable(() -> multiplexer.use("a\u0000b", ownInstance)),
                    catchThrowable(() -> multiplexer.remove("")),
                    catchThrowable(() -> multiplexer.use("alpha", strangerInstance)))).isNotEmpty()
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
        val message   = MultiplexingAttributeRepository.ERROR_NOT_READABLE.formatted("alpha");
        try (val writeOnly = new MultiplexingAttributeRepository(instances)) {
            writeOnly.use("alpha", instance);

            assertThat(writeOnly.get(ALPHA)).isEqualTo(new Unavailable(Value.error(message)));
            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> writeOnly.count("alpha", ALL)).withMessage(message);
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
        public void subscribe(Set<AttributeAddress> addresses, Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            repository.subscribe(addresses, answer);
        }

        @Override
        public void unsubscribe(Set<AttributeAddress> addresses) {
            repository.unsubscribe(addresses);
        }

        @Override
        public void close() {
            repository.close();
        }
    }

    @Test
    @DisplayName("A transaction reaches the instance of its PDP id and no other")
    void whenPublishedThenOnlyTheInstanceOfItsPdpIdHoldsIt() {
        multiplexer.use("alpha", ownInstance);

        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO))).containsOnly(APPLIED);
        multiplexer.use("alpha", sharedInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(ABSENT, TWO);
    }

    @Test
    @DisplayName("Two PDP ids share an instance, and each reads only its own values")
    void whenTwoPdpIdsShareAnInstanceThenEachReadsItsOwnValues() {
        multiplexer.use("alpha", ownInstance);
        multiplexer.use("beta", ownInstance);

        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO))).containsOnly(APPLIED);
        multiplexer.use("beta", secondInstance);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA), own.get(BETA))).containsExactly(ONE, ABSENT, TWO);
    }

    @Test
    @DisplayName("The largest value of the instance volatile applies to every PDP id that uses it and to no other")
    void whenLargestValueOfVolatileThenAppliedToItsPdpIdsOnly() {
        val small = 64;
        multiplexer.close();
        create(small);
        multiplexer.use("beta", ownInstance);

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

        multiplexer.publish(Transaction.of(new Put(ALPHA, textOfBytes(small + 1))));

        assertThat(answerOf(ALPHA)).isEqualTo(ABSENT);
    }

    @Test
    @DisplayName("A PDP id without an accepted configuration finds its attributes unavailable and its transactions rejected, and no instance gets anything of it")
    void whenNoAcceptedConfigurationThenUnavailableAndNoInstanceGetsAnything() {
        assertThat(List.of(answerOf(GAMMA), multiplexer.get(GAMMA))).hasSize(2)
                .allSatisfy(value -> assertThat(value).isInstanceOf(Unavailable.class));
        assertThat(publish(multiplexer, GAMMA, ONE)).isEqualTo(new Rejected(CLOSED));
        assertThat(List.of(shared.get(GAMMA), own.get(GAMMA), second.get(GAMMA))).containsOnly(ABSENT);
        assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                .isThrownBy(() -> multiplexer.count("gamma", ALL));

        multiplexer.use("gamma", ownInstance);

        assertThat(publish(multiplexer, GAMMA, TWO)).isEqualTo(APPLIED);
        assertThat(answerOf(GAMMA)).isEqualTo(TWO);
    }

    @Test
    @DisplayName("A PDP id whose configuration was removed finds its subscribed attributes unavailable and its transactions rejected, and its values stay in the instance it used")
    void whenConfigurationRemovedThenUnavailableAndValuesStay() {
        multiplexer.use("alpha", ownInstance);
        assertThat(publish(multiplexer, ALPHA, TWO)).isEqualTo(APPLIED);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);

        multiplexer.remove("alpha");

        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.changesOf(ALPHA)).last().isInstanceOf(Unavailable.class));
        assertThat(publish(multiplexer, ALPHA, ONE)).isEqualTo(new Rejected(CLOSED));
        assertThat(List.of(own.get(ALPHA), shared.get(ALPHA))).containsExactly(TWO, ABSENT);
    }

    @Test
    @DisplayName("A new instance of a PDP id tells its values as a change, and the instance before tells nothing any more about it")
    void whenInstanceChangedThenItsValuesAreAChangeAndTheInstanceBeforeIsSilent() {
        publish(shared, ALPHA, ONE);
        publish(own, ALPHA, TWO);
        publish(second, ALPHA, THREE);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);

        multiplexer.use("alpha", ownInstance);
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);
        multiplexer.use("alpha", secondInstance);
        publish(shared, ALPHA, TWO);
        publish(own, ALPHA, ONE);

        val expected = List.of(new Answer(Map.of(ALPHA, ONE)), new Change(Map.of(ALPHA, TWO)),
                new Change(Map.of(ALPHA, THREE)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(expected));
    }

    @Test
    @DisplayName("A subscription the instance before had not answered yet is answered once, from the new one")
    void whenChangedBeforeAnsweringThenAnsweredOnceFromTheNewInstance() throws InterruptedException {
        publish(own, ALPHA, TWO);
        val released = hold(shared, ALPHA, ONE);

        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", ownInstance);
        released.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ALPHA, TWO)), new Change(Map.of(ALPHA, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("A subscription is never answered by the instance before, also when it answers before the new one")
    void whenInstanceBeforeAnswersFirstThenItsAnswerIsDropped() throws InterruptedException {
        val sharedHeld = hold(shared, ALPHA, ONE);
        val ownHeld    = hold(own, ALPHA, TWO);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", ownInstance);

        sharedHeld.countDown();
        await().during(Duration.ofMillis(300)).atMost(WAIT).until(() -> recorder.told().isEmpty());
        ownHeld.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ALPHA, TWO)), new Change(Map.of(ALPHA, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("An instance a PDP id left tells nothing about it any more, also when it answers after the PDP id changed again with nothing subscribed")
    void whenLeftInstanceAnswersAfterAnotherChangeThenNothingIsTold() throws InterruptedException {
        publish(own, ALPHA, TWO);
        publish(second, ALPHA, THREE);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);
        val ownHeld = hold(own, BETA, ONE);

        multiplexer.use("alpha", ownInstance);
        multiplexer.unsubscribe(Set.of(ALPHA));
        multiplexer.use("alpha", secondInstance);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);
        ownHeld.countDown();

        val onlyAnswers = List.of(new Answer(Map.of(ALPHA, ABSENT)), new Answer(Map.of(ALPHA, THREE)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(onlyAnswers));
    }

    @Test
    @DisplayName("A subscription that was unsubscribed before its answer is answered once from the new instance, which keeps nothing subscribed for it")
    void whenUnsubscribedBeforeAnsweringThenAnsweredFromTheNewInstanceOnly() throws InterruptedException {
        publish(own, ALPHA, TWO);
        val sharedHeld = hold(shared, ALPHA, ONE);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.unsubscribe(Set.of(ALPHA));

        multiplexer.use("alpha", ownInstance);
        sharedHeld.countDown();
        await().atMost(WAIT).until(() -> !recorder.told().isEmpty());
        publish(own, ALPHA, THREE);

        val answeredOnce = List.of(new Answer(Map.of(ALPHA, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("No instance is closed when a PDP id changes to another, and its values stay there")
    void whenInstanceChangedThenNoInstanceClosedAndValuesStay() {
        multiplexer.use("alpha", ownInstance);
        assertThat(publish(multiplexer, ALPHA, ONE)).isEqualTo(APPLIED);

        multiplexer.use("alpha", secondInstance);
        multiplexer.remove("alpha");

        assertThat(List.of(publish(own, BETA, ONE), publish(second, BETA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);
        assertThat(own.get(ALPHA)).isEqualTo(ONE);
    }

    @Test
    @DisplayName("An address subscribed twice stays subscribed at a new repository until it is unsubscribed twice")
    void whenSubscribedTwiceThenStaysSubscribedAtTheNewRepositoryUntilUnsubscribedTwice() {
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", ownInstance);

        multiplexer.unsubscribe(Set.of(ALPHA));
        publish(multiplexer, ALPHA, ONE);
        multiplexer.unsubscribe(Set.of(ALPHA));
        publish(multiplexer, ALPHA, TWO);

        assertThat(recorder.changesOf(ALPHA)).containsExactly(ABSENT, ONE);
    }

    @Test
    @DisplayName("Closing closes every instance and makes the addresses unavailable, and a later change of an instance changes nothing")
    void whenClosedThenEveryInstanceClosedAndAddressesUnavailable() {
        multiplexer.use("alpha", ownInstance);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.subscribe(Set.of(BETA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);

        multiplexer.close();
        multiplexer.use("beta", secondInstance);

        await().atMost(WAIT).untilAsserted(() -> assertThat(List.of(ALPHA, BETA))
                .allSatisfy(address -> assertThat(recorder.changesOf(address)).last().isInstanceOf(Unavailable.class)));
        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, ONE),
                publish(shared, BETA, ONE), publish(own, BETA, ONE), publish(second, BETA, ONE)))
                .containsOnly(new Rejected(CLOSED));
    }

    @Test
    @DisplayName("A subscription after closing is answered with unavailable values")
    void whenSubscribedAfterCloseThenAnsweredUnavailable() {
        multiplexer.close();

        assertThat(answerOf(ALPHA)).isInstanceOf(Unavailable.class);
    }

    @Test
    @DisplayName("A subscription over addresses of several PDP ids is refused")
    void whenAddressesOfSeveralPdpIdsThenRefused() {
        val severalPdpIds = Set.of(ALPHA, BETA);

        assertThatIllegalArgumentException().isThrownBy(() -> multiplexer.subscribe(severalPdpIds, answer -> {}));
    }

    private AttributeValue answerOf(AttributeAddress address) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        multiplexer.subscribe(Set.of(address), answer::complete);
        return answer.orTimeout(WAIT.toSeconds(), SECONDS).join().get(address);
    }

    private static PublishResult publish(AttributeRepository repository, AttributeAddress address, Present value) {
        val result = new CompletableFuture<PublishResult>();
        repository.put(address, value.value(), result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    /**
     * Puts a value and holds the worker of the repository in the callback,
     * until the returned latch is counted down.
     */
    private static CountDownLatch hold(AttributeRepository repository, AttributeAddress address, Present value)
            throws InterruptedException {
        val held     = new CountDownLatch(1);
        val released = new CountDownLatch(1);
        repository.put(address, value.value(), result -> {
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

    private static AttributeAddress address(String pdpId) {
        return new AttributeAddress(null, "test.a", List.of(), pdpId);
    }

    private static Present present(long number) {
        return new Present(Value.of(number));
    }
}
