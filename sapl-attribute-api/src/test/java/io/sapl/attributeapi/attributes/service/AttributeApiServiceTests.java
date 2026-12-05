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
package io.sapl.attributeapi.attributes.service;

import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_ARGUMENTS_LIMIT;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_LIMIT_NOT_POSITIVE;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_LIMIT_TOO_HIGH;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_MISSING_NAME;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_MISSING_OPERATION;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_MISSING_VALUE;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_NOT_READABLE;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.ERROR_OFFSET_NEGATIVE;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.Outcome.APPLIED;
import static io.sapl.attributeapi.attributes.service.AttributeApiService.Outcome.PENDING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.attributeapi.attributes.dto.AttributeBatchChange;
import io.sapl.attributeapi.attributes.dto.AttributeBatchChange.Operation;
import io.sapl.attributeapi.attributes.dto.AttributePublishRequest;
import io.sapl.attributeapi.auth.AttributeApiSecurityProperties;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayName("AttributeApiService")
class AttributeApiServiceTests {

    private static final String   NAME        = "sapl.attribute";
    private static final String   OTHER_NAME  = "sapl.other";
    private static final String   PDP_ID      = "tenant";
    private static final JsonNode TEXT        = JsonNodeFactory.instance.stringNode("x");
    private static final Duration SHORT_WAIT  = Duration.ofMillis(100);
    private static final Duration TEST_WAIT   = Duration.ofSeconds(10);
    private static final int      CUSTOM_MOST = 25;

    private InMemoryAttributeRepository    repository;
    private AttributeApiSecurityProperties properties;
    private AttributeApiService            service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryAttributeRepository();
        properties = new AttributeApiSecurityProperties();
        service    = new AttributeApiService(repository, properties);
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Nested
    @DisplayName("checking a request")
    class Checking {

