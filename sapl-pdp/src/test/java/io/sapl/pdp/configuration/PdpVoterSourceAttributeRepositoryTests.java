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
package io.sapl.pdp.configuration;

import static io.sapl.pdp.configuration.NoAttributeRepositoryInstances.ERROR_NO_INSTANCES;
import static io.sapl.pdp.configuration.PdpVoterSource.ERROR_REPOSITORY_NAME_RESOLUTION_MISSING;
import static io.sapl.pdp.configuration.PdpVoterSource.ERROR_CONFIGURATION_REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver.Resolution.Refused;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver.Resolution.Resolved;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;
import io.sapl.pdp.plugins.StaticPluginsSource;
import io.sapl.util.SaplTesting;

import lombok.val;

@DisplayName("PdpVoterSource and the attribute repository instance of a configuration")
class PdpVoterSourceAttributeRepositoryTests {

    private static final Clock   CLOCK      = Clock.fixed(Instant.parse("2026-02-13T12:00:00Z"), ZoneOffset.UTC);
    private static final PdpData EMPTY_DATA = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
    private static final String  PDP_ID     = "alpha";
    private static final String  DEFAULT    = "volatile";
    private static final String  REDIS      = "redis";
    private static final String  REFUSAL    = "The instance is not for this PDP id.";

    /** Resolves no name to the default instance and refuses the instance named unknown. */
    private static final AttributeRepositoryNameResolver INSTANCES = (pdpId, attributeRepository) -> {
        if ("unknown".equals(attributeRepository)) {
            return new Refused(REFUSAL);
        }
        return new Resolved(attributeRepository == null ? DEFAULT : attributeRepository);
    };

    @Nested
    @DisplayName("with a resolver of the names of attribute repository instances")
    class WithInstances {

