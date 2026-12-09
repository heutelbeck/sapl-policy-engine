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
package io.sapl.node;

import static io.sapl.node.AttributeRepositoryConfiguration.ACTION_CORRECT_ATTRIBUTE_REPOSITORIES;
import static io.sapl.node.AttributeRepositoryConfiguration.PREFIX;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.env.MockEnvironment;

import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstance;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances;
import io.sapl.extensions.attributerepository.MultiplexingAttributeRepository;
import io.sapl.node.boot.SaplStartupConfigurationException;
import io.sapl.spring.pdp.embedded.EmbeddedPDPProperties;
import lombok.val;

@DisplayName("AttributeRepositoryConfiguration")
class AttributeRepositoryConfigurationTests {

    private static final String           PASSWORD = "s3cret-of-the-database";
    private static final Duration         WAIT     = Duration.ofSeconds(20);
    private static final String           PDP_ID   = "alpha";
    private static final AttributeAddress ADDRESS  = new AttributeAddress(null, "test.a", List.of());

    /** The repository of the instance volatile that the failing bean of a context saw. */
    private static final AtomicReference<AttributeRepository> SEEN = new AtomicReference<>();

    private final AttributeRepositoryConfiguration configuration = new AttributeRepositoryConfiguration();

    @Test
    @DisplayName("builds the instances of the node settings, two of one type beside volatile, with the default they name")
    void whenSettingsValidThenInstancesBuilt() {
        val instances = instances(Map.of("default", "kundea", "instances.kundea.type", "redis", "instances.kundea.host",
                "localhost", "instances.kundea.port", "1", "instances.kundea.allow-insecure-transport", "true",
                "instances.kundeb.type", "redis", "instances.kundeb.host", "localhost", "instances.kundeb.port", "2",
                "instances.kundeb.allow-insecure-transport", "true"));
        try (val multiplexer = configuration.attributeRepository(instances)) {
            assertThat(instances.all()).extracting(AttributeRepositoryInstance::name).containsExactly("kundea",
                    "kundeb", AttributeRepositoryInstances.VOLATILE);
            assertThat(instances.select(PDP_ID, null)).isInstanceOfSatisfying(
                    AttributeRepositoryInstances.Selection.Selected.class,
                    selected -> assertThat(selected.instance().name()).isEqualTo("kundea"));
        }
    }

    @MethodSource("invalidSettings")
    @ParameterizedTest(name = "{0}")
    @DisplayName("stops the start on invalid settings with a description and an action, and no password")
    void whenSettingsInvalidThenStartStopped(String description, Map<String, Object> settings) {
        val all = new HashMap<String, Object>(Map.of("instances.kundeb.type", "redis", "instances.kundeb.host",
                "localhost", "instances.kundeb.port", "1", "instances.kundeb.password", PASSWORD,
                "instances.kundeb.allow-insecure-transport", "true"));
        all.putAll(settings);

        assertThatExceptionOfType(SaplStartupConfigurationException.class).isThrownBy(() -> instances(all))
                .withMessageNotContaining(PASSWORD)
                .returns(ACTION_CORRECT_ATTRIBUTE_REPOSITORIES, SaplStartupConfigurationException::getAction);
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(arguments("an unknown field", Map.of("instances.kundeb.hots", "localhost")),
                arguments("an unknown type", Map.of("instances.kundea.type", "oracle")),
                arguments("a default that is no instance", Map.of("default", "kundec")),
                arguments("an unknown SSL bundle",
                        Map.of("instances.kundea.type", "redis", "instances.kundea.host", "localhost",
                                "instances.kundea.port", "1", "instances.kundea.ssl-bundle", "unknown")),
                arguments("a port that is no number", Map.of("instances.kundeb.port", "one")));
    }

    @Nested
    @DisplayName("in a Spring context")
    class InASpringContext {

        @Test
        @DisplayName("closes every instance when the context closes")
        void whenContextClosesThenEveryInstanceClosed() {
            final AttributeRepository repository;
            try (val context = new AnnotationConfigApplicationContext(NodeBeans.class,
                    AttributeRepositoryConfiguration.class)) {
                repository = context.getBean(AttributeRepositoryInstances.class).all().getLast().repository();
                assertThat(answerOf(repository)).isEqualTo(AttributeValue.ABSENT);
            }

            assertThat(answerOf(repository)).isInstanceOf(Unavailable.class);
        }

        @MethodSource("failingBeans")
        @ParameterizedTest(name = "{0}")
        @DisplayName("closes every instance when the start fails after they were built")
        void whenStartFailsThenEveryInstanceClosed(String description, Class<?> failingBean) {
            val failure = catchThrowable(() -> new AnnotationConfigApplicationContext(NodeBeans.class, failingBean,
                    AttributeRepositoryConfiguration.class).close());
            val seen    = SEEN.getAndSet(null);
            if (failingBean == FailsBeforeTheMultiplexer.class) {
                seen.registerListener((pdpId, changes) -> {});
            }

            assertThat(failure).isNotNull();
            assertThat(answerOf(seen)).isInstanceOf(Unavailable.class);
        }

        static Stream<Arguments> failingBeans() {
            return Stream.of(arguments("in a bean built after the multiplexer", FailsAfterTheMultiplexer.class),
                    arguments("in a bean built between the instances and the multiplexer",
                            FailsBeforeTheMultiplexer.class));
        }

        /** The value the repository tells for an address, unavailable once it is closed. */
        private static AttributeValue answerOf(AttributeRepository repository) {
            val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
            repository.subscribe(PDP_ID, Set.of(ADDRESS), answer::complete);
            return answer.orTimeout(WAIT.toSeconds(), SECONDS).join().get(ADDRESS);
        }
    }

    /**
     * The beans of the node that the attribute repositories need. Like the
     * classes below it carries no stereotype, since the node scans this package
     * and would take it into every context of a test.
     */
    static class NodeBeans {

        @Bean
        SslBundles sslBundles() {
            return new DefaultSslBundleRegistry();
        }

        @Bean
        EmbeddedPDPProperties embeddedPdpProperties() {
            return new EmbeddedPDPProperties();
        }
    }

    static class FailsAfterTheMultiplexer {

        @Bean
        String failing(MultiplexingAttributeRepository repository, AttributeRepositoryInstances instances) {
            SEEN.set(instances.all().getLast().repository());
            throw new IllegalStateException();
        }
    }

    static class FailsBeforeTheMultiplexer {

        @Bean
        String failing(AttributeRepositoryInstances instances) {
            SEEN.set(instances.all().getLast().repository());
            throw new IllegalStateException();
        }
    }

    private AttributeRepositoryInstances instances(Map<String, Object> settings) {
        val environment = new MockEnvironment();
        settings.forEach((name, value) -> environment.setProperty(PREFIX + "." + name, value.toString()));
        return configuration.attributeRepositoryInstances(environment, new DefaultSslBundleRegistry(),
                new EmbeddedPDPProperties());
    }
}
