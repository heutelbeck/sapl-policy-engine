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

import static io.sapl.extensions.attributerepository.InvalidSettingsFailureAnalyzer.ACTION_CORRECT_SETTINGS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.SpringFactoriesLoader;

import lombok.val;

@DisplayName("InvalidSettingsFailureAnalyzer")
class InvalidSettingsFailureAnalyzerTests {

    private static final String PREFIX   = "io.sapl.pdp.embedded.attribute-repositories";
    private static final String PASSWORD = "s3cret-of-the-database";

    @AfterEach
    void clearStores() {
        TestAttributeRepositoryProvider.STORES.clear();
    }

    @Test
    @DisplayName("tells invalid settings that stopped the start of an application with their message as description and an action, and no password")
    void whenStartStoppedByInvalidSettingsThenDescriptionAndActionWithoutPassword() {
        val settings = Map.<String, Object>of(PREFIX + ".instances.test.host", "db.invalid",
                PREFIX + ".instances.test.password", PASSWORD, PREFIX + ".instances.test.hots", "db.invalid");
        val invalid  = invalidSettingsOf(settings);
        val failure  = new BeanCreationException("attributeRepositoryRegistry", "The start failed.", invalid);

        val analysis = new InvalidSettingsFailureAnalyzer().analyze(failure);

        assertThat(analysis).isNotNull().returns(ACTION_CORRECT_SETTINGS, FailureAnalysis::getAction)
                .returns(invalid.getMessage(), FailureAnalysis::getDescription)
                .extracting(FailureAnalysis::getDescription).asString().isNotBlank().doesNotContain(PASSWORD);
    }

    @Test
    @DisplayName("is found by Spring Boot among the failure analyzers of the class path")
    void whenFailureAnalyzersLoadedThenItIsAmongThem() {
        // The analyzers of Spring Boot that need a bean factory cannot be built here and are left out.
        val analyzers = SpringFactoriesLoader.forDefaultResourceLocation().load(FailureAnalyzer.class,
                (factoryType, factoryImplementationName, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidSettingsFailureAnalyzer.class);
    }

    private static InvalidSettingsException invalidSettingsOf(Map<String, Object> settings) {
        val environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", settings));
        val bundles = new DefaultSslBundleRegistry();
        return catchThrowableOfType(InvalidSettingsException.class,
                () -> AttributeRepositoryFactory.registry(environment, PREFIX, bundles, 1).close());
    }
}