        @ParameterizedTest(name = "{0}")
        @MethodSource("requests")
        @DisplayName("rejects more arguments than the configured most, and accepts as many")
        void whenMoreArgumentsThanTheMostThenRejected(String request, Request call) {
            properties.setMaxArguments(CUSTOM_MOST);
            val tooMany = argumentsOf(CUSTOM_MOST + 1);

            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, tooMany))
                    .withMessage(ERROR_ARGUMENTS_LIMIT.formatted(CUSTOM_MOST));
            assertThatCode(() -> call.send(service, argumentsOf(CUSTOM_MOST))).doesNotThrowAnyException();
        }

        static Stream<Arguments> requests() {
            return Stream.of(
                    arguments("publish",
                            (Request) (service, arguments) -> service.publish("entity", NAME, arguments,
                                    new AttributePublishRequest(null, TEXT), PDP_ID)),
                    arguments("delete",
                            (Request) (service, arguments) -> service.delete("entity", NAME, arguments, PDP_ID)),
                    arguments("get", (Request) (service, arguments) -> {
                        try {
                            service.get("entity", NAME, arguments, PDP_ID);
                        } catch (NoSuchElementException e) {
                            // accepted, and there is no value
                        }
                    }));
        }

        @ParameterizedTest(name = "limit {0} and offset {1}")
        @MethodSource("invalidPages")
        @DisplayName("rejects a limit below one or above the configured most and a negative offset")
        void whenPageInvalidThenRejected(Integer limit, Integer offset, String message) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.getAll(PDP_ID, limit, offset))
                    .withMessage(message);
        }

        static Stream<Arguments> invalidPages() {
            val most = new AttributeApiSecurityProperties().getMaxLimit();
            return Stream.of(arguments(0, 5, ERROR_LIMIT_NOT_POSITIVE), arguments(-1, 5, ERROR_LIMIT_NOT_POSITIVE),
                    arguments(most + 1, 5, ERROR_LIMIT_TOO_HIGH.formatted(most)),
                    arguments(5, -1, ERROR_OFFSET_NEGATIVE));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("incompleteChanges")
        @DisplayName("rejects a batch with an incomplete change and applies none of its changes")
        void whenBatchHasIncompleteChangeThenNoneApplied(String description, AttributeBatchChange incomplete,
                String message) {
            val batch = List.of(new AttributeBatchChange(Operation.PUT, null, NAME, null, TEXT, null), incomplete);

            assertThatIllegalArgumentException().isThrownBy(() -> service.patchBatchChange(PDP_ID, batch))
                    .withMessage(message);
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.get(null, NAME, null, PDP_ID));
        }

        static Stream<Arguments> incompleteChanges() {
            return Stream.of(
                    arguments("without operation", new AttributeBatchChange(null, null, NAME, null, TEXT, null),
                            ERROR_MISSING_OPERATION),
                    arguments("without name", new AttributeBatchChange(Operation.PUT, null, null, null, TEXT, null),
                            ERROR_MISSING_NAME),
                    arguments("a put without value",
                            new AttributeBatchChange(Operation.PUT, null, OTHER_NAME, null, null, null),
                            ERROR_MISSING_VALUE));
        }
    }

    @Nested
    @DisplayName("changing values")
    class Changing {

        @Test
        @DisplayName("a value put is in the repository, under the default PDP id when the caller has none")
        void whenPutWithoutPdpIdThenUnderTheDefault() {
            assertThat(service.publish(null, NAME, List.of("42"), new AttributePublishRequest(null, TEXT), null))
                    .isEqualTo(APPLIED);

            val address = new AttributeAddress(null, NAME, List.of(Value.of(42)), properties.getDefaultPdpId());
            assertThat(repository.get(address)).isEqualTo(new Present(Value.of("x")));
        }

        @Test
        @DisplayName("a value with a time to live ends, one with a time to live of zero stays")
        void whenTimeToLiveGivenThenValueEndsAndZeroMeansUnlimited() {
            service.publish(null, NAME, null, new AttributePublishRequest(1L, TEXT), PDP_ID);
            service.publish(null, OTHER_NAME, null, new AttributePublishRequest(0L, TEXT), PDP_ID);

            await().atMost(TEST_WAIT).untilAsserted(() -> assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.get(null, NAME, null, PDP_ID)));
            assertThat(service.get(null, OTHER_NAME, null, PDP_ID)).isEqualTo(TEXT);
        }

        @Test
        @DisplayName("removing where there is no value takes effect and is no error")
        void whenRemovingWhereNoValueThenApplied() {
            assertThat(service.delete(null, NAME, null, PDP_ID)).isEqualTo(APPLIED);
        }

        @Test
        @DisplayName("a batch puts and removes in one transaction")
        void whenBatchThenAllChangesApplied() {
            service.publish(null, OTHER_NAME, null, new AttributePublishRequest(null, TEXT), PDP_ID);
            val put    = new AttributeBatchChange(Operation.PUT, null, NAME, null, TEXT, 60L);
            val remove = new AttributeBatchChange(Operation.DELETE, null, OTHER_NAME, null, null, null);

            assertThat(service.patchBatchChange(PDP_ID, List.of(put, remove))).isEqualTo(APPLIED);
            assertThat(service.get(null, NAME, null, PDP_ID)).isEqualTo(TEXT);
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.get(null, OTHER_NAME, null, PDP_ID));
        }

        @Test
        @DisplayName("a change whose result does not arrive in time is pending")
        void whenResultDoesNotArriveInTimeThenPending() {
            val silent = new AttributeApiService(new SilentRepository(), properties, SHORT_WAIT);

            assertThat(silent.delete(null, NAME, null, PDP_ID)).isEqualTo(PENDING);
        }

        @Test
        @DisplayName("a change the repository rejects is unavailable")
        void whenRejectedThenUnavailable() {
            repository.close();

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> service.delete(null, NAME, null, PDP_ID));
        }
    }

    @Nested
    @DisplayName("reading values")
    class Reading {

        @Test
        @DisplayName("lists entity, name, arguments and value of each attribute of the PDP id, and counts them")
        void whenListedThenEachAttributeWithItsAddress() {
            service.publish("alice", NAME, List.of("42"), new AttributePublishRequest(null, TEXT), PDP_ID);
            service.publish(null, NAME, null, new AttributePublishRequest(null, TEXT), "other");

            assertThat(service.getAll(PDP_ID, null, null)).singleElement().hasToString("""
                    {"entity":"alice","name":"sapl.attribute","arguments":[42],"value":"x"}""");
            assertThat(service.count(PDP_ID)).isOne();
        }

        @Test
        @DisplayName("an address without a value is not found")
        void whenNoValueThenNotFound() {
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.get(null, NAME, null, PDP_ID));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("reads")
        @DisplayName("a read of a closed repository is unavailable")
        void whenRepositoryClosedThenReadsUnavailable(String read, Consumer<AttributeApiService> reading) {
            repository.close();

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> reading.accept(service));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("reads")
        @DisplayName("a read of a repository without a reader is unavailable")
        void whenRepositoryHasNoReaderThenReadsUnavailable(String read, Consumer<AttributeApiService> reading) {
            val withoutReader = new AttributeApiService(new SilentRepository(), properties);

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> reading.accept(withoutReader)).withMessage(ERROR_NOT_READABLE);
        }

        static Stream<Arguments> reads() {
            return Stream.of(
                    arguments("get", (Consumer<AttributeApiService>) service -> service.get(null, NAME, null, PDP_ID)),
                    arguments("list", (Consumer<AttributeApiService>) service -> service.getAll(PDP_ID, null, null)),
                    arguments("count", (Consumer<AttributeApiService>) service -> service.count(PDP_ID)));
        }
    }

    /** A request with arguments. */
    @FunctionalInterface
    interface Request {
        void send(AttributeApiService service, List<String> arguments);
    }

    /** A repository that never tells a result and has no reader. */
    private static final class SilentRepository implements AttributeRepository {

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            // never tells a result
        }

        @Override
        public void publish(Transaction transaction) {
            // never tells a result
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            // tells nothing
        }

        @Override
        public void subscribe(Set<AttributeAddress> addresses, Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            // never answers
        }

        @Override
        public void unsubscribe(Set<AttributeAddress> addresses) {
            // nothing is subscribed
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    private static List<String> argumentsOf(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(String::valueOf).toList();
    }
}
