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
package io.sapl.node.http.attributes;

import static io.sapl.api.shared.NameValidator.MAX_NAME_LENGTH;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.node.http.attributes.AttributeApiService.ERROR_NOT_READABLE;
import static io.sapl.node.http.attributes.RequestReader.ERROR_ARGUMENTS_LIMIT;
import static io.sapl.node.http.attributes.RequestReader.ERROR_ARGUMENT_POSITION;
import static io.sapl.node.http.attributes.RequestReader.ERROR_ENTITY_AND_ENVIRONMENT;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NAME_AND_LIBRARY;
import static io.sapl.node.http.attributes.RequestReader.ERROR_MISSING_MEMBER;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NOT_AN_ARRAY;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NOT_AN_OBJECT;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NOT_A_BOOLEAN;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NOT_A_TEXT;
import static io.sapl.node.http.attributes.RequestReader.ERROR_NOT_A_WHOLE_NUMBER;
import static io.sapl.node.http.attributes.RequestReader.ERROR_UNKNOWN_MEMBER;
import static io.sapl.node.http.attributes.RequestReader.ERROR_UNKNOWN_OPERATION;
import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Reason;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.TimeToLive.Limited;
import io.sapl.attributes.repository.Transaction;
import io.sapl.node.SaplNodeProperties;
import lombok.val;
import tools.jackson.databind.JsonNode;

@DisplayName("AttributeApiService")
class AttributeApiServiceTests {

    private static final String   PDP_ID         = "alpha";
    private static final String   OTHER_PDP_ID   = "beta";
    private static final Duration SHORT_WAIT     = Duration.ofMillis(100);
    private static final Request  WRITE_REQUEST  = (service, pdpId, body) -> {
                                                     service.write(pdpId, VOLATILE, body);
                                                     return null;
                                                 };
    private static final Request  DELETE_REQUEST = (service, pdpId, body) -> {
                                                     service.delete(pdpId, VOLATILE, body);
                                                     return null;
                                                 };
    private static final Duration TEST_WAIT      = Duration.ofSeconds(10);
    private static final int      CUSTOM_MOST    = 25;

    private static final String ADDRESS = """
            {"name":"sapl.attribute"}""";
    private static final String WRITE   = """
            {"operations":[{"name":"sapl.attribute","value":"x"}]}""";

    private InMemoryAttributeRepository repository;
    private SaplNodeProperties          properties;
    private AttributeApiService         service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryAttributeRepository();
        properties = new SaplNodeProperties();
        service    = new AttributeApiService(registryOf(repository), properties);
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Nested
    @DisplayName("checking a request")
    class Checking {

        @ParameterizedTest(name = "{0}")
        @MethodSource("requestsUnderAnEmptyPdpId")
        @DisplayName("a request under an empty PDP id is refused, since the caller names the PDP id")
        void whenPdpIdEmptyThenRefused(String operation, Consumer<AttributeApiService> request) {
            assertThatIllegalArgumentException().isThrownBy(() -> request.accept(service));
        }

        static Stream<Arguments> requestsUnderAnEmptyPdpId() {
            return Stream.of(
                    arguments("read", (Consumer<AttributeApiService>) service -> service.read("", VOLATILE, ADDRESS)),
                    arguments("write", (Consumer<AttributeApiService>) service -> service.write("", VOLATILE, WRITE)),
                    arguments("delete", (Consumer<AttributeApiService>) service -> service.delete("", VOLATILE, """
                            {"addresses":[{"name":"sapl.attribute"}]}""")),
                    arguments("list", (Consumer<AttributeApiService>) service -> service.list("", VOLATILE, null)),
                    arguments("count", (Consumer<AttributeApiService>) service -> service.count("", VOLATILE, null)));
        }

