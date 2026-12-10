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

import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryInstances.ERROR_NOT_ALLOWED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryInstances.ERROR_NOT_AN_INSTANCE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryInstances.VOLATILE;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver.Resolution.Refused;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver.Resolution.Resolved;
import io.sapl.pdp.configuration.EmptyExtensionsProcessor;
import io.sapl.pdp.configuration.PdpState;
import io.sapl.pdp.configuration.PdpStatus;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import io.sapl.pdp.configuration.PreparationResult.Rejected;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.StaticPluginsSource;
import lombok.val;

@DisplayName("AttributeRepositorySelection")
class AttributeRepositorySelectionTests {

    private static final Duration WAIT       = Duration.ofSeconds(20);
    private static final PdpData  EMPTY_DATA = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
    private static final String   ALPHA      = "alpha";
    private static final String   KUNDEA     = "kundea";
    private static final String   KUNDEB     = "kundeb";
    private static final String   DISABLED   = "disabled";

    /** The one address of these tests. Only the PDP id tells its values apart. */
    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of());

    private InMemoryAttributeRepository     volatileRepository;
    private InMemoryAttributeRepository     kundea;
    private InMemoryAttributeRepository     kundeb;
    private MultiplexingAttributeRepository multiplexer;
    private AttributeRepositorySelection    selection;

    @BeforeEach
    void setUp() {
        volatileRepository = new InMemoryAttributeRepository();
        kundea             = new InMemoryAttributeRepository();
        kundeb             = new InMemoryAttributeRepository();
        val instances = new AttributeRepositoryInstances(List.of(
                new AttributeRepositoryInstance(VOLATILE, volatileRepository, new PdpIds(null, Set.of("denied"))),
                new AttributeRepositoryInstance(KUNDEA, kundea, new PdpIds(Set.of(ALPHA, "beta"), null)),
                new AttributeRepositoryInstance(KUNDEB, kundeb, new PdpIds(null, Set.of("beta")))), VOLATILE);
        multiplexer = new MultiplexingAttributeRepository(instances);
        multiplexer.registerListener(ContractRecorder.recording());
        selection = new AttributeRepositorySelection(instances, multiplexer, new EmptyExtensionsProcessor());
    }

    @AfterEach
    void tearDown() {
        multiplexer.close();
    }

    @Nested
    @DisplayName("resolves the name of the instance of a configuration")
    class Resolves {

        @MethodSource("acceptedChoices")
        @ParameterizedTest(name = "{0}")
        @DisplayName("to the name of the instance if the instance is enabled and allows the PDP id")
        void whenInstanceEnabledAndAllowsPdpIdThenResolvedToItsName(String description, String pdpId,
                @Nullable String choice, String name) {
            assertThat(selection.resolve(pdpId, choice)).isEqualTo(new Resolved(name));
        }

        static Stream<Arguments> acceptedChoices() {
            return Stream.of(arguments("no choice, so the default instance", ALPHA, null, VOLATILE),
                    arguments("the default instance by name", ALPHA, VOLATILE, VOLATILE),
                    arguments("an instance whose allow names the PDP id", ALPHA, KUNDEA, KUNDEA),
                    arguments("an instance whose deny does not name the PDP id", ALPHA, KUNDEB, KUNDEB));
        }

        @MethodSource("refusedChoices")
        @ParameterizedTest(name = "{0}")
        @DisplayName("and refuses it with a message that names the PDP id and the instance")
        void whenInstanceNotEnabledOrNotAllowedThenRefusedNamingPdpIdAndInstance(String description, String pdpId,
                @Nullable String choice, String reason) {
            assertThat(selection.resolve(pdpId, choice)).isEqualTo(new Refused(reason));
        }

        static Stream<Arguments> refusedChoices() {
            return Stream.of(
                    arguments("an unknown instance", ALPHA, "unknown",
                            ERROR_NOT_AN_INSTANCE.formatted(ALPHA, "unknown")),
                    arguments("a disabled instance", ALPHA, DISABLED, ERROR_NOT_AN_INSTANCE.formatted(ALPHA, DISABLED)),
                    arguments("an instance whose allow does not name the PDP id", "gamma", KUNDEA,
                            ERROR_NOT_ALLOWED.formatted(KUNDEA, "gamma")),
                    arguments("an instance whose deny names the PDP id", "beta", KUNDEB,
                            ERROR_NOT_ALLOWED.formatted(KUNDEB, "beta")),
                    arguments("no choice and a default instance that denies the PDP id", "denied", null,
                            ERROR_NOT_ALLOWED.formatted(VOLATILE, "denied")),
                    arguments("a choice in another case than the name", ALPHA, "KundeA",
                            ERROR_NOT_AN_INSTANCE.formatted(ALPHA, "KundeA")));
        }

    }

    @Nested
    @DisplayName("prepares a configuration")
    class Prepares {

        @Test
        @DisplayName("by leaving its extensions to the processor it wraps, which rejects a required one it does not support")
        void whenRequiredExtensionUnsupportedThenRejectedByWrappedProcessor() {
            val configuration = new PDPConfiguration(ALPHA, "cfg", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                    List.of(), EMPTY_DATA, Map.of("upstreams", Value.EMPTY_OBJECT), Map.of(), Set.of("upstreams"));

            assertThat(selection.prepare(ALPHA, configuration)).isInstanceOf(Rejected.class);
        }

        @Test
        @DisplayName("and accepts one whose extensions the wrapped processor accepts")
        void whenExtensionsAcceptedThenAccepted() {
            assertThat(selection.prepare(ALPHA, configuration(ALPHA, KUNDEA))).isInstanceOf(Accepted.class);
        }
    }

    @Nested
    @DisplayName("deploys a configuration")
    class Deploys {

        @Test
        @DisplayName("by letting its PDP id use the chosen instance from then on, without closing the one before")
        void whenCommittedThenPdpIdUsesChosenInstanceAndTheOneBeforeStaysOpen() {
            selection.commit(ALPHA, configuration(ALPHA, KUNDEA));
            assertThat(publish(ALPHA, 1)).isEqualTo(APPLIED);

            selection.commit(ALPHA, configuration(ALPHA, KUNDEB));
            assertThat(publish(ALPHA, 2)).isEqualTo(APPLIED);

            assertThat(List.of(kundea.get(ALPHA, ADDRESS), kundeb.get(ALPHA, ADDRESS), multiplexer.get(ALPHA, ADDRESS)))
                    .containsExactly(present(1), present(2), present(2));
        }

        @Test
        @DisplayName("and leaves a PDP id whose configuration is removed without an instance, so that the default instance gets nothing of it")
        void whenRemovedThenPdpIdUsesNoInstance() {
            selection.commit(ALPHA, configuration(ALPHA, KUNDEA));
            publish(ALPHA, 1);

            selection.remove(ALPHA);

            assertThat(multiplexer.get(ALPHA, ADDRESS)).isInstanceOf(Unavailable.class);
            assertThat(publish(ALPHA, 3)).isEqualTo(new PublishResult.Rejected(CLOSED));
            assertThat(List.of(volatileRepository.get(ALPHA, ADDRESS), kundea.get(ALPHA, ADDRESS)))
                    .containsExactly(AttributeValue.ABSENT, present(1));
        }
    }

    @Nested
    @DisplayName("in a PDP")
    class InAPdp {

        @MethodSource("namedInstances")
        @ParameterizedTest(name = "{0}")
        @DisplayName("lets every attribute of a configuration name the resolved instance")
        void whenConfigurationActiveThenItsAttributesNameTheResolvedInstance(String description,
                @Nullable String choice, String name) {
            try (val source = voterSource()) {
                source.loadConfiguration(configuration(ALPHA, choice));

                val context = EvaluationContext.of(
                        ALPHA, "cfg", "subscription", AuthorizationSubscription.of(Value.of("subject"),
                                Value.of("action"), Value.of("resource"), Value.UNDEFINED),
                        new DefaultFunctionBroker());
                assertThat(source.getCurrentConfiguration(ALPHA).orElseThrow().voter().evaluate(context)
                        .attributeDependencies().invocations())
                        .extracting(AttributeFinderInvocation::attributeRepository).containsExactly(name);
            }
        }

        static Stream<Arguments> namedInstances() {
            return Stream.of(arguments("a configuration without a choice names the default instance", null, VOLATILE),
                    arguments("a configuration with a choice names the chosen instance", KUNDEA, KUNDEA));
        }

        @Test
        @DisplayName("keeps the configuration before and its instance active when a new configuration names an instance it cannot use")
        void whenNewConfigurationRefusedThenConfigurationBeforeAndItsInstanceStayActive() {
            try (val source = voterSource()) {
                source.loadConfiguration(configuration(ALPHA, KUNDEA, "before"));
                val before = source.getCurrentConfiguration(ALPHA);

                source.loadConfiguration(configuration(ALPHA, "unknown", "after"));

                assertThat(source.getPdpStatus(ALPHA)).get().returns(PdpState.STALE, PdpStatus::state)
                        .returns("before", PdpStatus::configurationId)
                        .satisfies(status -> assertThat(status.lastError())
                                .contains(ERROR_NOT_AN_INSTANCE.formatted(ALPHA, "unknown")));
                assertThat(source.getCurrentConfiguration(ALPHA)).containsSame(before.orElseThrow());
                assertThat(publish(ALPHA, 1)).isEqualTo(APPLIED);
                assertThat(kundea.get(ALPHA, ADDRESS)).isEqualTo(present(1));
            }
        }

        @Test
        @DisplayName("keeps the configuration before and its instance active when a new configuration that names another instance does not compile")
        void whenNewConfigurationDoesNotCompileThenConfigurationBeforeAndItsInstanceStayActive() {
            try (val source = voterSource()) {
                source.loadConfiguration(configuration(ALPHA, KUNDEA, "before"));
                val before = source.getCurrentConfiguration(ALPHA);

                source.loadConfiguration(configuration(ALPHA, KUNDEB, "after", "policy \"p\" permit <test.a"));

                assertThat(source.getPdpStatus(ALPHA)).get().returns(PdpState.STALE, PdpStatus::state).returns("before",
                        PdpStatus::configurationId);
                assertThat(source.getCurrentConfiguration(ALPHA)).containsSame(before.orElseThrow());
                assertThat(publish(ALPHA, 1)).isEqualTo(APPLIED);
                assertThat(List.of(kundea.get(ALPHA, ADDRESS), kundeb.get(ALPHA, ADDRESS))).containsExactly(present(1),
                        AttributeValue.ABSENT);
            }
        }

        @Test
        @DisplayName("gives a new PDP id no PDP and no instance when its first configuration names an instance it cannot use")
        void whenFirstConfigurationRefusedThenNoPdp() {
            try (val source = voterSource()) {
                source.loadConfiguration(configuration("gamma", KUNDEA, "first"));

                assertThat(source.getCurrentConfiguration("gamma")).isEmpty();
                assertThat(source.getPdpStatus("gamma")).get().returns(PdpState.ERROR, PdpStatus::state);
                assertThat(publish("gamma", 1)).isEqualTo(new PublishResult.Rejected(CLOSED));
                assertThat(volatileRepository.get("gamma", ADDRESS)).isEqualTo(AttributeValue.ABSENT);
            }
        }
    }

    private PdpVoterSource voterSource() {
        return new PdpVoterSource(new StaticPluginsSource(new PluginsBundle(new DefaultFunctionBroker())),
                Clock.systemUTC(), selection, selection);
    }

    private static PDPConfiguration configuration(String pdpId, @Nullable String choice) {
        return configuration(pdpId, choice, "cfg");
    }

    private static PDPConfiguration configuration(String pdpId, @Nullable String choice, String configurationId) {
        return configuration(pdpId, choice, configurationId, "policy \"p\" permit <test.a>;");
    }

    private static PDPConfiguration configuration(String pdpId, @Nullable String choice, String configurationId,
            String policy) {
        return new PDPConfiguration(pdpId, configurationId, CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                List.of(policy), EMPTY_DATA, Map.of(), Map.of(), Set.of(), UnknownProvenance.INSTANCE, null, choice);
    }

    private PublishResult publish(String pdpId, long number) {
        val result = new CompletableFuture<PublishResult>();
        multiplexer.put(pdpId, ADDRESS, Value.of(number), result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    private static Present present(long number) {
        return new Present(Value.of(number));
    }
}
