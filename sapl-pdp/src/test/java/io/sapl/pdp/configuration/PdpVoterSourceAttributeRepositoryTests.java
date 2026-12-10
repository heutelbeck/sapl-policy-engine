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

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.pdp.configuration.PdpVoterSource.ERROR_CONFIGURATION_REJECTED;
import static io.sapl.pdp.configuration.PdpVoterSource.ERROR_NO_ATTRIBUTE_REPOSITORIES;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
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
    private static final String  REDIS      = "redis";
    private static final String  MONGO      = "mongo";
    private static final String  UNKNOWN    = "unknown";

    @Nested
    @DisplayName("in a PDP with attribute repository instances")
    class WithInstances {

        /** The instances volatile and redis for every PDP id, and mongo, which denies the PDP id of the tests. */
        private final AttributeRepositoryRegistry registry = AttributeRepositoryRegistry.builder()
                .register(REDIS, new InMemoryAttributeRepository())
                .registerDenying(MONGO, new InMemoryAttributeRepository(), Set.of(PDP_ID)).build();

        @AfterEach
        void closeRegistry() {
            registry.close();
        }

        @NullSource
        @ValueSource(strings = { VOLATILE, REDIS })
        @ParameterizedTest(name = "a configuration that names {0}")
        @DisplayName("a configuration whose PDP id may use the instance it names is accepted, and its attributes name what the configuration names")
        void whenPdpIdMayUseTheNamedInstanceThenAcceptedAndAttributesNameIt(@Nullable String named) {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), registry)) {
                source.loadConfiguration(configuration(named, "cfg"));

                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state);
                assertThat(attributeRepositoriesOf(source)).containsExactly(named);
            }
        }

        @Test
        @DisplayName("a configuration compiled again for new plugins still names its instance")
        void whenPluginsChangeThenAttributesStillNameTheInstance() {
            val plugins = new MutablePluginsSource(pluginsBundle());
            try (val source = source(plugins, registry)) {
                source.loadConfiguration(configuration(REDIS, "cfg"));
                val before = source.getCurrentConfiguration(PDP_ID);

                plugins.publish(pluginsBundle());

                assertThat(source.getCurrentConfiguration(PDP_ID)).isNotEqualTo(before);
                assertThat(attributeRepositoriesOf(source)).containsExactly(REDIS);
            }
        }

        @Test
        @DisplayName("a configuration that waited for the plugins names its instance once they arrive")
        void whenConfigurationWaitedForPluginsThenAttributesNameTheInstance() {
            val plugins = new MutablePluginsSource();
            try (val source = source(plugins, registry)) {
                source.loadConfiguration(configuration(REDIS, "cfg"));

                plugins.publish(pluginsBundle());

                assertThat(attributeRepositoriesOf(source)).containsExactly(REDIS);
            }
        }

        @ValueSource(strings = { UNKNOWN, MONGO })
        @ParameterizedTest(name = "a configuration that names {0}")
        @DisplayName("a first configuration whose PDP id gets no instance under the name gives its PDP id no PDP, and the reason of the registry is reported")
        void whenFirstConfigurationGetsNoInstanceThenNoPdp(String named) {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), registry)) {
                source.loadConfiguration(configuration(named, "first"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state)
                        .returns(rejected("first", refusalOf(registry, named)), PdpStatus::lastError);
            }
        }

        @Test
        @DisplayName("a configuration that names no instance is rejected if its PDP id may not use the default instance")
        void whenPdpIdMayNotUseTheDefaultInstanceThenConfigurationWithoutNameRejected() {
            try (val denying = AttributeRepositoryRegistry.builder()
                    .registerDenying(REDIS, new InMemoryAttributeRepository(), Set.of(PDP_ID)).defaultRepository(REDIS)
                    .build(); val source = source(new StaticPluginsSource(pluginsBundle()), denying)) {
                source.loadConfiguration(configuration(null, "first"));

                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state)
                        .returns(rejected("first", refusalOf(denying, REDIS)), PdpStatus::lastError);
            }
        }

        @Test
        @DisplayName("a later configuration whose PDP id gets no instance leaves the configuration before active with its instance")
        void whenLaterConfigurationGetsNoInstanceThenConfigurationBeforeStaysActive() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), registry)) {
                source.loadConfiguration(configuration(REDIS, "before"));
                val before = source.getCurrentConfiguration(PDP_ID);

                source.loadConfiguration(configuration(UNKNOWN, "after"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).containsSame(before.orElseThrow());
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                        .returns("before", PdpStatus::configurationId)
                        .returns(rejected("after", refusalOf(registry, UNKNOWN)), PdpStatus::lastError);
                assertThat(attributeRepositoriesOf(source)).containsExactly(REDIS);
            }
        }
    }

    @Nested
    @DisplayName("in a PDP without attribute repository instances")
    class WithoutInstances {

        @Test
        @DisplayName("a configuration that names no instance is accepted")
        void whenConfigurationNamesNoInstanceThenAccepted() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), null)) {
                source.loadConfiguration(configuration(null, "cfg"));

                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state);
                assertThat(attributeRepositoriesOf(source)).containsExactly((String) null);
            }
        }

        @Test
        @DisplayName("a first configuration that names an instance is rejected, so its PDP id gets no PDP")
        void whenFirstConfigurationNamesAnInstanceThenNoPdp() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), null)) {
                source.loadConfiguration(configuration(VOLATILE, "first"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state).returns(
                        rejected("first", ERROR_NO_ATTRIBUTE_REPOSITORIES.formatted(VOLATILE)), PdpStatus::lastError);
            }
        }

        @Test
        @DisplayName("a later configuration that names an instance is rejected, and the configuration before stays active")
        void whenLaterConfigurationNamesAnInstanceThenConfigurationBeforeStaysActive() {
            try (val source = source(new StaticPluginsSource(pluginsBundle()), null)) {
                source.loadConfiguration(configuration(null, "before"));
                val before = source.getCurrentConfiguration(PDP_ID);

                source.loadConfiguration(configuration(VOLATILE, "after"));

                assertThat(source.getCurrentConfiguration(PDP_ID)).containsSame(before.orElseThrow());
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                        .returns("before", PdpStatus::configurationId);
            }
        }
    }

    private static PdpVoterSource source(PluginsSource plugins, @Nullable AttributeRepositoryRegistry registry) {
        return new PdpVoterSource(plugins, CLOCK, registry);
    }

    private static String rejected(String configurationId, @Nullable String reason) {
        return ERROR_CONFIGURATION_REJECTED.formatted(configurationId, PDP_ID, reason);
    }

    /** Why the registry gives the PDP id of the tests no instance under a name. */
    private static @Nullable String refusalOf(AttributeRepositoryRegistry registry, String name) {
        return registry.repositoryFor(PDP_ID, name) instanceof None(var reason) ? reason : null;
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
