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

import static com.github.valfirst.slf4jtest.LoggingEvent.error;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryExtensionsProcessor.ERROR_BUILD_FAILED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryExtensionsProcessor.ERROR_INVALID_SETTINGS;
import static io.sapl.extensions.attributerepository.AttributeRepositoryExtensionsProcessor.ERROR_NOT_AN_OBJECT;
import static io.sapl.extensions.attributerepository.AttributeRepositoryExtensionsProcessor.EXTENSION;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.pdp.configuration.PreparationResult;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import lombok.val;

@DisplayName("AttributeRepositoryExtensionsProcessor")
class AttributeRepositoryExtensionsProcessorTests {

    private static final String           PDP_ID    = "alpha";
    private static final AttributeAddress ADDRESS   = new AttributeAddress(null, "test.a", List.of(), PDP_ID);
    private static final AttributeAddress OTHER     = new AttributeAddress(null, "test.a", List.of(), "beta");
    private static final Present          ONE       = new Present(Value.of(1));
    private static final ObjectValue      IN_MEMORY = ObjectValue.builder()
            .put("type", Value.of(AttributeRepositoryFactory.MEMORY)).build();
    private static final ObjectValue      ON_HOST_A = ObjectValue.builder()
            .put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).put("host", Value.of("a")).build();
    private static final ObjectValue      ON_HOST_B = ObjectValue.builder()
            .put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).put("host", Value.of("b")).build();

    @Nested
    @DisplayName("preparing a configuration")
    class Preparing {

        private final MultiplexingAttributeRepository        repositories = new MultiplexingAttributeRepository(
                new InMemoryAttributeRepository());
        private final AttributeRepositoryExtensionsProcessor processor    = new AttributeRepositoryExtensionsProcessor(
                repositories, 8);

        @AfterEach
        void tearDown() {
            repositories.close();
        }

        @MethodSource("configurations")
        @ParameterizedTest(name = "{0}")
        @DisplayName("accepts one without the extension or naming an available type, and rejects any other")
        void whenPreparedThenAcceptedOrRejectedWithReason(String description, PDPConfiguration configuration,
                PreparationResult expected) {
            assertThat(processor.prepare(PDP_ID, configuration)).isEqualTo(expected);
        }

        static Stream<Arguments> configurations() {
            val unknownType = ObjectValue.builder().put("type", Value.of("cassandra")).build();
            val withoutType = ObjectValue.builder().put("host", Value.of("a")).build();
            val type        = ObjectValue.builder().put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).build();
            val notAnObject = new PreparationResult.Rejected(ERROR_NOT_AN_OBJECT.formatted(EXTENSION));
            val memoryCased = ObjectValue.builder().put("type", Value.of("Memory")).build();
            val memoryMore  = ObjectValue.builder().putAll(IN_MEMORY).put("host", Value.of("a")).build();
            val password    = ObjectValue.builder().put("password", Value.of("secret")).build();
            return Stream.of(arguments("without the extension", configuration(null, null), new Accepted()),
                    arguments("naming an available type", configuration(type, null), new Accepted()),
                    arguments("naming memory", configuration(IN_MEMORY, null), new Accepted()),
                    arguments("naming memory in another case", configuration(memoryCased, null), new Accepted()),
                    arguments("naming memory with a setting it does not use and secrets",
                            configuration(memoryMore, password), new Accepted()),
                    arguments("a largest value for memory as large as memory takes",
                            withMaxValueBytes(AttributeRepositoryFactory.MEMORY,
                                    Value.of(AttributeRepositoryFactory.MOST_MEMORY_VALUE_BYTES)),
                            new Accepted()),
                    arguments("naming an unavailable type", configuration(unknownType, null),
                            new PreparationResult.Rejected(AttributeRepositoryFactory.ERROR_UNKNOWN_TYPE
                                    .formatted("cassandra", AttributeRepositoryFactory.availableTypes()))),
                    arguments("naming no type", configuration(withoutType, null),
                            new PreparationResult.Rejected(ProviderFields.ERROR_MISSING_SETTING.formatted("type"))),
                    arguments("an extension that is no object", configuration(Value.of("postgres"), null), notAnObject),
                    arguments("secrets that are no object", configuration(type, Value.of("secret")), notAnObject),
                    arguments("a largest value of one byte", withMaxValueBytes(Value.of(1)), new Accepted()),
                    arguments("a largest value as large as the database holds",
                            withMaxValueBytes(Value.of(TestAttributeRepositoryProvider.MOST_VALUE_BYTES)),
                            new Accepted()),
                    arguments("a largest value written as a text", withMaxValueBytes(Value.of("2048")),
                            new Accepted()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidMaxValueBytes")
        @DisplayName("rejects a largest value that is no whole number from one to what the type holds")
        void whenMaxValueBytesInvalidThenRejected(String description, String type, int mostValueBytes,
                Value maxValueBytes) {
            assertThat(processor.prepare(PDP_ID, withMaxValueBytes(type, maxValueBytes)))
                    .isEqualTo(new PreparationResult.Rejected(ProviderFields.ERROR_INVALID_NUMBER
                            .formatted(AttributeRepositoryFactory.MAX_VALUE_BYTES, 1, mostValueBytes)));
        }

        static Stream<Arguments> invalidMaxValueBytes() {
            return Stream.concat(
                    invalidMaxValueBytes(TestAttributeRepositoryProvider.TYPE,
                            TestAttributeRepositoryProvider.MOST_VALUE_BYTES),
                    Stream.concat(
                            invalidMaxValueBytes(AttributeRepositoryFactory.MEMORY,
                                    AttributeRepositoryFactory.MOST_MEMORY_VALUE_BYTES),
                            Stream.of(invalid("larger than 256 MiB", AttributeRepositoryFactory.MEMORY,
                                    AttributeRepositoryFactory.MOST_MEMORY_VALUE_BYTES,
                                    Value.of(256L * 1024 * 1024 + 1)))));
        }

        private static Stream<Arguments> invalidMaxValueBytes(String type, int mostValueBytes) {
            return Stream.of(invalid("zero", type, mostValueBytes, Value.of(0)),
                    invalid("negative", type, mostValueBytes, Value.of(-1)),
                    invalid("a fraction", type, mostValueBytes, Value.of(1.5)),
                    invalid("a text that is no number", type, mostValueBytes, Value.of("1 MiB")),
                    invalid("a boolean", type, mostValueBytes, Value.TRUE),
                    invalid("larger than the type holds", type, mostValueBytes, Value.of(mostValueBytes + 1L)));
        }

        private static Arguments invalid(String description, String type, int mostValueBytes, Value maxValueBytes) {
            return arguments(description + " for " + type, type, mostValueBytes, maxValueBytes);
        }

        private static PDPConfiguration withMaxValueBytes(Value maxValueBytes) {
            return withMaxValueBytes(TestAttributeRepositoryProvider.TYPE, maxValueBytes);
        }

        private static PDPConfiguration withMaxValueBytes(String type, Value maxValueBytes) {
            return configuration(ObjectValue.builder().put("type", Value.of(type))
                    .put(AttributeRepositoryFactory.MAX_VALUE_BYTES, maxValueBytes).build(), null);
        }
    }

    @Nested
    @DisplayName("committing a configuration")
    class Committing {

        private InMemoryAttributeRepository            shared;
        private MultiplexingAttributeRepository        repositories;
        private AttributeRepositoryExtensionsProcessor processor;

        @BeforeEach
        void setUp() {
            shared       = new InMemoryAttributeRepository();
            repositories = new MultiplexingAttributeRepository(shared);
            repositories.registerListener(changes -> {});
            processor = new AttributeRepositoryExtensionsProcessor(repositories, 8);
        }

        @AfterEach
        void tearDown() {
            repositories.close();
        }

        @Test
        @DisplayName("gives a PDP id with the extension its own repository, built from the extension and its secrets")
        void whenExtensionWithSecretsThenOwnRepository() {
            val type    = ObjectValue.builder().put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).build();
            val secrets = ObjectValue.builder().put("host", Value.of("a")).build();

            processor.commit(PDP_ID, configuration(type, secrets));

            assertThat(publish(repositories)).isEqualTo(APPLIED);
            assertThat(List.of(answerOf(repositories), answerOf(shared))).containsExactly(ONE, ABSENT);
        }

        @Test
        @DisplayName("keeps the repository of a PDP id whose settings did not change")
        void whenSameSettingsAgainThenRepositoryKept() {
            processor.commit(PDP_ID, configuration(ON_HOST_A, null));
            publish(repositories);

            processor.commit(PDP_ID, configuration(ON_HOST_A, null));

            assertThat(answerOf(repositories)).isEqualTo(ONE);
        }

        @Test
        @DisplayName("builds a new repository for a PDP id whose settings changed")
        void whenSettingsChangedThenNewRepository() {
            processor.commit(PDP_ID, configuration(ON_HOST_A, null));
            publish(repositories);

            processor.commit(PDP_ID, configuration(ON_HOST_B, null));

            assertThat(answerOf(repositories)).isEqualTo(ABSENT);
        }

        @Test
        @DisplayName("makes the attributes of a PDP id unavailable while its repository cannot be built")
        void whenRepositoryCannotBeBuiltThenAttributesUnavailable() {
            val withoutHost = ObjectValue.builder().put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).build();

            processor.commit(PDP_ID, configuration(withoutHost, null));

            assertThat(publish(repositories)).isEqualTo(new Rejected(CLOSED));
            assertThat(answerOf(repositories)).isInstanceOf(Unavailable.class);
        }

        @Test
        @DisplayName("logs why the settings of a PDP id are invalid, since that message names no credential")
        void whenSettingsInvalidThenTheirMessageIsLogged() {
            val log         = getTestLogger(AttributeRepositoryExtensionsProcessor.class);
            val withoutHost = ObjectValue.builder().put("type", Value.of(TestAttributeRepositoryProvider.TYPE)).build();
            log.clearAll();

            processor.commit(PDP_ID, configuration(withoutHost, null));

            assertThat(log.getLoggingEvents()).containsExactly(
                    error(ERROR_INVALID_SETTINGS, PDP_ID, ProviderFields.ERROR_MISSING_SETTING.formatted("host")));
        }

        @Test
        @DisplayName("logs only the kind of a failure of the database driver, whose message may carry a credential")
        void whenDriverFailsThenOnlyItsKindIsLogged() {
            val log     = getTestLogger(AttributeRepositoryExtensionsProcessor.class);
            val failing = ObjectValue.builder().put("type", Value.of(TestAttributeRepositoryProvider.TYPE))
                    .put("host", Value.of(TestAttributeRepositoryProvider.FAILING_HOST)).build();
            log.clearAll();

            processor.commit(PDP_ID, configuration(failing, null));

            assertThat(log.getLoggingEvents())
                    .containsExactly(error(ERROR_BUILD_FAILED, PDP_ID, IllegalStateException.class.getName()));
        }

        @MethodSource("largestValues")
        @ParameterizedTest(name = "{0}")
        @DisplayName("lets the repository of a PDP id take a value as large as its settings allow and reject one byte more as too large")
        void whenValueOneByteOverLargestThenRejectedAsTooLarge(String description, ObjectValue settings,
                int maxValueBytes) {
            processor.commit(PDP_ID, configuration(settings, null));

            assertThat(List.of(publish(repositories, textOfBytes(maxValueBytes)),
                    publish(repositories, textOfBytes(maxValueBytes + 1))))
                    .containsExactly(APPLIED, new ValueTooLarge(maxValueBytes));
        }

        static Stream<Arguments> largestValues() {
            val small = 64;
            val large = ValueLimit.DEFAULT_MAX_VALUE_BYTES + small;
            return Stream.of(
                    arguments("the largest value of the settings",
                            ObjectValue.builder().putAll(ON_HOST_A)
                                    .put(AttributeRepositoryFactory.MAX_VALUE_BYTES, Value.of(small)).build(),
                            small),
                    arguments("the default without the setting", ON_HOST_A, ValueLimit.DEFAULT_MAX_VALUE_BYTES),
                    arguments("the largest value of memory", inMemory(small), small),
                    arguments("a largest value of memory above the default", inMemory(large), large),
                    arguments("the default of memory without the setting", IN_MEMORY,
                            ValueLimit.DEFAULT_MAX_VALUE_BYTES));
        }

        @Test
        @DisplayName("applies the largest value of memory to its PDP id only, the other PDP ids in memory keep the default")
        void whenLargestValueOfMemoryThenOtherPdpIdsKeepDefault() {
            val small = 64;
            processor.commit(PDP_ID, configuration(inMemory(small), null));

            assertThat(List.of(publish(repositories, ADDRESS, textOfBytes(small + 1)),
                    publish(repositories, OTHER, textOfBytes(small + 1))))
                    .containsExactly(new ValueTooLarge(small), APPLIED);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("movesWithinMemory")
        @DisplayName("keeps the values of a PDP id in the shared repository when its configuration moves between no extension and memory")
        void whenMovedWithinMemoryThenValuesKept(String description, ObjectValue before, ObjectValue after) {
            processor.commit(PDP_ID, configuration(before, null));
            publish(repositories);

            processor.commit(PDP_ID, configuration(after, null));

            assertThat(List.of(answerOf(repositories), answerOf(shared))).containsExactly(ONE, ONE);
        }

        static Stream<Arguments> movesWithinMemory() {
            return Stream.of(arguments("from no extension to memory", null, inMemory(64)),
                    arguments("from memory to no extension", inMemory(64), null),
                    arguments("from one largest value of memory to another", inMemory(64), inMemory(128)));
        }

        @MethodSource("endings")
        @ParameterizedTest(name = "{0}")
        @DisplayName("lets a PDP id take values up to the default again once its configuration that names memory has no extension or is removed")
        void whenMemoryExtensionGoneThenDefaultLargestValueAgain(String description, Ending ending) {
            val small = 64;
            processor.commit(PDP_ID, configuration(inMemory(small), null));

            ending.end(processor);

            assertThat(publish(repositories, textOfBytes(small + 1))).isEqualTo(APPLIED);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("endingsOfADatabase")
        @DisplayName("lets a PDP id use the shared repository again once its configuration has no extension, is removed or names memory")
        void whenExtensionGoneThenSharedRepositoryAgain(String description, Ending ending) {
            processor.commit(PDP_ID, configuration(ON_HOST_A, null));

            ending.end(processor);

            assertThat(publish(repositories)).isEqualTo(APPLIED);
            assertThat(answerOf(shared)).isEqualTo(ONE);
        }

        static Stream<Arguments> endings() {
            return Stream.of(
                    arguments("without the extension",
                            (Ending) processor -> processor.commit(PDP_ID, configuration(null, null))),
                    arguments("removed", (Ending) processor -> processor.remove(PDP_ID)));
        }

        static Stream<Arguments> endingsOfADatabase() {
            return Stream.concat(endings(), Stream.of(arguments("naming memory",
                    (Ending) processor -> processor.commit(PDP_ID, configuration(IN_MEMORY, null)))));
        }

        @Test
        @DisplayName("gives a PDP id that named memory its own repository once its configuration names a database, and the values in memory back once it names memory again")
        void whenMovedBetweenMemoryAndDatabaseThenValuesOfEachKept() {
            processor.commit(PDP_ID, configuration(IN_MEMORY, null));
            publish(repositories);

            processor.commit(PDP_ID, configuration(ON_HOST_A, null));
            val onDatabase = answerOf(repositories);
            processor.commit(PDP_ID, configuration(IN_MEMORY, null));

            assertThat(List.of(onDatabase, answerOf(repositories))).containsExactly(ABSENT, ONE);
        }
    }

    /** How the configuration of a PDP id ends to name a repository. */
    @FunctionalInterface
    interface Ending {
        void end(AttributeRepositoryExtensionsProcessor processor);
    }

    private static PDPConfiguration configuration(Value extension, Value secrets) {
        val extensions = extension == null ? Map.<String, Value>of() : Map.of(EXTENSION, extension);
        val allSecrets = secrets == null ? Map.<String, Value>of() : Map.of(EXTENSION, secrets);
        return new PDPConfiguration(PDP_ID, "configuration", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT, List.of(),
                new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT), extensions, allSecrets, Set.of());
    }

    private static PublishResult publish(AttributeRepository repository) {
        return publish(repository, ONE.value());
    }

    static PublishResult publish(AttributeRepository repository, Value value) {
        return publish(repository, ADDRESS, value);
    }

    private static PublishResult publish(AttributeRepository repository, AttributeAddress address, Value value) {
        val result = new CompletableFuture<PublishResult>();
        repository.put(address, value, result::complete);
        return result.orTimeout(20, SECONDS).join();
    }

    private static ObjectValue inMemory(int maxValueBytes) {
        return ObjectValue.builder().putAll(IN_MEMORY)
                .put(AttributeRepositoryFactory.MAX_VALUE_BYTES, Value.of(maxValueBytes)).build();
    }

    /** A text whose text for the database has the given bytes in UTF-8: its tag and two quotes, then the text. */
    static Value textOfBytes(int bytes) {
        return Value.of("x".repeat(bytes - 3));
    }

    private static AttributeValue answerOf(AttributeRepository repository) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        repository.subscribe(Set.of(ADDRESS), answer::complete);
        return answer.orTimeout(20, SECONDS).join().get(ADDRESS);
    }
}