        @MethodSource("requests")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a body that is no JSON")
        void whenBodyNoJsonThenRejected(String request, Request call) {
            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, "{\"name\": "));
        }

        @MethodSource("requests")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a body that is no JSON object")
        void whenBodyNoObjectThenRejected(String request, Request call) {
            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, "[1, 2]"))
                    .withMessage(ERROR_NOT_AN_OBJECT.formatted(RequestReader.BODY));
        }

        @MethodSource("requests")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a body with a member it does not know, so that a misspelt member is never ignored")
        void whenBodyHasUnknownMemberThenRejected(String request, Request call) {
            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, "{\"surplus\": 1}"))
                    .withMessage(ERROR_UNKNOWN_MEMBER.formatted("surplus"));
        }

        static Stream<Arguments> requests() {
            return Stream.of(arguments("read", (Request) (service, pdpId, body) -> service.read(pdpId, VOLATILE, body)),
                    arguments("write", WRITE_REQUEST), arguments("delete", DELETE_REQUEST),
                    arguments("list", (Request) (service, pdpId, body) -> service.list(pdpId, VOLATILE, body)),
                    arguments("count", (Request) (service, pdpId, body) -> service.count(pdpId, VOLATILE, body)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("addressRequests")
        @DisplayName("rejects more arguments than the configured most, and accepts as many")
        void whenMoreArgumentsThanTheMostThenRejected(String request, AddressRequest call) {
            properties.getAttributeApi().setMaxArguments(CUSTOM_MOST);

            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, withArguments(CUSTOM_MOST + 1)))
                    .withMessage(ERROR_ARGUMENTS_LIMIT.formatted(CUSTOM_MOST));
            assertThatCode(() -> call.send(service, withArguments(CUSTOM_MOST))).doesNotThrowAnyException();
        }

        @MethodSource("invalidAddresses")
        @ParameterizedTest(name = "{0}: {1}")
        @DisplayName("rejects an address that is incomplete or holds a member of the wrong type")
        void whenAddressInvalidThenRejected(String request, String address, String message, AddressRequest call) {
            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, address)).withMessage(message);
        }

        static Stream<Arguments> invalidAddresses() {
            return addressRequests().flatMap(request -> Stream.of(
                    arguments(request.get()[0], "{}", ERROR_MISSING_MEMBER.formatted("name"), request.get()[1]),
                    arguments(request.get()[0], "{\"name\": 42}", ERROR_NOT_A_TEXT.formatted("name"), request.get()[1]),
                    arguments(request.get()[0], "{\"name\": \"sapl.attribute\", \"arguments\": 42}",
                            ERROR_NOT_AN_ARRAY.formatted("arguments"), request.get()[1]),
                    arguments(request.get()[0], "{\"name\": \"sapl.attribute\", \"argument\": [42]}",
                            ERROR_UNKNOWN_MEMBER.formatted("argument"), request.get()[1])));
        }

        @Test
        @DisplayName("rejects an address whose name is not fully qualified")
        void whenNameNotQualifiedThenRejected() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\": \"attribute\"}"));
        }

        static Stream<Arguments> addressRequests() {
            return Stream.of(arguments("read", (AddressRequest) (service, address) -> {
                try {
                    service.read(PDP_ID, VOLATILE, address);
                } catch (NoSuchElementException e) {
                    // accepted, and there is no value
                }
            }), arguments("write",
                    (AddressRequest) (service, address) -> service.write(PDP_ID, VOLATILE,
                            "{\"operations\": [" + withMember(address, "\"value\": 1") + "]}")),
                    arguments("delete of a write",
                            (AddressRequest) (service, address) -> service.write(PDP_ID, VOLATILE,
                                    "{\"operations\": [" + withMember(address, "\"op\": \"delete\"") + "]}")),
                    arguments("delete", (AddressRequest) (service, address) -> service.delete(PDP_ID, VOLATILE,
                            "{\"addresses\": [" + address + "]}")));
        }

        @MethodSource("invalidWrites")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a write with an invalid operation and applies none of its operations")
        void whenWriteHasInvalidOperationThenNoneApplied(String description, String operation, String message) {
            val body = "{\"operations\": [{\"name\": \"sapl.first\", \"value\": 1}, " + operation + "]}";

            assertThatIllegalArgumentException().isThrownBy(() -> service.write(PDP_ID, VOLATILE, body))
                    .withMessage(message);
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\": \"sapl.first\"}"));
        }

        @Test
        @DisplayName("rejects a write to a name longer than names may be and applies none of its operations")
        void whenWriteHasNameLongerThanTheMostThenNoneApplied() {
            val body = "{\"operations\": [{\"name\": \"sapl.first\", \"value\": 1}, {\"name\": \"sapl."
                    + "a".repeat(MAX_NAME_LENGTH) + "\", \"value\": 1}]}";

            assertThatIllegalArgumentException().isThrownBy(() -> service.write(PDP_ID, VOLATILE, body));
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\": \"sapl.first\"}"));
        }

        @Test
        @DisplayName("rejects a write to an entity with the character U+0000 and applies none of its operations")
        void whenWriteHasEntityWithNulThenNoneApplied() {
            val body = """
                    {"operations": [{"name": "sapl.first", "value": 1},
                                    {"name": "sapl.second", "entity": "a\\u0000b", "value": 1}]}""";

            assertThatIllegalArgumentException().isThrownBy(() -> service.write(PDP_ID, VOLATILE, body));
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\": \"sapl.first\"}"));
        }

        static Stream<Arguments> invalidWrites() {
            val most = Limited.MAX.toSeconds();
            val ttl  = ERROR_NOT_A_WHOLE_NUMBER.formatted("ttl", 1, most);
            return Stream.of(
                    arguments("an operation that is no object", "42",
                            ERROR_NOT_AN_OBJECT.formatted(RequestReader.OPERATION)),
                    arguments("an unknown operation", "{\"op\": \"put\", \"name\": \"sapl.second\", \"value\": 1}",
                            ERROR_UNKNOWN_OPERATION.formatted("put")),
                    arguments("an operation that is no text", "{\"op\": 1, \"name\": \"sapl.second\", \"value\": 1}",
                            ERROR_NOT_A_TEXT.formatted("op")),
                    arguments("a write without value", "{\"name\": \"sapl.second\"}",
                            ERROR_MISSING_MEMBER.formatted("value")),
                    arguments("a delete with a value", "{\"op\": \"delete\", \"name\": \"sapl.second\", \"value\": 1}",
                            ERROR_UNKNOWN_MEMBER.formatted("value")),
                    arguments("a delete with a time to live",
                            "{\"op\": \"delete\", \"name\": \"sapl.second\", \"ttl\": 1}",
                            ERROR_UNKNOWN_MEMBER.formatted("ttl")),
                    arguments("a time to live that is a fraction",
                            "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": 1.5}", ttl),
                    arguments("a time to live that is text",
                            "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": \"60\"}", ttl),
                    arguments("a time to live of zero", "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": 0}", ttl),
                    arguments("a negative time to live", "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": -1}", ttl),
                    arguments("a time to live longer than the repository manages",
                            "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": " + (most + 1) + "}", ttl),
                    arguments("a time to live beyond any number of seconds",
                            "{\"name\": \"sapl.second\", \"value\": 1, \"ttl\": 1e30}", ttl));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidCollections")
        @DisplayName("rejects a write or a delete without its list")
        void whenListOfChangesMissingOrNoArrayThenRejected(String description, Request call, String body,
                String message) {
            assertThatIllegalArgumentException().isThrownBy(() -> call.send(service, body)).withMessage(message);
        }

        static Stream<Arguments> invalidCollections() {
            return Stream.of(
                    arguments("write without operations", WRITE_REQUEST, "{}",
                            ERROR_MISSING_MEMBER.formatted("operations")),
                    arguments("write with operations that are no array", WRITE_REQUEST, "{\"operations\": {}}",
                            ERROR_NOT_AN_ARRAY.formatted("operations")),
                    arguments("delete without addresses", DELETE_REQUEST, "{}",
                            ERROR_MISSING_MEMBER.formatted("addresses")),
                    arguments("delete with an address that is no object", DELETE_REQUEST, "{\"addresses\": [42]}",
                            ERROR_NOT_AN_OBJECT.formatted(RequestReader.ADDRESS_OBJECT)));
        }

        @MethodSource("invalidPages")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a limit below one or above the configured most and an offset below zero")
        void whenPageInvalidThenRejected(String page, String message) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.list(PDP_ID, VOLATILE, page))
                    .withMessage(message);
        }

        static Stream<Arguments> invalidPages() {
            val most   = new SaplNodeProperties().getAttributeApi().getMaxLimit();
            val limit  = ERROR_NOT_A_WHOLE_NUMBER.formatted("limit", 1, most);
            val offset = ERROR_NOT_A_WHOLE_NUMBER.formatted("offset", 0, Integer.MAX_VALUE);
            return Stream.of(arguments("{\"limit\": 0}", limit), arguments("{\"limit\": -1}", limit),
                    arguments("{\"limit\": " + (most + 1) + "}", limit), arguments("{\"limit\": 1.5}", limit),
                    arguments("{\"limit\": \"5\"}", limit), arguments("{\"offset\": -1}", offset),
                    arguments("{\"offset\": 1e30}", offset));
        }

        @MethodSource("invalidFilters")
        @ParameterizedTest(name = "{0}")
        @DisplayName("rejects a filter that is invalid, for a list and a count alike")
        void whenFilterInvalidThenRejected(String filter, @Nullable String message) {
            for (val call : List.<Request>of((service, pdpId, body) -> service.list(pdpId, VOLATILE, body),
                    (service, pdpId, body) -> service.count(pdpId, VOLATILE, body))) {
                val rejected = assertThatIllegalArgumentException()
                        .isThrownBy(() -> call.send(service, "{\"filter\": " + filter + "}"));
                if (message != null) {
                    rejected.withMessage(message);
                }
            }
        }

        static Stream<Arguments> invalidFilters() {
            return Stream.of(arguments("42", ERROR_NOT_AN_OBJECT.formatted(RequestReader.FILTER_OBJECT)),
                    arguments("{\"nam\": \"sapl.attribute\"}", ERROR_UNKNOWN_MEMBER.formatted("nam")),
                    arguments("{\"name\": 42}", ERROR_NOT_A_TEXT.formatted("name")),
                    arguments("{\"library\": 42}", ERROR_NOT_A_TEXT.formatted("library")),
                    arguments("{\"name\": \"sapl.attribute\", \"library\": \"sapl\"}", ERROR_NAME_AND_LIBRARY),
                    arguments("{\"library\": \"sapl.\"}", null),
                    arguments("{\"entity\": 1, \"environment\": true}", ERROR_ENTITY_AND_ENVIRONMENT),
                    arguments("{\"environment\": 1}", ERROR_NOT_A_BOOLEAN.formatted("environment")),
                    arguments("{\"arguments\": [1]}", ERROR_NOT_AN_OBJECT.formatted(RequestReader.ARGUMENTS)),
                    arguments("{\"arguments\": {\"first\": 1}}", ERROR_ARGUMENT_POSITION.formatted("first")),
                    arguments("{\"arguments\": {\"-1\": 1}}", ERROR_ARGUMENT_POSITION.formatted("-1")),
                    arguments("{\"arguments\": {\"1.5\": 1}}", ERROR_ARGUMENT_POSITION.formatted("1.5")),
                    arguments("{\"arguments\": {\"2\": 1}, \"argumentCount\": 2}", null),
                    arguments("{\"argumentCount\": -1}",
                            ERROR_NOT_A_WHOLE_NUMBER.formatted("argumentCount", 0, Integer.MAX_VALUE)),
                    arguments("{\"argumentCount\": 1.5}",
                            ERROR_NOT_A_WHOLE_NUMBER.formatted("argumentCount", 0, Integer.MAX_VALUE)));
        }
    }

    @Nested
    @DisplayName("asked for an attribute repository instance")
    class AskedForAnInstance {

        private static final String DENYING = "denying";
        private static final String SECOND  = "second";

        private final InMemoryAttributeRepository denying = new InMemoryAttributeRepository();
        private final InMemoryAttributeRepository second  = new InMemoryAttributeRepository();

        private AttributeRepositoryRegistry instances;
        private AttributeApiService         ofInstances;

        @BeforeEach
        void buildInstances() {
            instances   = AttributeRepositoryRegistry.builder().registerDenying(DENYING, denying, Set.of(PDP_ID))
                    .register(SECOND, second).build();
            ofInstances = new AttributeApiService(instances, properties);
        }

        @AfterEach
        void closeInstances() {
            instances.close();
        }

        @MethodSource("requestsWithoutInstance")
        @ParameterizedTest(name = "{0} of {1}")
        @DisplayName("every operation refuses the same way when the caller gets no instance under the name")
        void whenCallerGetsNoInstanceThenRefused(String operation, String description, String attributeRepository,
                InstanceRequest request) {
            assertThatExceptionOfType(NoSuchAttributeRepositoryException.class)
                    .isThrownBy(() -> request.on(ofInstances, attributeRepository));
        }

        static Stream<Arguments> requestsWithoutInstance() {
            val names      = Map.of("an instance the node does not have", "unknown",
                    "an instance the PDP id may not use", DENYING, "a text that is no name of an instance",
                    "Volatile\nforged", "an empty name", "");
            val operations = Map.<String, InstanceRequest>of("read",
                    (service, name) -> service.read(PDP_ID, name, ADDRESS), "write",
                    (service, name) -> service.write(PDP_ID, name, WRITE), "delete",
                    (service, name) -> service.delete(PDP_ID, name, "{\"addresses\":[{\"name\":\"sapl.attribute\"}]}"),
                    "list", (service, name) -> service.list(PDP_ID, name, null), "count",
                    (service, name) -> service.count(PDP_ID, name, null));
            return operations.entrySet().stream().flatMap(operation -> names.entrySet().stream()
                    .map(name -> arguments(operation.getKey(), name.getKey(), name.getValue(), operation.getValue())));
        }

        @Test
        @DisplayName("a refused write leaves the instance the PDP id may not use without a value")
        void whenWriteRefusedThenNothingWritten() {
            assertThatExceptionOfType(NoSuchAttributeRepositoryException.class)
                    .isThrownBy(() -> ofInstances.write(PDP_ID, DENYING, WRITE));

            assertThat(denying.count(PDP_ID, AttributeFilter.ALL)).isZero();
        }

        @Test
        @DisplayName("a write reaches only the instance it names")
        void whenWrittenToAnInstanceThenOnlyThatInstanceHoldsTheValue() {
            ofInstances.write(PDP_ID, SECOND, WRITE);

            assertThat(ofInstances.read(PDP_ID, SECOND, ADDRESS)).hasToString("\"x\"");
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> ofInstances.read(PDP_ID, VOLATILE, ADDRESS));
        }

        @FunctionalInterface
        interface InstanceRequest {
            void on(AttributeApiService service, String attributeRepository);
        }
    }

    @Nested
    @DisplayName("changing values")
    class Changing {

        @Test
        @DisplayName("a value written is in the repository, under the PDP id of the caller")
        void whenWrittenThenUnderThePdpIdOfTheCaller() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"entity":"alice","name":"sapl.attribute","arguments":[42],"value":"x"}]}""");

            val address = new AttributeAddress(Value.of("alice"), "sapl.attribute", List.of(Value.of(42)));
            assertThat(repository.get(PDP_ID, address)).isEqualTo(new Present(Value.of("x")));
        }

        @Test
        @DisplayName("numbers of the entity, the arguments and the value keep every digit")
        void whenNumbersWrittenThenExact() {
            val exact = "0.1000000000000000000000000000000000000001";
            service.write(PDP_ID, VOLATILE,
                    "{\"operations\":[{\"entity\":%s,\"name\":\"sapl.attribute\",\"arguments\":[%s],\"value\":%s}]}"
                            .formatted(exact, exact, exact));

            val address = new AttributeAddress(Value.of(new BigDecimal(exact)), "sapl.attribute",
                    List.of(Value.of(new BigDecimal(exact))));
            assertThat(repository.get(PDP_ID, address)).isEqualTo(new Present(ValueJsonMarshaller.json(exact)));
        }

        @Test
        @DisplayName("an address without entity is an environment attribute, one with the entity null is not")
        void whenEntityMissingThenEnvironmentAndNullIsAnEntity() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"name":"sapl.attribute","value":"environment"},
                                   {"entity":null,"name":"sapl.attribute","value":"null"}]}""");

            assertThat(service).satisfies(actual -> {
                assertThat(actual.read(PDP_ID, VOLATILE, ADDRESS)).hasToString("\"environment\"");
                assertThat(actual.read(PDP_ID, VOLATILE, "{\"entity\":null,\"name\":\"sapl.attribute\"}"))
                        .hasToString("\"null\"");
            });
        }

        @Test
        @DisplayName("a value with a time to live ends, one without stays")
        void whenTimeToLiveGivenThenValueEnds() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"name":"sapl.ending","value":1,"ttl":1},{"name":"sapl.staying","value":2}]}""");

            await().atMost(TEST_WAIT).untilAsserted(() -> assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\":\"sapl.ending\"}")));
            assertThat(service.read(PDP_ID, VOLATILE, "{\"name\":\"sapl.staying\"}")).hasToString("2");
        }

        @Test
        @DisplayName("a write writes and deletes in one transaction")
        void whenWriteWritesAndDeletesThenAllApplied() {
            service.write(PDP_ID, VOLATILE, "{\"operations\":[{\"name\":\"sapl.other\",\"value\":1}]}");

            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"op":"write","name":"sapl.attribute","value":"x"},
                                   {"op":"delete","name":"sapl.other"}]}""");
            assertThat(service.read(PDP_ID, VOLATILE, ADDRESS)).hasToString("\"x\"");
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, "{\"name\":\"sapl.other\"}"));
        }

        @Test
        @DisplayName("a delete removes the values of all its addresses, also where there is none")
        void whenDeleteThenAllRemoved() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"name":"sapl.attribute","value":1},{"name":"sapl.other","value":2}]}""");

            service.delete(PDP_ID, VOLATILE, """
                    {"addresses":[{"name":"sapl.attribute"},{"name":"sapl.other"},{"name":"sapl.none"}]}""");
            assertThat(service.count(PDP_ID, VOLATILE, null)).isZero();
        }

        @Test
        @DisplayName("a change whose result does not arrive in time is unavailable, never pending")
        void whenResultDoesNotArriveInTimeThenUnavailable() {
            val silent = new AttributeApiService(registryOf(new AnsweringRepository(null)), properties, SHORT_WAIT);

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> silent.write(PDP_ID, VOLATILE, WRITE))
                    .withMessage(AttributeApiService.ERROR_NO_RESULT);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a change the repository cannot take now is unavailable")
        @EnumSource(value = Reason.class, names = { "QUEUE_FULL", "TIMED_OUT", "CLOSED" })
        void whenRejectedForNowThenUnavailable(Reason reason) {
            val rejecting = new AttributeApiService(registryOf(new AnsweringRepository(new Rejected(reason))),
                    properties);

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> rejecting.write(PDP_ID, VOLATILE, WRITE));
        }

        @Test
        @DisplayName("a change the repository can never store is too large, so that the caller does not try again")
        void whenRejectedAsTooLargeThenTooLarge() {
            val rejecting = new AttributeApiService(registryOf(new AnsweringRepository(new Rejected(TOO_LARGE))),
                    properties);

            assertThatExceptionOfType(TransactionTooLargeException.class)
                    .isThrownBy(() -> rejecting.write(PDP_ID, VOLATILE, WRITE))
                    .withMessage(AttributeApiService.ERROR_TOO_LARGE);
        }

        @Test
        @DisplayName("a change with a value over the value limit is too large, and the message names the limit")
        void whenRejectedAsValueTooLargeThenTooLargeNamingTheLimit() {
            val maxValueBytes = 64;
            val rejecting     = new AttributeApiService(
                    registryOf(new AnsweringRepository(new ValueTooLarge(maxValueBytes))), properties);

            assertThatExceptionOfType(TransactionTooLargeException.class)
                    .isThrownBy(() -> rejecting.write(PDP_ID, VOLATILE, WRITE))
                    .withMessage(AttributeApiService.ERROR_VALUE_TOO_LARGE.formatted(maxValueBytes));
        }

        @Test
        @DisplayName("a change the database refuses for its data is refused, so that the caller does not try again")
        void whenRejectedAsRefusedThenRefused() {
            val rejecting = new AttributeApiService(registryOf(new AnsweringRepository(new Rejected(REFUSED))),
                    properties);

            assertThatExceptionOfType(TransactionRefusedException.class)
                    .isThrownBy(() -> rejecting.write(PDP_ID, VOLATILE, WRITE))
                    .withMessage(AttributeApiService.ERROR_REFUSED);
        }
    }

    @Nested
    @DisplayName("reading values")
    class Reading {

        private static final String SELECTION = """
                {"operations":[
                  {"name":"time.now","value":1},
                  {"name":"time.zone","value":2},
                  {"name":"timer.left","value":3},
                  {"entity":1,"name":"user.role","value":4},
                  {"entity":1.0,"name":"user.age","value":5},
                  {"entity":null,"name":"user.role","value":6},
                  {"name":"user.role","arguments":["admin",{"b":2,"a":1}],"value":7},
                  {"entity":"alice","name":"user.role","arguments":["admin"],"value":8}]}""";

        @Test
        @DisplayName("reads the bare value of an address")
        void whenReadThenBareValue() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"entity":"alice","name":"sapl.attribute","arguments":[1],"value":{"a":[1,2]}}]}""");

            assertThat(service.read(PDP_ID, VOLATILE, """
                    {"entity":"alice","name":"sapl.attribute","arguments":[1.0]}""")).hasToString("""
                    {"a":[1,2]}""");
        }

        @Test
        @DisplayName("an address without a value is not found")
        void whenNoValueThenNotFound() {
            assertThatExceptionOfType(NoSuchElementException.class)
                    .isThrownBy(() -> service.read(PDP_ID, VOLATILE, ADDRESS));
        }

        @Test
        @DisplayName("lists entity, name, arguments and value of each attribute of the PDP id, without the entity of an environment attribute")
        void whenListedThenEachAttributeWithItsAddress() {
            service.write(PDP_ID, VOLATILE, """
                    {"operations":[{"entity":"alice","name":"sapl.attribute","arguments":[42],"value":"x"},
                                   {"name":"sapl.environment","value":"y"}]}""");
            service.write(OTHER_PDP_ID, VOLATILE, WRITE);

            assertThat(service.list(PDP_ID, VOLATILE, null)).map(JsonNode::toString).containsExactlyInAnyOrder("""
                    {"entity":"alice","name":"sapl.attribute","arguments":[42],"value":"x"}""", """
                    {"name":"sapl.environment","arguments":[],"value":"y"}""");
        }

        @MethodSource("filters")
        @ParameterizedTest(name = "{0}")
        @DisplayName("lists and counts exactly the values a filter selects, comparing as SAPL does")
        void whenFilteredThenExactlySelected(String filter, Set<Integer> selected) {
            service.write(PDP_ID, VOLATILE, SELECTION);

            assertThat(valuesOf(service.list(PDP_ID, VOLATILE, "{\"filter\": " + filter + "}"))).isEqualTo(selected);
            assertThat(service.count(PDP_ID, VOLATILE, "{\"filter\": " + filter + "}")).isEqualTo(selected.size());
        }

        static Stream<Arguments> filters() {
            return Stream.of(arguments("{}", Set.of(1, 2, 3, 4, 5, 6, 7, 8)),
                    arguments("{\"name\": \"user.role\"}", Set.of(4, 6, 7, 8)),
                    arguments("{\"library\": \"time\"}", Set.of(1, 2)),
                    arguments("{\"environment\": true}", Set.of(1, 2, 3, 7)),
                    arguments("{\"environment\": false}", Set.of(1, 2, 3, 4, 5, 6, 7, 8)),
                    arguments("{\"entity\": 1}", Set.of(4, 5)), arguments("{\"entity\": null}", Set.of(6)),
                    arguments("{\"name\": \"user.role\", \"arguments\": {\"0\": \"admin\"}}", Set.of(7, 8)),
                    arguments("{\"arguments\": {\"1\": {\"a\": 1, \"b\": 2.0}}}", Set.of(7)),
                    arguments("{\"argumentCount\": 1}", Set.of(8)),
                    arguments("{\"name\": \"user.role\", \"argumentCount\": 0}", Set.of(4, 6)));
        }

        @Test
        @DisplayName("lists one page after another, each value once")
        void whenPagedThenEachValueOnce() {
            service.write(PDP_ID, VOLATILE, SELECTION);

            val first  = valuesOf(service.list(PDP_ID, VOLATILE, "{\"limit\": 5}"));
            val second = valuesOf(service.list(PDP_ID, VOLATILE, "{\"limit\": 5, \"offset\": 5}"));

            assertThat(first).hasSize(5).doesNotContainAnyElementsOf(second);
            assertThat(second).hasSize(3);
        }

        @MethodSource("reads")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a read of a closed repository is unavailable")
        void whenRepositoryClosedThenReadsUnavailable(String read, Consumer<AttributeApiService> reading) {
            repository.close();

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> reading.accept(service));
        }

        @MethodSource("reads")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a read of a repository without a reader is unavailable")
        void whenRepositoryHasNoReaderThenReadsUnavailable(String read, Consumer<AttributeApiService> reading) {
            val withoutReader = new AttributeApiService(registryOf(new AnsweringRepository(null)), properties);

            assertThatExceptionOfType(AttributeRepositoryUnavailableException.class)
                    .isThrownBy(() -> reading.accept(withoutReader)).withMessage(ERROR_NOT_READABLE);
        }

        static Stream<Arguments> reads() {
            return Stream.of(
                    arguments("read",
                            (Consumer<AttributeApiService>) service -> service.read(PDP_ID, VOLATILE, ADDRESS)),
                    arguments("list", (Consumer<AttributeApiService>) service -> service.list(PDP_ID, VOLATILE, null)),
                    arguments("count",
                            (Consumer<AttributeApiService>) service -> service.count(PDP_ID, VOLATILE, null)));
        }

        private static Set<Integer> valuesOf(List<JsonNode> entries) {
            return entries.stream().map(entry -> entry.get("value").asInt()).collect(Collectors.toSet());
        }
    }

    @Nested
    @DisplayName("two PDP ids with the same address")
    class TwoPdpIdsWithTheSameAddress {

        private static final String DELETE = """
                {"addresses":[{"name":"sapl.attribute"}]}""";

        @Test
        @DisplayName("each PDP id reads, lists and counts only its own value")
        void whenWrittenUnderBothPdpIdsThenEachReadsListsAndCountsItsOwnValue() {
            service.write(PDP_ID, VOLATILE, writing(1));
            service.write(OTHER_PDP_ID, VOLATILE, writing(2));

            assertThat(service).satisfies(actual -> assertThat(actual.read(PDP_ID, VOLATILE, ADDRESS)).hasToString("1"),
                    actual -> assertThat(actual.read(OTHER_PDP_ID, VOLATILE, ADDRESS)).hasToString("2"),
                    actual -> assertThat(actual.list(PDP_ID, VOLATILE, null)).map(entry -> entry.get("value").asInt())
                            .containsExactly(1),
                    actual -> assertThat(actual.list(OTHER_PDP_ID, VOLATILE, null))
                            .map(entry -> entry.get("value").asInt()).containsExactly(2),
                    actual -> assertThat(actual.count(PDP_ID, VOLATILE, null)).isOne(),
                    actual -> assertThat(actual.count(OTHER_PDP_ID, VOLATILE, null)).isOne());
        }

        @Test
        @DisplayName("a value written under one PDP id is not found under the other")
        void whenWrittenUnderOnePdpIdThenNotFoundUnderTheOther() {
            service.write(PDP_ID, VOLATILE, writing(1));

            assertThat(service).satisfies(
                    actual -> assertThatExceptionOfType(NoSuchElementException.class)
                            .isThrownBy(() -> actual.read(OTHER_PDP_ID, VOLATILE, ADDRESS)),
                    actual -> assertThat(actual.list(OTHER_PDP_ID, VOLATILE, null)).isEmpty(),
                    actual -> assertThat(actual.count(OTHER_PDP_ID, VOLATILE, null)).isZero());
        }

        @Test
        @DisplayName("a delete under one PDP id leaves the value of the other")
        void whenDeletedUnderOnePdpIdThenTheValueOfTheOtherStays() {
            service.write(PDP_ID, VOLATILE, writing(1));
            service.write(OTHER_PDP_ID, VOLATILE, writing(2));

            service.delete(PDP_ID, VOLATILE, DELETE);

            assertThat(service).satisfies(
                    actual -> assertThatExceptionOfType(NoSuchElementException.class)
                            .isThrownBy(() -> actual.read(PDP_ID, VOLATILE, ADDRESS)),
                    actual -> assertThat(actual.read(OTHER_PDP_ID, VOLATILE, ADDRESS)).hasToString("2"));
        }

        @Test
        @DisplayName("a write under one PDP id does not change the value of the other")
        void whenWrittenAgainUnderOnePdpIdThenTheValueOfTheOtherStays() {
            service.write(PDP_ID, VOLATILE, writing(1));
            service.write(OTHER_PDP_ID, VOLATILE, writing(2));

            service.write(PDP_ID, VOLATILE, writing(3));

            assertThat(service).satisfies(actual -> assertThat(actual.read(PDP_ID, VOLATILE, ADDRESS)).hasToString("3"),
                    actual -> assertThat(actual.read(OTHER_PDP_ID, VOLATILE, ADDRESS)).hasToString("2"));
        }

        private static String writing(int value) {
            return """
                    {"operations":[{"name":"sapl.attribute","value":%d}]}""".formatted(value);
        }
    }

    /** A request with a body. */
    @FunctionalInterface
    interface Request {
        Object send(AttributeApiService service, String pdpId, @Nullable String body);

        default Object send(AttributeApiService service, String body) {
            return send(service, PDP_ID, body);
        }
    }

    /** A request about one address. */
    @FunctionalInterface
    interface AddressRequest {
        void send(AttributeApiService service, String address);
    }

    /** A repository that tells a fixed result, or none, and has no reader. */
    private record AnsweringRepository(@Nullable PublishResult result) implements AttributeRepository {

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            if (result != null) {
                callback.accept(result);
            }
        }

        @Override
        public void publish(Transaction transaction) {
            // tells no result
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            // tells nothing
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            // never answers
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            // nothing is subscribed
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    /** A registry whose one instance volatile is the given attribute repository. */
    private static AttributeRepositoryRegistry registryOf(AttributeRepository repository) {
        return AttributeRepositoryRegistry.builder().register(VOLATILE, repository).build();
    }

    private static String withArguments(int count) {
        val arguments = IntStream.rangeClosed(1, count).mapToObj(String::valueOf).collect(Collectors.joining(","));
        return "{\"name\": \"sapl.attribute\", \"arguments\": [" + arguments + "]}";
    }

    private static String withMember(String object, String member) {
        val inner = object.substring(1, object.length() - 1).strip();
        return inner.isEmpty() ? "{" + member + "}" : "{" + member + ", " + inner + "}";
    }
}
