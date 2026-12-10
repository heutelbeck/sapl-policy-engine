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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.pdp.configuration.bundle.BundleBuilder;
import io.sapl.pdp.configuration.bundle.BundleParser;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;

import lombok.val;

@DisplayName("PDP configuration sources preserve and validate the choice of the attribute repository instance")
class PDPConfigurationLoaderAttributeRepositoryTests {

    @TempDir
    Path directory;

    private enum LoadingPath {
        DIRECTORY,
        RESOURCE_CONTENT,
        BUNDLE
    }

    @MethodSource("choices")
    @ParameterizedTest(name = "{0} reads {1} as {2}")
    @DisplayName("Every loading path preserves a chosen instance, and a missing or null choice stays undeclared")
    void whenConfigurationIsLoadedThenChoiceIsPreserved(LoadingPath path, String literal, String expected)
            throws IOException {
        val configuration = load(path, json(literal));

        assertThat(configuration.attributeRepository()).isEqualTo(expected);
    }

    @MethodSource("wrongTypes")
    @ParameterizedTest(name = "{0} rejects the JSON value {1}")
    @DisplayName("Every loading path requires the choice to be a string or null")
    void whenChoiceHasWrongJsonTypeThenLoadingRejectsConfiguration(LoadingPath path, String literal) {
        val json = json(literal);

        assertThatThrownBy(() -> load(path, json)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_ATTRIBUTE_REPOSITORY_TYPE);
    }

    @NullSource
    @ValueSource(strings = { "kundea" })
    @ParameterizedTest(name = "a bundle preserves the choice {0}")
    @DisplayName("A real bundle preserves the choice through loading and provenance attachment")
    void whenBundleIsParsedThenChoiceIsPreserved(String choice) {
        val pdpJson = choice == null ? "{}" : json("\"" + choice + "\"");
        val bundle  = BundleBuilder.create().withPdpJson(pdpJson).withConfigurationId("manifest-config").build();
        val policy  = BundleSecurityPolicy.builder().disableSignatureVerification().build();

        val configuration = BundleParser.parse(bundle, "pdp", policy);

        assertThat(configuration).returns(choice, PDPConfiguration::attributeRepository).returns("manifest-config",
                PDPConfiguration::configurationId);
    }

    static Stream<Arguments> choices() {
        return Arrays.stream(LoadingPath.values()).flatMap(path -> Stream.of(arguments(path, "\"kundea\"", "kundea"),
                arguments(path, "null", null), arguments(path, null, null)));
    }

    static Stream<Arguments> wrongTypes() {
        return Arrays.stream(LoadingPath.values())
                .flatMap(path -> Stream.of("42", "true", "[]", "{}").map(literal -> arguments(path, literal)));
    }

    private static String json(String literal) {
        if (literal == null) {
            return "{}";
        }
        return """
                { "attributeRepository": %s }""".formatted(literal);
    }

    private PDPConfiguration load(LoadingPath path, String json) throws IOException {
        return switch (path) {
        case DIRECTORY        -> {
            Files.writeString(directory.resolve("pdp.json"), json);
            yield PDPConfigurationLoader.loadFromDirectory(directory, "pdp");
        }
        case RESOURCE_CONTENT -> PDPConfigurationLoader.loadFromContent(json, Map.of(), "pdp", "resources");
        case BUNDLE           -> PDPConfigurationLoader.loadFromBundle(json, null, Map.of(), "pdp", "manifest-config");
        };
    }
}
