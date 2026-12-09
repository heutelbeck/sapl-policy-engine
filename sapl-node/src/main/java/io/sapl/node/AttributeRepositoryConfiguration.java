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

import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import io.sapl.extensions.attributerepository.AttributeRepositoryFactory;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances;
import io.sapl.extensions.attributerepository.AttributeRepositorySelection;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.extensions.attributerepository.MultiplexingAttributeRepository;
import io.sapl.node.boot.SaplStartupConfigurationException;
import io.sapl.pdp.configuration.EmptyExtensionsProcessor;
import io.sapl.spring.pdp.embedded.EmbeddedPDPProperties;

/**
 * The attribute repository instances of the node. They are built at start
 * from the settings below {@value #PREFIX}, shared by every PDP id that uses
 * them and closed at shutdown. The field {@code attributeRepository} of the
 * pdp.json of a PDP id names the instance it uses, the instance named by
 * {@code default} otherwise. A new configuration only changes which instance
 * a PDP id uses.
 */
@Configuration(proxyBeanMethods = false)
class AttributeRepositoryConfiguration {

    static final String ACTION_CORRECT_ATTRIBUTE_REPOSITORIES = "Correct the settings below io.sapl.node.attribute-repositories.";

    static final String PREFIX = "io.sapl.node.attribute-repositories";

    /**
     * @throws SaplStartupConfigurationException if the settings are invalid,
     * which stops the start
     */
    @Bean
    AttributeRepositoryInstances attributeRepositoryInstances(Environment environment, SslBundles sslBundles,
            EmbeddedPDPProperties properties) {
        try {
            return AttributeRepositoryFactory.instances(environment, PREFIX, sslBundles,
                    properties.getAttributeRepository().getCapacity());
        } catch (InvalidSettingsException e) {
            throw new SaplStartupConfigurationException(e.getMessage(), ACTION_CORRECT_ATTRIBUTE_REPOSITORIES, e);
        }
    }

    /** The attribute repository of the PDPs and of the Attribute API. It closes every instance. */
    @Bean
    MultiplexingAttributeRepository attributeRepository(AttributeRepositoryInstances instances) {
        return new MultiplexingAttributeRepository(instances);
    }

    /**
     * Resolves the name of the instance of each configuration before it is
     * compiled and lets the configuration choose its instance as part of its
     * deployment.
     */
    @Bean
    AttributeRepositorySelection attributeRepositorySelection(AttributeRepositoryInstances instances,
            MultiplexingAttributeRepository attributeRepository) {
        return new AttributeRepositorySelection(instances, attributeRepository, new EmptyExtensionsProcessor());
    }
}
