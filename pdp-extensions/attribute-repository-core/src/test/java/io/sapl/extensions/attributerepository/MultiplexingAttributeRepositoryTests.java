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
import static io.sapl.extensions.attributerepository.AttributeRepositoryExtensionsProcessorTests.textOfBytes;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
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
    private static final Present          ONE   = present(1);
    private static final Present          TWO   = present(2);
    private static final Present          THREE = present(3);

    private InMemoryAttributeRepository     shared;
    private MultiplexingAttributeRepository multiplexer;
    private ContractRecorder                recorder;

    @BeforeEach
    void setUp() {
        shared      = new InMemoryAttributeRepository();
        multiplexer = new MultiplexingAttributeRepository(shared);
        recorder    = ContractRecorder.recording();
        multiplexer.registerListener(recorder);
    }

    @AfterEach
    void tearDown() {
        multiplexer.close();
    }

    @Test
    @DisplayName("A PDP id with a repository of its own is answered from it, every other PDP id from the shared one")
    void whenPdpIdHasOwnRepositoryThenAnsweredFromIt() {
        val own = new InMemoryAttributeRepository();
        assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);

        multiplexer.use("alpha", own);

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(TWO, ONE);
    }

    @Test
    @DisplayName("A read, a page and a count go to the repository the PDP id uses")
    void whenReadThenFromTheRepositoryThePdpIdUses() {
        val own = new InMemoryAttributeRepository();
        assertThat(List.of(publish(own, ALPHA, TWO), publish(shared, ALPHA, ONE), publish(shared, BETA, ONE)))
                .containsOnly(APPLIED);

        multiplexer.use("alpha", own);

        assertThat(List.of(multiplexer.get(ALPHA), multiplexer.get(BETA))).containsExactly(TWO, ONE);
        assertThat(multiplexer.list("alpha", ALL, 0, 10)).containsExactly(entry(ALPHA, TWO.value()));
        assertThat(List.of(multiplexer.count("alpha", ALL), multiplexer.count("beta", ALL))).containsExactly(1L, 1L);
    }

    @Test
    @DisplayName("A PDP id that no address can hold gets neither a repository of its own nor the shared one")
    void whenPdpIdInvalidThenUsingARepositoryForItRefused() {
        try (val own = new InMemoryAttributeRepository()) {
            assertThat(Arrays.asList(catchThrowable(() -> multiplexer.use("a\u0000b", own)),
                    catchThrowable(() -> multiplexer.useShared("")))).isNotEmpty()
                    .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalArgumentException.class));
        }
    }

    @Test
    @DisplayName("A transaction reaches the repository of its PDP id and no other")
    void whenPublishedThenOnlyTheRepositoryOfItsPdpIdHoldsIt() {
        multiplexer.use("alpha", new InMemoryAttributeRepository());

        assertThat(List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, TWO))).containsOnly(APPLIED);
        multiplexer.useShared("alpha");

        assertThat(List.of(answerOf(ALPHA), answerOf(BETA))).containsExactly(ABSENT, TWO);
    }

    @Test
    @DisplayName("A PDP id in the shared repository takes values up to its own largest value, every other one up to the default")
    void whenLargestValueOfPdpIdInSharedRepositoryThenAppliedToItOnly() {
        val small = 64;
        multiplexer.useShared("alpha", small);

        assertThat(List.of(publish(multiplexer, ALPHA, new Present(textOfBytes(small))),
                publish(multiplexer, ALPHA, new Present(textOfBytes(small + 1))),
                publish(multiplexer, BETA, new Present(textOfBytes(ValueLimit.DEFAULT_MAX_VALUE_BYTES))),
                publish(multiplexer, BETA, new Present(textOfBytes(ValueLimit.DEFAULT_MAX_VALUE_BYTES + 1)))))
                .containsExactly(APPLIED, new ValueTooLarge(small), APPLIED,
                        new ValueTooLarge(ValueLimit.DEFAULT_MAX_VALUE_BYTES));
    }

    @Test
    @DisplayName("A value over the largest value of its PDP id published without a callback changes nothing")
    void whenValueOverLargestPublishedWithoutCallbackThenNothingChanged() {
        val small = 64;
        multiplexer.useShared("alpha", small);

        multiplexer.publish(Transaction.of(new Put(ALPHA, textOfBytes(small + 1))));

        assertThat(answerOf(ALPHA)).isEqualTo(ABSENT);
    }

    @Test
    @DisplayName("A largest value of less than one byte is refused")
    void whenLargestValueNotPositiveThenRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> multiplexer.useShared("alpha", 0))
                .withMessage(PersistentAttributeRepository.ERROR_MAX_VALUE_BYTES_NOT_POSITIVE.formatted(0));
    }

    @Test
    @DisplayName("A new repository of a PDP id tells its values as a change, and the replaced one tells nothing any more, not even its closing")
    void whenRepositoryReplacedThenItsValuesAreAChangeAndTheReplacedIsSilent() {
        val first  = new InMemoryAttributeRepository();
        val second = new InMemoryAttributeRepository();
        publish(shared, ALPHA, ONE);
        publish(first, ALPHA, TWO);
        publish(second, ALPHA, THREE);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 1);

        multiplexer.use("alpha", first);
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);
        multiplexer.use("alpha", second);
        publish(shared, ALPHA, TWO);

        val expected = List.of(new Answer(Map.of(ALPHA, ONE)), new Change(Map.of(ALPHA, TWO)),
                new Change(Map.of(ALPHA, THREE)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(expected));
    }

    @Test
    @DisplayName("A subscription the replaced repository had not answered yet is answered once, from the new one")
    void whenReplacedBeforeAnsweringThenAnsweredOnceFromTheNewRepository() throws InterruptedException {
        val own = new InMemoryAttributeRepository();
        publish(own, ALPHA, TWO);
        val released = hold(shared, ALPHA, ONE);

        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", own);
        released.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ALPHA, TWO)), new Change(Map.of(ALPHA, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("A subscription is never answered by a replaced repository, also when it answers before the new one")
    void whenReplacedRepositoryAnswersFirstThenItsAnswerIsDropped() throws InterruptedException {
        val own        = new InMemoryAttributeRepository();
        val sharedHeld = hold(shared, ALPHA, ONE);
        val ownHeld    = hold(own, ALPHA, TWO);
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", own);

        sharedHeld.countDown();
        await().during(Duration.ofMillis(300)).atMost(WAIT).until(() -> recorder.told().isEmpty());
        ownHeld.countDown();

        val answeredOnce = List.of(new Answer(Map.of(ALPHA, TWO)), new Change(Map.of(ALPHA, TWO)));
        await().during(Duration.ofMillis(300)).atMost(WAIT)
                .untilAsserted(() -> assertThat(recorder.told()).isEqualTo(answeredOnce));
    }

    @Test
    @DisplayName("A replaced repository of a PDP id is closed, the shared one stays open")
    void whenReplacedThenOwnRepositoryClosedAndSharedOpen() {
        val first  = new InMemoryAttributeRepository();
        val second = new InMemoryAttributeRepository();
        multiplexer.use("alpha", first);

        multiplexer.use("alpha", second);
        multiplexer.useShared("alpha");

        assertThat(List.of(publish(first, ALPHA, ONE), publish(second, ALPHA, ONE), publish(shared, ALPHA, ONE)))
                .containsExactly(new Rejected(CLOSED), new Rejected(CLOSED), APPLIED);
    }

    @Test
    @DisplayName("An address subscribed twice stays subscribed at a new repository until it is unsubscribed twice")
    void whenSubscribedTwiceThenStaysSubscribedAtTheNewRepositoryUntilUnsubscribedTwice() {
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.use("alpha", new InMemoryAttributeRepository());

        multiplexer.unsubscribe(Set.of(ALPHA));
        publish(multiplexer, ALPHA, ONE);
        multiplexer.unsubscribe(Set.of(ALPHA));
        publish(multiplexer, ALPHA, TWO);

        assertThat(recorder.changesOf(ALPHA)).containsExactly(ABSENT, ONE);
    }

    @Test
    @DisplayName("Closing makes the addresses of every repository unavailable and closes a repository used later")
    void whenClosedThenEveryRepositoryClosedAndAddressesUnavailable() {
        multiplexer.use("alpha", new InMemoryAttributeRepository());
        multiplexer.subscribe(Set.of(ALPHA), recorder.answer());
        multiplexer.subscribe(Set.of(BETA), recorder.answer());
        await().atMost(WAIT).until(() -> recorder.told().size() == 2);

        multiplexer.close();
        val later = new InMemoryAttributeRepository();
        multiplexer.use("beta", later);

        await().atMost(WAIT).untilAsserted(() -> assertThat(List.of(ALPHA, BETA))
                .allSatisfy(address -> assertThat(recorder.changesOf(address)).last().isInstanceOf(Unavailable.class)));
        assertThat(
                List.of(publish(multiplexer, ALPHA, ONE), publish(multiplexer, BETA, ONE), publish(later, BETA, ONE)))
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

    private static AttributeAddress address(String pdpId) {
        return new AttributeAddress(null, "test.a", List.of(), pdpId);
    }

    private static Present present(long number) {
        return new Present(Value.of(number));
    }
}