        @MethodSource("resolvedNames")
        @ParameterizedTest(name = "{0}")
        @DisplayName("every attribute of an accepted configuration names the resolved instance")
        void whenConfigurationAcceptedThenItsAttributesNameTheResolvedInstance(String description,
                @Nullable String given, String resolved) {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), INSTANCES)) {
                source.loadConfiguration(configuration(given, "cfg"));

                assertThat(attributeRepositoriesOf(source)).containsExactly(resolved);
            }
        }

        static Stream<Arguments> resolvedNames() {
            return Stream.of(arguments("a configuration that names no instance", null, DEFAULT),
                    arguments("a configuration that names an instance", REDIS, REDIS));
        }

        @Test
        @DisplayName("a configuration compiled again for new plugins still names the resolved instance")
        void whenPluginsChangeThenAttributesStillNameTheResolvedInstance() {
            val plugins = new MutablePluginsSource(pluginsBundle());
            try (val source = source(plugins, INSTANCES)) {
                source.loadConfiguration(configuration(null, "cfg"));
                val before = source.getCurrentConfiguration(PDP_ID);

                plugins.publish(pluginsBundle());

                assertThat(source.getCurrentConfiguration(PDP_ID)).isNotEqualTo(before);
                assertThat(attributeRepositoriesOf(source)).containsExactly(DEFAULT);
            }
        }

        @Test
        @DisplayName("a configuration that waited for the plugins names the resolved instance once they arrive")
        void whenConfigurationWaitedForPluginsThenAttributesNameTheResolvedInstance() {
            val plugins = new MutablePluginsSource();
            try (val source = source(plugins, INSTANCES)) {
                source.loadConfiguration(configuration(null, "cfg"));

                plugins.publish(pluginsBundle());

                assertThat(attributeRepositoriesOf(source)).containsExactly(DEFAULT);
            }
        }

        @Test
        @DisplayName("a first configuration whose instance is refused gives its PDP id no PDP, and the reason is reported")
        void whenFirstConfigurationRefusedThenNoPdp() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), INSTANCES)) {
                source.loadConfiguration(configuration("unknown", "first"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state).returns(
                        ERROR_CONFIGURATION_REJECTED.formatted("first", PDP_ID, REFUSAL), PdpStatus::lastError);
            }
        }

        @Test
        @DisplayName("a configuration whose instance is refused leaves the configuration before active with its instance")
        void whenLaterConfigurationRefusedThenConfigurationBeforeStaysActive() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), INSTANCES)) {
                source.loadConfiguration(configuration(REDIS, "before"));
                val before = source.getCurrentConfiguration(PDP_ID);

                source.loadConfiguration(configuration("unknown", "after"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).containsSame(before.orElseThrow());
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                        .returns("before", PdpStatus::configurationId).returns(
                                ERROR_CONFIGURATION_REJECTED.formatted("after", PDP_ID, REFUSAL), PdpStatus::lastError);
                assertThat(attributeRepositoriesOf(source)).containsExactly(REDIS);
            }
        }

        @MethodSource("brokenResolvers")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a resolver that breaks its contract rejects the configuration, so its PDP id gets no PDP")
        void whenResolverBreaksItsContractThenConfigurationRejected(String description,
                AttributeRepositoryNameResolver broken) {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), broken)) {
                source.loadConfiguration(configuration(null, "cfg"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state);
            }
        }

        static Stream<Arguments> brokenResolvers() {
            return Stream.of(arguments("a resolver that throws",
                    (AttributeRepositoryNameResolver) (pdpId, attributeRepository) -> {
                        throw new IllegalStateException("The instances are gone.");
                    }),
                    arguments("a resolver that resolves to a blank name",
                            (AttributeRepositoryNameResolver) (pdpId, attributeRepository) -> new Resolved(" ")),
                    arguments("a resolver that refuses without a reason",
                            (AttributeRepositoryNameResolver) (pdpId, attributeRepository) -> new Refused(" ")),
                    arguments("a resolver that gives no answer",
                            (AttributeRepositoryNameResolver) (pdpId, attributeRepository) -> null));
        }

        @Test
        @DisplayName("a resolver that gives no answer is named as the reason of the rejection")
        void whenResolverGivesNoAnswerThenThatIsTheReason() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), (pdpId, attributeRepository) -> null)) {
                source.loadConfiguration(configuration(null, "cfg"));

                assertThat(source.getPdpStatus(PDP_ID)).get().returns(ERROR_CONFIGURATION_REJECTED.formatted("cfg",
                        PDP_ID, ERROR_REPOSITORY_NAME_RESOLUTION_MISSING.formatted(PDP_ID)), PdpStatus::lastError);
            }
        }
    }

    @Nested
    @DisplayName("in a PDP that has one attribute repository and no instances")
    class WithoutInstances {

        @Test
        @DisplayName("the attributes of a configuration name no instance")
        void whenConfigurationNamesNoInstanceThenItsAttributesNameNone() {
            try (val source = new PdpVoterSource(new StaticPluginsSource(pluginsBundle()), CLOCK)) {
                source.loadConfiguration(configuration(null, "cfg"));

                assertThat(attributeRepositoriesOf(source)).containsExactly((String) null);
            }
        }

        @Test
        @DisplayName("a first configuration that names an instance is rejected, so its PDP id gets no PDP")
        void whenFirstConfigurationNamesAnInstanceThenNoPdp() {
            try (val source = new PdpVoterSource(new StaticPluginsSource(pluginsBundle()), CLOCK)) {
                source.loadConfiguration(configuration(REDIS, "first"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state)
                        .returns(ERROR_CONFIGURATION_REJECTED.formatted("first", PDP_ID,
                                ERROR_NO_INSTANCES.formatted(PDP_ID, REDIS)), PdpStatus::lastError);
            }
        }

        @Test
        @DisplayName("a later configuration that names an instance is rejected, and the configuration before stays active")
        void whenLaterConfigurationNamesAnInstanceThenConfigurationBeforeStaysActive() {
            try (val source = new PdpVoterSource(new StaticPluginsSource(pluginsBundle()), CLOCK,
                    new EmptyExtensionsProcessor())) {
                source.loadConfiguration(configuration(null, "before"));
                val before = source.getCurrentConfiguration(PDP_ID);

                source.loadConfiguration(configuration(REDIS, "after"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).containsSame(before.orElseThrow());
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                        .returns("before", PdpStatus::configurationId);
            }
        }
    }

    private static PdpVoterSource source(PluginsSource plugins, AttributeRepositoryNameResolver resolver) {
        return new PdpVoterSource(plugins, CLOCK, new EmptyExtensionsProcessor(), resolver);
    }

    private static PluginsBundle pluginsBundle() {
        return new PluginsBundle(SaplTesting.FUNCTION_BROKER);
    }

    /** A configuration whose one policy reads one attribute. */
    private static PDPConfiguration configuration(@Nullable String attributeRepository, String configurationId) {
        return new PDPConfiguration(PDP_ID, configurationId, CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                List.of("policy \"p\" permit <test.a>;"), EMPTY_DATA, Map.of(), Map.of(), Set.of(),
                UnknownProvenance.INSTANCE, null, attributeRepository);
    }

    /** The names of the attribute repository instances of the attributes the active configuration depends on. */
    private static List<String> attributeRepositoriesOf(PdpVoterSource source) {
        val active = source.getCurrentConfiguration(PDP_ID).orElseThrow();
        return active.voter().evaluate(SaplTesting.evaluationContext()).attributeDependencies().invocations().stream()
                .map(AttributeFinderInvocation::attributeRepository).toList();
    }
}
