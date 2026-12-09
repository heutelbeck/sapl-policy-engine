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
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.pdp.configuration.EmptyExtensionsProcessor;
import io.sapl.pdp.configuration.ExtensionsProcessor;
import io.sapl.spring.pdp.embedded.PDPAutoConfiguration;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AttributeRepositoryAutoConfiguration")
class AttributeRepositoryAutoConfigurationTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AttributeRepositoryAutoConfiguration.class));

    @Test
    @DisplayName("provides the attribute repository of the PDP and the processor that builds its repositories")
    void whenNothingProvidedThenRepositoryAndProcessorProvided() {
        runner.run(context -> assertThat(context).hasSingleBean(AttributeRepository.class)
                .hasSingleBean(MultiplexingAttributeRepository.class).getBean(ExtensionsProcessor.class)
                .isInstanceOf(AttributeRepositoryExtensionsProcessor.class));
    }

    @Test
    @DisplayName("lets the shared repository of the PDP ids without one of their own take a value of the default largest size and reject one byte more as too large")
    void whenNoRepositoryOfItsOwnThenDefaultLargestValueApplies() {
        runner.run(context -> {
            val repository = context.getBean(MultiplexingAttributeRepository.class);
            repository.registerListener(changes -> {});
            assertThat(List.of(put(repository, ValueLimit.DEFAULT_MAX_VALUE_BYTES),
                    put(repository, ValueLimit.DEFAULT_MAX_VALUE_BYTES + 1)))
                    .containsExactly(APPLIED, new Rejected(TOO_LARGE));
        });
    }

    @Test
    @DisplayName("keeps an attribute repository the application provides and builds no repositories")
    void whenRepositoryProvidedThenKeptAndNoProcessor() {
        val provided = new InMemoryAttributeRepository();
        runner.withBean(AttributeRepository.class, () -> provided).run(context -> assertThat(context)
                .doesNotHaveBean(ExtensionsProcessor.class).getBean(AttributeRepository.class).isSameAs(provided));
    }

    @Test
    @DisplayName("lets the embedded PDP build the repository a configuration directory names in its extension")
    void whenEmbeddedPdpConfigurationNamesRepositoryThenItIsBuilt(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("ext-attributerepository.json"), """
                { "type": "%s" }
                """.formatted(TestAttributeRepositoryProvider.TYPE));
        Files.writeString(directory.resolve("ext-attributerepository-secrets.json"), """
                { "host": "a" }
                """);
        TestAttributeRepositoryProvider.LAST_STORE.set(null);

        new ApplicationContextRunner().withBean(JsonMapper.class, JsonMapper::new)
                .withConfiguration(
                        AutoConfigurations.of(AttributeRepositoryAutoConfiguration.class, PDPAutoConfiguration.class))
                .withPropertyValues("io.sapl.pdp.embedded.pdp-config-type=DIRECTORY",
                        "io.sapl.pdp.embedded.config-path=" + directory,
                        "io.sapl.pdp.embedded.policies-path=" + directory)
                .run(context -> {
                    assertThat(context).hasNotFailed().getBean(AttributeRepository.class)
                            .isInstanceOf(MultiplexingAttributeRepository.class);
                    await().atMost(Duration.ofSeconds(20))
                            .until(() -> TestAttributeRepositoryProvider.LAST_STORE.get() != null);
                });
    }

    @Test
    @DisplayName("keeps an extensions processor the application provides")
    void whenProcessorProvidedThenKept() {
        val provided = new EmptyExtensionsProcessor();
        runner.withBean(ExtensionsProcessor.class, () -> provided)
                .run(context -> assertThat(context).getBean(ExtensionsProcessor.class).isSameAs(provided));
    }

    private static PublishResult put(AttributeRepository repository, int valueBytes) {
        return AttributeRepositoryExtensionsProcessorTests.publish(repository,
                AttributeRepositoryExtensionsProcessorTests.textOfBytes(valueBytes));
    }
}
