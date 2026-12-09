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

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.pdp.configuration.ExtensionsProcessor;

/**
 * Lets the embedded PDP give each PDP id the attribute repository its
 * configuration names. It provides the attribute repository of the PDP, which
 * holds one repository per PDP id, and the extensions processor that builds
 * them from the extension {@code attributerepository}. An application that
 * provides an attribute repository or an extensions processor of its own keeps
 * it.
 *
 * @since 5.0.0
 */
@AutoConfiguration(beforeName = "io.sapl.spring.pdp.embedded.PDPAutoConfiguration")
public class AttributeRepositoryAutoConfiguration {

    /**
     * @return the attribute repository of the PDP, with an in-memory repository
     * for every PDP id without one of its own, which lets in values up to the
     * default of the setting {@value AttributeRepositoryFactory#MAX_VALUE_BYTES}
     */
    @Bean
    @ConditionalOnMissingBean(AttributeRepository.class)
    MultiplexingAttributeRepository attributeRepository() {
        return new MultiplexingAttributeRepository(new InMemoryAttributeRepository());
    }

    /**
     * @param repositories the attribute repository of the PDP
     * @return the extensions processor that builds the repository of each PDP id
     */
    @Bean
    @ConditionalOnMissingBean(ExtensionsProcessor.class)
    @ConditionalOnBean(MultiplexingAttributeRepository.class)
    ExtensionsProcessor attributeRepositoryExtensionsProcessor(MultiplexingAttributeRepository repositories) {
        return new AttributeRepositoryExtensionsProcessor(repositories, PersistentAttributeRepository.DEFAULT_CAPACITY);
    }
}
