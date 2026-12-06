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

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static com.github.valfirst.slf4jtest.LoggingEvent.error;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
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
import io.sapl.pdp.configuration.PreparationResult;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import lombok.val;

@DisplayName("AttributeRepositoryExtensionsProcessor")
class AttributeRepositoryExtensionsProcessorTests {

    private static final String           PDP_ID    = "alpha";
    private static final AttributeAddress ADDRESS   = new AttributeAddress(null, "test.a", List.of(), PDP_ID);
    private static final Present          ONE       = new Present(Value.of(1));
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
            return Stream.of(arguments("without the extension", configuration(null, null), new Accepted()),
                    arguments("naming an available type", configuration(type, null), new Accepted()),
                    arguments("naming an unavailable type", configuration(unknownType, null),
                            new PreparationResult.Rejected(AttributeRepositoryFactory.ERROR_UNKNOWN_TYPE
                                    .formatted("cassandra", AttributeRepositoryFactory.availableTypes()))),
                    arguments("naming no type", configuration(withoutType, null),
                            new PreparationResult.Rejected(ProviderFields.ERROR_MISSING_SETTING.formatted("type"))),
                    arguments("an extension that is no object", configuration(Value.of("postgres"), null), notAnObject),
                    arguments("secrets that are no object", configuration(type, Value.of("secret")), notAnObject));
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

        @MethodSource("endings")
        @ParameterizedTest(name = "{0}")
        @DisplayName("lets a PDP id use the shared repository again once its configuration has no extension or is removed")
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
        val result = new CompletableFuture<PublishResult>();
        repository.put(ADDRESS, ONE.value(), result::complete);
        return result.orTimeout(20, SECONDS).join();
    }

    private static AttributeValue answerOf(AttributeRepository repository) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        repository.subscribe(Set.of(ADDRESS), answer::complete);
        return answer.orTimeout(20, SECONDS).join().get(ADDRESS);
    }
}
