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
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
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
import lombok.val;

@DisplayName("MultiplexingAttributeRepository")
class MultiplexingAttributeRepositoryTests {

    private static final Duration WAIT = Duration.ofSeconds(20);

    private static final String ALPHA = "alpha";
    private static final String BETA  = "beta";
    private static final String GAMMA = "gamma";

    private static final String VOLATILE = AttributeRepositoryInstances.VOLATILE;
    private static final String OWN      = "own";
    private static final String SECOND   = "second";
    private static final String ALLOWING = "allowing";
    private static final String DENYING  = "denying";

    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of());

    private static final Present ONE = present(1);
    private static final Present TWO = present(2);

    /** A change with the name of the instance it was told with. */
    private record Change(
            @Nullable String attributeRepository,
            String pdpId,
            Map<AttributeAddress, AttributeValue> values) {}

    private final List<Change> changes = new CopyOnWriteArrayList<>();

    private InMemoryAttributeRepository     shared;
    private InMemoryAttributeRepository     own;
    private InMemoryAttributeRepository     second;
    private InMemoryAttributeRepository     allowing;
    private InMemoryAttributeRepository     denying;
    private AttributeRepositoryInstance     sharedInstance;
    private AttributeRepositoryInstance     ownInstance;
    private AttributeRepositoryInstance     secondInstance;
    private MultiplexingAttributeRepository multiplexer;

    @BeforeEach
    void setUp() {
        create(AttributeRepository.DEFAULT_MAX_VALUE_BYTES);
    }

    /**
     * A multiplexer on new instances, the default one volatile with the given
     * value limit. One instance allows only the PDP id alpha, one every PDP
     * id but alpha. The transactions and reads of the PDP ids alpha and beta
     * go to the default instance.
     */
    private void create(int volatileMaxValueBytes) {
        shared         = new InMemoryAttributeRepository(InMemoryAttributeRepository.DEFAULT_CAPACITY,
                volatileMaxValueBytes);
        own            = new InMemoryAttributeRepository();
        second         = new InMemoryAttributeRepository();
        allowing       = new InMemoryAttributeRepository();
        denying        = new InMemoryAttributeRepository();
        sharedInstance = new AttributeRepositoryInstance(VOLATILE, shared, PdpIds.ALL);
        ownInstance    = new AttributeRepositoryInstance(OWN, own, PdpIds.ALL);
        secondInstance = new AttributeRepositoryInstance(SECOND, second, PdpIds.ALL);
        multiplexer    = new MultiplexingAttributeRepository(
                new AttributeRepositoryInstances(
                        List.of(sharedInstance, ownInstance, secondInstance,
                                new AttributeRepositoryInstance(ALLOWING, allowing, new PdpIds(Set.of(ALPHA), null)),
                                new AttributeRepositoryInstance(DENYING, denying, new PdpIds(null, Set.of(ALPHA)))),
                        VOLATILE));
        multiplexer.registerListener(
                (attributeRepository, pdpId, values) -> changes.add(new Change(attributeRepository, pdpId, values)));
        multiplexer.use(ALPHA, sharedInstance);
        multiplexer.use(BETA, sharedInstance);
    }

    @AfterEach
    void tearDown() {
        multiplexer.close();
    }

    @Nested
    @DisplayName("A subscription")
    class ASubscription {

        @Test
        @DisplayName("is answered from the instance it names, and from the default instance if it names none")
        void whenSubscriptionNamesAnInstanceThenAnsweredFromIt() {
            assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE))).containsOnly(APPLIED);

            assertThat(List.of(answerOf(OWN, ALPHA), answerOf(VOLATILE, ALPHA), answerOf(null, ALPHA),
                    answerOf(SECOND, ALPHA))).containsExactly(TWO, ONE, ONE, ABSENT);
        }

        @Test
        @DisplayName("of the same address under one PDP id in two instances is told the changes of each instance with the name of that instance")
        void whenTwoInstancesChangeThenEachChangeIsToldWithTheNameOfItsInstance() {
            answerOf(OWN, ALPHA);
            answerOf(SECOND, ALPHA);

            publish(own, ALPHA, ONE);
            publish(second, ALPHA, TWO);
            settle();

            assertThat(told()).containsExactlyInAnyOrder(new Change(OWN, ALPHA, Map.of(ADDRESS, ONE)),
                    new Change(SECOND, ALPHA, Map.of(ADDRESS, TWO)));
        }

        @Test
        @DisplayName("that names no instance of the node finds its addresses unavailable, and no instance gets anything of it")
        void whenNameIsNoInstanceThenUnavailableAndNoInstanceGetsAnything() {
            assertThat(answerOf("missing", ALPHA)).isInstanceOf(Unavailable.class);

            publishToEveryInstance(ALPHA);

            assertThat(told()).isEmpty();
        }

        @Test
        @DisplayName("under a PDP id its instance does not allow finds its addresses unavailable, and the instance gets nothing of it")
        void whenInstanceDoesNotAllowThePdpIdThenUnavailableAndTheInstanceGetsNothing() {
            assertThat(List.of(publish(allowing, ALPHA, ONE), publish(allowing, BETA, ONE),
                    publish(denying, ALPHA, ONE), publish(denying, BETA, ONE))).containsOnly(APPLIED);

            assertThat(List.of(answerOf(ALLOWING, ALPHA), answerOf(DENYING, BETA))).containsExactly(ONE, ONE);
            assertThat(List.of(answerOf(ALLOWING, BETA), answerOf(DENYING, ALPHA))).hasSize(2)
                    .allSatisfy(value -> assertThat(value).isInstanceOf(Unavailable.class));

            publish(allowing, BETA, TWO);
            publish(denying, ALPHA, TWO);
            settle();

            assertThat(told()).isEmpty();
        }

        @Test
        @DisplayName("is taken back at the instance it names and stays at every other")
        void whenUnsubscribedThenTakenBackAtTheNamedInstanceOnly() {
            answerOf(OWN, ALPHA);
            answerOf(SECOND, ALPHA);

            multiplexer.unsubscribe(OWN, ALPHA, Set.of(ADDRESS));
            publish(own, ALPHA, ONE);
            publish(second, ALPHA, TWO);
            settle();

            assertThat(told()).containsExactly(new Change(SECOND, ALPHA, Map.of(ADDRESS, TWO)));
        }

        @Test
        @DisplayName("of one PDP id that is taken back leaves the subscription of another PDP id to the same address at the same instance")
        void whenOnePdpIdUnsubscribesThenTheOtherStaysSubscribedToTheSameAddress() {
            answerOf(OWN, ALPHA);
            answerOf(OWN, BETA);

            multiplexer.unsubscribe(OWN, ALPHA, Set.of(ADDRESS));
            publish(own, ALPHA, ONE);
            publish(own, BETA, TWO);
            settle();

            assertThat(told()).containsExactly(new Change(OWN, BETA, Map.of(ADDRESS, TWO)));
        }

        @Test
        @DisplayName("made as at a repository without instances reads from the default instance, and its changes are told without the name of an instance")
        void whenSubscribedWithoutANameThenFromTheDefaultInstance() {
            val recorder = ContractRecorder.recording();
            val answer   = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
            val instance = new AttributeRepositoryInstance(VOLATILE, new InMemoryAttributeRepository(), PdpIds.ALL);
            try (val unnamed = new MultiplexingAttributeRepository(
                    new AttributeRepositoryInstances(List.of(instance), VOLATILE))) {
                unnamed.registerListener(recorder);
                unnamed.use(ALPHA, instance);
                assertThat(publish(unnamed, ALPHA, ONE)).isEqualTo(APPLIED);

                unnamed.subscribe(ALPHA, Set.of(ADDRESS), answer::complete);
                assertThat(answer.orTimeout(WAIT.toSeconds(), SECONDS).join()).isEqualTo(Map.of(ADDRESS, ONE));

                assertThat(publish(unnamed, ALPHA, TWO)).isEqualTo(APPLIED);
                unnamed.unsubscribe(ALPHA, Set.of(ADDRESS));
                assertThat(publish(unnamed, ALPHA, ONE)).isEqualTo(APPLIED);
                assertThat(unnamed.get(ALPHA, ADDRESS)).isEqualTo(ONE);

                assertThat(recorder.changesOf(ALPHA, ADDRESS)).containsExactly(TWO);
            }
        }

        @Test
        @DisplayName("and an unsubscription and a read under a PDP id the configuration would reject are refused")
        void whenPdpIdInvalidThenSubscriptionUnsubscriptionAndReadRefused() {
            val addresses = Set.of(ADDRESS);

            assertThat(Arrays.asList(catchThrowable(() -> multiplexer.subscribe(OWN, "a:b", addresses, answer -> {})),
                    catchThrowable(() -> multiplexer.unsubscribe(OWN, "a:b", addresses)),
                    catchThrowable(() -> multiplexer.subscribe("a:b", addresses, answer -> {})),
                    catchThrowable(() -> multiplexer.unsubscribe("a:b", addresses)),
                    catchThrowable(() -> multiplexer.get("a:b", ADDRESS)))).isNotEmpty()
                    .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
        }

        @Test
        @DisplayName("needs a listener, and the multiplexer takes only one")
        void whenNoListenerOrASecondOneThenRefused() {
            val addresses = Set.of(ADDRESS);
            try (val withoutListener = new MultiplexingAttributeRepository(new AttributeRepositoryInstances(
                    List.of(new AttributeRepositoryInstance(VOLATILE, new InMemoryAttributeRepository(), PdpIds.ALL)),
                    VOLATILE))) {
                assertThatIllegalStateException()
                        .isThrownBy(() -> withoutListener.subscribe(VOLATILE, ALPHA, addresses, answer -> {}))
                        .withMessage(MultiplexingAttributeRepository.ERROR_NO_LISTENER);
                assertThatIllegalStateException()
                        .isThrownBy(() -> withoutListener.unsubscribe(VOLATILE, ALPHA, addresses))
                        .withMessage(MultiplexingAttributeRepository.ERROR_NO_LISTENER);
            }
            assertThatIllegalStateException()
                    .isThrownBy(() -> multiplexer.registerListener((attributeRepository, pdpId, values) -> {}))
                    .withMessage(MultiplexingAttributeRepository.ERROR_LISTENER_ALREADY_REGISTERED);
        }
    }

    @Nested
    @DisplayName("A transaction and a read")
    class ATransactionAndARead {

        @Test
        @DisplayName("go to the instance the PDP id uses")
        void whenReadThenFromTheInstanceThePdpIdUses() {
            assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                    .containsOnly(APPLIED);

            multiplexer.use(ALPHA, ownInstance);

            assertThat(List.of(multiplexer.get(ALPHA, ADDRESS), multiplexer.get(BETA, ADDRESS))).containsExactly(TWO,
                    ONE);
            assertThat(multiplexer.list(ALPHA, ALL, 0, 10)).containsExactly(entry(ADDRESS, TWO.value()));
            assertThat(List.of(multiplexer.count(ALPHA, ALL), multiplexer.count(BETA, ALL))).containsExactly(1L, 1L);
        }

        @Test
        @DisplayName("of a PDP id that no address can hold, and an instance of no multiplexer, are refused")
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
        @DisplayName("of a PDP id whose instance cannot be read find its attributes unavailable for a read and for a count")
        void whenInstanceCannotBeReadThenReadsUnavailable() {
            val instance  = new AttributeRepositoryInstance(VOLATILE, new WriteOnly(new InMemoryAttributeRepository()),
                    PdpIds.ALL);
            val instances = new AttributeRepositoryInstances(List.of(instance), VOLATILE);
            val message   = MultiplexingAttributeRepository.ERROR_NOT_READABLE.formatted(ALPHA);
            try (val writeOnly = new MultiplexingAttributeRepository(instances)) {
                writeOnly.use(ALPHA, instance);

                assertThat(writeOnly.get(ALPHA, ADDRESS)).isEqualTo(new Unavailable(Value.error(message)));
                assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                        .isThrownBy(() -> writeOnly.count(ALPHA, ALL)).withMessage(message);
            }
        }

        @Test
        @DisplayName("reach the instance of their PDP id and no other")
        void whenPublishedThenOnlyTheInstanceOfItsPdpIdHoldsIt() {
            multiplexer.use(ALPHA, ownInstance);

            assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO)))
                    .containsOnly(APPLIED);

            assertThat(List.of(own.get(ALPHA, ADDRESS), shared.get(ALPHA, ADDRESS), own.get(BETA, ADDRESS),
                    shared.get(BETA, ADDRESS))).containsExactly(ONE, ABSENT, ABSENT, TWO);
        }

        @Test
        @DisplayName("of two PDP ids that share an instance find only the values of their own PDP id")
        void whenTwoPdpIdsShareAnInstanceThenEachReadsItsOwnValues() {
            multiplexer.use(ALPHA, ownInstance);
            multiplexer.use(BETA, ownInstance);

            assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO)))
                    .containsOnly(APPLIED);
            multiplexer.use(BETA, secondInstance);

            assertThat(List.of(multiplexer.get(ALPHA, ADDRESS), multiplexer.get(BETA, ADDRESS), own.get(BETA, ADDRESS)))
                    .containsExactly(ONE, ABSENT, TWO);
        }

        @Test
        @DisplayName("meet the value limit of the instance of their PDP id and of no other")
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
        @DisplayName("with a value over the value limit of its instance, published without a callback, change nothing")
        void whenValueOverLargestPublishedWithoutCallbackThenNothingChanged() {
            val small = 64;
            multiplexer.close();
            create(small);

            multiplexer.publish(Transaction.of(ALPHA, new Put(ADDRESS, textOfBytes(small + 1))));

            assertThat(multiplexer.get(ALPHA, ADDRESS)).isEqualTo(ABSENT);
        }

        @Test
        @DisplayName("published while the instance of its PDP id changes lands with all its values in one instance")
        void whenPublishedWhileTheInstanceChangesThenAllValuesLandInOneInstance() throws InterruptedException {
            val other = new AttributeAddress(null, "test.b", List.of());
            for (var round = 0; round < 200; round++) {
                val pdpId    = "round" + round;
                val result   = new CompletableFuture<PublishResult>();
                val changing = Thread.ofVirtual().unstarted(() -> multiplexer.use(pdpId, secondInstance));
                multiplexer.use(pdpId, ownInstance);

                changing.start();
                multiplexer.publish(Transaction.of(pdpId, new Put(ADDRESS, ONE.value()), new Put(other, TWO.value())),
                        result::complete);
                changing.join(WAIT.toMillis());

                assertThat(result.orTimeout(WAIT.toSeconds(), SECONDS).join()).isEqualTo(APPLIED);
                assertThat(List.of(own.get(pdpId, ADDRESS), own.get(pdpId, other), second.get(pdpId, ADDRESS),
                        second.get(pdpId, other)))
                        .isIn(List.of(ONE, TWO, ABSENT, ABSENT), List.of(ABSENT, ABSENT, ONE, TWO));
            }
        }

        @Test
        @DisplayName("of a PDP id without an accepted configuration are unavailable and rejected, and no instance gets anything of them")
        void whenNoAcceptedConfigurationThenUnavailableAndNoInstanceGetsAnything() {
            assertThat(multiplexer.get(GAMMA, ADDRESS)).isInstanceOf(Unavailable.class);
            assertThat(publish(multiplexer, GAMMA, ONE)).isEqualTo(new Rejected(CLOSED));
            assertThat(List.of(shared.get(GAMMA, ADDRESS), own.get(GAMMA, ADDRESS), second.get(GAMMA, ADDRESS)))
                    .containsOnly(ABSENT);
            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> multiplexer.count(GAMMA, ALL));

            multiplexer.use(GAMMA, ownInstance);

            assertThat(publish(multiplexer, GAMMA, TWO)).isEqualTo(APPLIED);
            assertThat(multiplexer.get(GAMMA, ADDRESS)).isEqualTo(TWO);
        }

        @Test
        @DisplayName("of a PDP id whose configuration was removed are unavailable and rejected, and its values stay in the instance it used")
        void whenConfigurationRemovedThenUnavailableAndValuesStay() {
            multiplexer.use(ALPHA, ownInstance);
            assertThat(publish(multiplexer, ALPHA, TWO)).isEqualTo(APPLIED);

            multiplexer.remove(ALPHA);

            assertThat(multiplexer.get(ALPHA, ADDRESS)).isInstanceOf(Unavailable.class);
            assertThat(publish(multiplexer, ALPHA, ONE)).isEqualTo(new Rejected(CLOSED));
            assertThat(List.of(own.get(ALPHA, ADDRESS), shared.get(ALPHA, ADDRESS))).containsExactly(TWO, ABSENT);
        }
    }

    @Nested
    @DisplayName("Closing")
    class Closing {

        @Test
        @DisplayName("closes every instance, and each tells its subscribed addresses unavailable with its name")
        void whenClosedThenEveryInstanceClosedAndAddressesUnavailable() {
            answerOf(OWN, ALPHA);
            answerOf(VOLATILE, BETA);

            multiplexer.close();

            assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(shared, BETA, ONE), publish(own, BETA, ONE),
                    publish(second, BETA, ONE), publish(allowing, ALPHA, ONE), publish(denying, BETA, ONE)))
                    .containsOnly(new Rejected(CLOSED));
            await().atMost(WAIT).untilAsserted(() -> assertThat(told()).hasSize(2)
                    .allSatisfy(change -> assertThat(change.values().get(ADDRESS)).isInstanceOf(Unavailable.class))
                    .extracting(Change::attributeRepository, Change::pdpId)
                    .containsExactlyInAnyOrder(tuple(OWN, ALPHA), tuple(VOLATILE, BETA)));
        }

        @Test
        @DisplayName("lets a later subscription find its addresses unavailable")
        void whenSubscribedAfterCloseThenAnsweredUnavailable() {
            multiplexer.close();

            assertThat(List.of(answerOf(OWN, ALPHA), answerOf(null, ALPHA), answerOf("missing", ALPHA))).hasSize(3)
                    .allSatisfy(value -> assertThat(value).isInstanceOf(Unavailable.class));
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

    /** Every change the multiplexer told so far, in order. */
    private List<Change> told() {
        return List.copyOf(changes);
    }

    /** The answer to a subscription of the address under a PDP id at the instance of a name. */
    private AttributeValue answerOf(@Nullable String attributeRepository, String pdpId) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        multiplexer.subscribe(attributeRepository, pdpId, Set.of(ADDRESS), answer::complete);
        return answer.orTimeout(WAIT.toSeconds(), SECONDS).join().get(ADDRESS);
    }

    /** Publishes a value under a PDP id to the repository of every instance. */
    private void publishToEveryInstance(String pdpId) {
        assertThat(List.of(publish(shared, pdpId, ONE), publish(own, pdpId, ONE), publish(second, pdpId, ONE),
                publish(allowing, pdpId, ONE), publish(denying, pdpId, ONE))).containsOnly(APPLIED);
        settle();
    }

    /**
     * Waits until every instance has told the changes of the transactions
     * published so far: an answer keeps its place in the order of its instance.
     */
    private void settle() {
        for (val attributeRepository : List.of(VOLATILE, OWN, SECOND)) {
            answerOf(attributeRepository, GAMMA);
        }
        for (val repository : List.of(allowing, denying)) {
            repository.get(GAMMA, ADDRESS);
        }
    }

    private static PublishResult publish(AttributeRepository repository, String pdpId, Present value) {
        val result = new CompletableFuture<PublishResult>();
        repository.put(pdpId, ADDRESS, value.value(), result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    /** A text value whose text for the database has so many bytes: its tag, two quotes and the text. */
    static Value textOfBytes(int bytes) {
        return Value.of("x".repeat(bytes - 3));
    }

    private static Present present(long number) {
        return new Present(Value.of(number));
    }
}
