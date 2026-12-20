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
package io.sapl.conformance;

import static io.sapl.conformance.ConformanceCorpora.MAPPER;
import static io.sapl.conformance.ConformanceCorpora.casesOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.pdp.configuration.ExtensionFiles;
import io.sapl.pdp.configuration.PDPConfigurationLoader;
import io.sapl.pdp.configuration.bundle.BundleBuilder;
import lombok.val;
import tools.jackson.core.type.TypeReference;

@DisplayName("Configuration ids shared by the Java and Rust engines")
class ConfigurationIdConformanceTests {

    private static Stream<Arguments> fileSets() {
        return casesOf("configuration-ids").stream().map(test -> {
            val files = MAPPER.readValue(test.document(), new TypeReference<Map<String, String>>() {});
            return arguments(test.origin(), files, test.expectation().getFirst());
        });
    }

    @MethodSource("fileSets")
    @ParameterizedTest(name = "{0}")
    @DisplayName("the same files have the published hash in a directory and a bundle")
    void whenDerivingFromFilesThenIdMatchesCorpus(String origin, Map<String, String> files, String expected,
            @TempDir Path root) throws IOException {
        val directory = Files.createDirectory(root.resolve("policies"));
        for (val file : files.entrySet()) {
            Files.writeString(directory.resolve(file.getKey()), file.getValue());
        }
        val configuration = PDPConfigurationLoader.loadFromDirectory(directory, "archive");
        if (expected.startsWith("bundle@")) {
            assertThat(defaultBundleId(files)).isEqualTo(expected);
        }
        assertThat(configuration.configurationId()).isEqualTo(expected.replace("bundle@", "dir:policies@"));
    }

    private static String defaultBundleId(Map<String, String> files) {
        val builder = BundleBuilder.create();
        files.forEach((name, content) -> {
            if ("pdp.json".equals(name)) {
                builder.withPdpJson(content);
            } else if (ExtensionFiles.SEALED_SECRETS_FILE.equals(name)) {
                builder.withSealedSecrets(content);
            } else if (ExtensionFiles.isSealedExtensionSecretsFile(name)) {
                builder.withSealedExtensionSecrets(ExtensionFiles.sealedExtensionSecretsNameOf(name), content);
            } else if (ExtensionFiles.isExtensionFile(name)) {
                builder.withExtension(ExtensionFiles.extensionNameOf(name), content);
            } else {
                builder.withPolicy(name, content);
            }
        });
        return builder.buildWithManifest().manifest().configurationId();
    }
}
